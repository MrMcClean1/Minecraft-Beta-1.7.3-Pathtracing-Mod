package com.alexmcclellan.betapt.vk;

import org.lwjgl.PointerBuffer;
import org.lwjgl.opengl.EXTMemoryObject;
import org.lwjgl.opengl.EXTMemoryObjectFD;
import org.lwjgl.opengl.EXTMemoryObjectWin32;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.Platform;
import org.lwjgl.vulkan.*;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.lwjgl.vulkan.KHRAccelerationStructure.*;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK11.*;
import static org.lwjgl.vulkan.VK12.*;

/**
 * M8c: the path tracer on the GPU's ray-tracing hardware, live, every frame.
 *
 * It writes the same six pictures as the OpenGL tracer (light, sky/fog, surface colour, glow,
 * geometry, depth) into GPU memory that OpenGL is given access to as ordinary textures
 * ("external memory"); the game then denoises, upscales and shows them exactly as before.
 *
 * The world is kept as one small search tree (BLAS) per chunk, built when the game hands over a
 * chunk (new or changed), and one top tree (TLAS) over all of them, rebuilt every frame around
 * the camera. OpenGL and Vulkan take turns on the CPU for now (each finishes before the other
 * starts), which is simple and safe.
 *
 * Called by the game through VkBridge by reflection, with plain Java values only.
 */
public final class VkLive extends VkBase {
    public static final int SLOTS = 1024;
    private static final int OUTPUTS = 7; // light, sky/fog, albedo, extra, geometry A, depth, geometry B
    private static final int[] FORMATS = {VK_FORMAT_R16G16B16A16_SFLOAT, VK_FORMAT_R16G16B16A16_SFLOAT, VK_FORMAT_R16G16B16A16_SFLOAT,
            VK_FORMAT_R16G16B16A16_SFLOAT, VK_FORMAT_R16G16B16A16_SFLOAT, VK_FORMAT_R32_SFLOAT, VK_FORMAT_R16G16B16A16_SFLOAT};
    private static final int[] GL_FORMATS = {GL30C.GL_RGBA16F, GL30C.GL_RGBA16F, GL30C.GL_RGBA16F, GL30C.GL_RGBA16F, GL30C.GL_RGBA16F, GL30C.GL_R32F, GL30C.GL_RGBA16F};
    private static final int INSTANCES = SLOTS * 2; // per chunk: solid blocks, and water/ice

    private final boolean windows = Platform.get() == Platform.WINDOWS;
    private int width, height;
    private final long[] outImage = new long[OUTPUTS], outView = new long[OUTPUTS];
    private final int[] glTex = new int[OUTPUTS], glMem = new int[OUTPUTS];
    private long atlasImage, atlasView, cloudImage, cloudView, sampler;
    private long setLayout, pipeLayout, module, pipeline, pool, set, queries;
    private long[] params, lightBuf, chunkTable, instBuf, tlas, tlasScratch, chunkScratch;
    private long tlasScratchAddr, chunkScratchAddr, chunkScratchSize;
    private double nsPerTick;
    private int[] blockInfo;
    private float[] blockBoxes;

    /**
     * Per chunk slot and part (index slot * 2 + 0 solid, + 1 water/ice): {geometry buffer, memory, BLAS buffer,
     * BLAS memory, BLAS handle, BLAS address, triangle table address, first cutout triangle}, or null.
     */
    private final long[][] slot = new long[INSTANCES][];
    private final int[] slotX = new int[SLOTS], slotZ = new int[SLOTS];
    private VkCommandBuffer pending;               // chunk builds recorded but not yet submitted
    private final List<long[]> retired = new ArrayList<>(); // chunk resources to free once the GPU is done with them

    private VkLive() {}

    // ------------------------------------------------------------------ setup

    /**
     * in: width, height (the path tracer's resolution), atlas (int[] ARGB of terrain.png), atlasW, atlasH,
     * clouds (int[] ARGB, 256 x 256), blockInfo (BlockTable's table). Call on the render thread.
     */
    public static Object open(Map<String, Object> in) {
        VkLive v = new VkLive();
        try {
            v.start(in);
            return v;
        } catch (Throwable t) {
            v.close();
            throw t instanceof RuntimeException ? (RuntimeException) t : new RuntimeException(t);
        }
    }

    /** OpenGL textures holding the outputs (light, sky/fog, albedo, extra, geometry A, depth, geometry B). */
    public int[] glTextures() { return glTex.clone(); }
    public Map<String, Object> info() { return out; }

    private void start(Map<String, Object> in) throws Exception {
        width = (Integer) in.get("width");
        height = (Integer) in.get("height");
        blockInfo = (int[]) in.get("blockInfo");
        blockBoxes = (float[]) in.get("blockBox");

        GLCapabilities caps;
        try { caps = GL.getCapabilities(); } catch (IllegalStateException e) { caps = GL.createCapabilities(); }
        if (!caps.GL_EXT_memory_object || !(windows ? caps.GL_EXT_memory_object_win32 : caps.GL_EXT_memory_object_fd))
            throw new IllegalStateException("OpenGL can't share memory with Vulkan (GL_EXT_memory_object missing)");
        byte[] uuid = null;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            if (GL11C.glGetInteger(EXTMemoryObject.GL_NUM_DEVICE_UUIDS_EXT) > 0) {
                ByteBuffer u = stack.malloc(EXTMemoryObject.GL_UUID_SIZE_EXT);
                EXTMemoryObject.glGetUnsignedBytei_vEXT(EXTMemoryObject.GL_DEVICE_UUID_EXT, 0, u);
                uuid = new byte[EXTMemoryObject.GL_UUID_SIZE_EXT];
                u.get(uuid);
            }
        }
        if (Boolean.getBoolean("betapt.vk.anyDevice")) uuid = null;
        createDevice(uuid, windows ? KHRExternalMemoryWin32.VK_KHR_EXTERNAL_MEMORY_WIN32_EXTENSION_NAME : KHRExternalMemoryFd.VK_KHR_EXTERNAL_MEMORY_FD_EXTENSION_NAME);
        out.put("glRenderer", GL11C.glGetString(GL11C.GL_RENDERER));

        // ---- the six shared output images ----
        int handleType = windows ? VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT : VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_FD_BIT;
        int prevTex = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
        for (int i = 0; i < OUTPUTS; i++) {
            outImage[i] = image(width, height, FORMATS[i], VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT, handleType);
            outView[i] = imageView(outImage[i], FORMATS[i]);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                glMem[i] = EXTMemoryObject.glCreateMemoryObjectsEXT();
                EXTMemoryObject.glMemoryObjectParameterivEXT(glMem[i], EXTMemoryObject.GL_DEDICATED_MEMORY_OBJECT_EXT, stack.ints(GL11C.GL_TRUE));
                if (windows) {
                    PointerBuffer handle = stack.mallocPointer(1);
                    check(KHRExternalMemoryWin32.vkGetMemoryWin32HandleKHR(device, VkMemoryGetWin32HandleInfoKHR.calloc(stack).sType$Default()
                            .memory(lastImageMemory).handleType(handleType), handle), "vkGetMemoryWin32HandleKHR");
                    EXTMemoryObjectWin32.glImportMemoryWin32HandleEXT(glMem[i], lastImageSize, EXTMemoryObjectWin32.GL_HANDLE_TYPE_OPAQUE_WIN32_EXT, handle.get(0));
                } else {
                    IntBuffer fd = stack.mallocInt(1);
                    check(KHRExternalMemoryFd.vkGetMemoryFdKHR(device, VkMemoryGetFdInfoKHR.calloc(stack).sType$Default()
                            .memory(lastImageMemory).handleType(handleType), fd), "vkGetMemoryFdKHR");
                    EXTMemoryObjectFD.glImportMemoryFdEXT(glMem[i], lastImageSize, EXTMemoryObjectFD.GL_HANDLE_TYPE_OPAQUE_FD_EXT, fd.get(0));
                }
                glTex[i] = GL11C.glGenTextures();
                GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, glTex[i]);
                EXTMemoryObject.glTexStorageMem2DEXT(GL11C.GL_TEXTURE_2D, 1, GL_FORMATS[i], width, height, glMem[i], 0);
                GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_NEAREST);
                GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_NEAREST);
            }
        }
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, prevTex);
        int err = GL11C.glGetError();
        if (err != 0) throw new IllegalStateException("OpenGL error 0x" + Integer.toHexString(err) + " importing the Vulkan images");

        // ---- textures: Beta's block atlas and clouds ----
        int aw = (Integer) in.get("atlasW"), ah = (Integer) in.get("atlasH");
        atlasImage = sampledImage(aw, ah, (int[]) in.get("atlas"));
        atlasView = imageView(atlasImage);
        cloudImage = sampledImage(256, 256, (int[]) in.get("clouds"));
        cloudView = imageView(cloudImage);

        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer lp = stack.mallocLong(1);
            check(vkCreateSampler(device, VkSamplerCreateInfo.calloc(stack).sType$Default().magFilter(VK_FILTER_NEAREST).minFilter(VK_FILTER_NEAREST)
                    .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE).addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE).maxLod(0), null, lp), "sampler");
            sampler = lp.get(0);
        }

        // ---- buffers ----
        params = hostBuffer(256, VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
        lightBuf = hostBuffer(256 * 16, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
        chunkTable = fastHostBuffer(INSTANCES * 16L, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
        MemoryUtil.memSet(map(chunkTable), 0, INSTANCES * 16L); unmap(chunkTable);
        int asInput = VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;
        instBuf = hostBuffer((long) INSTANCES * VkAccelerationStructureInstanceKHR.SIZEOF, asInput);
        createTlas();
        chunkScratchSize = 32L << 20;
        chunkScratch = buffer(chunkScratchSize + 256, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
        chunkScratchAddr = (address(chunkScratch[0]) + 255) / 256 * 256;

        createPipeline();
    }

    /** An RGBA8 texture the shader samples, filled from ARGB ints. */
    private long sampledImage(int w, int h, int[] argb) {
        long img = image(w, h, VK_FORMAT_R8G8B8A8_UNORM, VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT, 0);
        long[] staging = hostBuffer((long) w * h * 4, VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
        ByteBuffer px = MemoryUtil.memByteBuffer(map(staging), w * h * 4);
        for (int c : argb) px.put((byte) (c >> 16)).put((byte) (c >> 8)).put((byte) c).put((byte) (c >>> 24));
        unmap(staging);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandBuffer cb = beginOneShot();
            imageBarrier(cb, img, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 0, VK_ACCESS_TRANSFER_WRITE_BIT,
                    VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT);
            VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack);
            region.get(0).imageSubresource(s -> s.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1)).imageExtent(e -> e.width(w).height(h).depth(1));
            vkCmdCopyBufferToImage(cb, staging[0], img, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, region);
            imageBarrier(cb, img, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_ACCESS_TRANSFER_WRITE_BIT,
                    VK_ACCESS_SHADER_READ_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
            endOneShot(cb);
        }
        freeBuffer(staging);
        return img;
    }

    private void createTlas() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkAccelerationStructureBuildGeometryInfoKHR info = tlasInfo(stack);
            VkAccelerationStructureBuildSizesInfoKHR sizes = VkAccelerationStructureBuildSizesInfoKHR.calloc(stack).sType$Default();
            vkGetAccelerationStructureBuildSizesKHR(device, VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, info, stack.ints(INSTANCES), sizes);
            long[] storage = buffer(sizes.accelerationStructureSize(),
                    VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
            LongBuffer lp = stack.mallocLong(1);
            check(vkCreateAccelerationStructureKHR(device, VkAccelerationStructureCreateInfoKHR.calloc(stack).sType$Default()
                    .buffer(storage[0]).size(sizes.accelerationStructureSize()).type(VK_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL_KHR), null, lp), "TLAS");
            tlas = new long[]{storage[0], storage[1], lp.get(0)};
            tlasScratch = buffer(sizes.buildScratchSize() + 256, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT,
                    VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
            tlasScratchAddr = (address(tlasScratch[0]) + 255) / 256 * 256;
        }
    }

    private VkAccelerationStructureBuildGeometryInfoKHR tlasInfo(MemoryStack stack) {
        VkAccelerationStructureGeometryKHR.Buffer g = VkAccelerationStructureGeometryKHR.calloc(1, stack);
        g.get(0).sType$Default().geometryType(VK_GEOMETRY_TYPE_INSTANCES_KHR);
        g.get(0).geometry().instances().sType$Default().arrayOfPointers(false)
                .data(VkDeviceOrHostAddressConstKHR.calloc(stack).deviceAddress(instBuf == null ? 0 : address(instBuf[0])));
        return VkAccelerationStructureBuildGeometryInfoKHR.calloc(stack).sType$Default().type(VK_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL_KHR)
                .flags(VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR).mode(VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR)
                .geometryCount(1).pGeometries(g);
    }

    private void createPipeline() throws Exception {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            int[] types = {VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,
                    VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,
                    VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,
                    VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE};
            VkDescriptorSetLayoutBinding.Buffer b = VkDescriptorSetLayoutBinding.calloc(types.length, stack);
            VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(types.length, stack);
            for (int i = 0; i < types.length; i++) {
                b.get(i).binding(i).descriptorType(types[i]).descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
                sizes.get(i).type(types[i]).descriptorCount(1);
            }
            LongBuffer lp = stack.mallocLong(1);
            check(vkCreateDescriptorSetLayout(device, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default().pBindings(b), null, lp), "descriptor layout");
            setLayout = lp.get(0);
            check(vkCreatePipelineLayout(device, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default().pSetLayouts(stack.longs(setLayout)), null, lp), "pipeline layout");
            pipeLayout = lp.get(0);
            ByteBuffer spv;
            try (InputStream s = VkLive.class.getResourceAsStream("/vkpath.spv")) {
                if (s == null) throw new IllegalStateException("vkpath.spv missing");
                byte[] bytes = s.readAllBytes();
                spv = stack.malloc(bytes.length);
                spv.put(bytes).flip();
            }
            check(vkCreateShaderModule(device, VkShaderModuleCreateInfo.calloc(stack).sType$Default().pCode(spv), null, lp), "shader module");
            module = lp.get(0);
            VkComputePipelineCreateInfo.Buffer pci = VkComputePipelineCreateInfo.calloc(1, stack);
            pci.get(0).sType$Default().layout(pipeLayout).stage(VkPipelineShaderStageCreateInfo.calloc(stack).sType$Default()
                    .stage(VK_SHADER_STAGE_COMPUTE_BIT).module(module).pName(stack.UTF8("main")));
            check(vkCreateComputePipelines(device, VK_NULL_HANDLE, pci, null, lp), "compute pipeline");
            pipeline = lp.get(0);
            check(vkCreateDescriptorPool(device, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default().maxSets(1).pPoolSizes(sizes), null, lp), "descriptor pool");
            pool = lp.get(0);
            check(vkAllocateDescriptorSets(device, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                    .descriptorPool(pool).pSetLayouts(stack.longs(setLayout)), lp), "descriptor set");
            set = lp.get(0);

            VkWriteDescriptorSet.Buffer w = VkWriteDescriptorSet.calloc(types.length, stack);
            VkWriteDescriptorSetAccelerationStructureKHR asWrite = VkWriteDescriptorSetAccelerationStructureKHR.calloc(stack)
                    .sType$Default().pAccelerationStructures(stack.longs(tlas[2]));
            w.get(0).sType$Default().pNext(asWrite.address()).dstSet(set).dstBinding(0).descriptorCount(1).descriptorType(types[0]);
            for (int i = 0; i < OUTPUTS; i++) {
                int binding = i < 6 ? 1 + i : 12; // geometry B is binding 12
                w.get(binding).sType$Default().dstSet(set).dstBinding(binding).descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                        .pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(outView[i]).imageLayout(VK_IMAGE_LAYOUT_GENERAL));
            }
            w.get(7).sType$Default().dstSet(set).dstBinding(7).descriptorCount(1).descriptorType(types[7])
                    .pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack).buffer(params[0]).range(VK_WHOLE_SIZE));
            w.get(8).sType$Default().dstSet(set).dstBinding(8).descriptorCount(1).descriptorType(types[8])
                    .pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack).buffer(lightBuf[0]).range(VK_WHOLE_SIZE));
            w.get(9).sType$Default().dstSet(set).dstBinding(9).descriptorCount(1).descriptorType(types[9])
                    .pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack).buffer(chunkTable[0]).range(VK_WHOLE_SIZE));
            w.get(10).sType$Default().dstSet(set).dstBinding(10).descriptorCount(1).descriptorType(types[10])
                    .pImageInfo(VkDescriptorImageInfo.calloc(1, stack).sampler(sampler).imageView(atlasView).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
            w.get(11).sType$Default().dstSet(set).dstBinding(11).descriptorCount(1).descriptorType(types[11])
                    .pImageInfo(VkDescriptorImageInfo.calloc(1, stack).sampler(sampler).imageView(cloudView).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
            vkUpdateDescriptorSets(device, w, null);

            check(vkCreateQueryPool(device, VkQueryPoolCreateInfo.calloc(stack).sType$Default()
                    .queryType(VK_QUERY_TYPE_TIMESTAMP).queryCount(4), null, lp), "query pool");
            queries = lp.get(0);
            VkPhysicalDeviceProperties props = VkPhysicalDeviceProperties.calloc(stack);
            vkGetPhysicalDeviceProperties(physical, props);
            nsPerTick = props.limits().timestampPeriod();

            VkCommandBuffer cb = beginOneShot();
            for (long img : outImage)
                imageBarrier(cb, img, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL, 0, VK_ACCESS_SHADER_WRITE_BIT,
                        VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
            endOneShot(cb);
        }
    }

    // ------------------------------------------------------------------ chunks

    /**
     * Hands over one chunk: ids and meta as Beta stores them, biome tints per column (x * 16 + z).
     * Its two search trees (solid blocks; water and ice) are recorded now and built at the next flushChunks().
     */
    public void setChunk(int s, int cx, int cz, byte[] ids, byte[] meta, int[] grass, int[] foliage) {
        dropChunk(s);
        slotX[s] = cx;
        slotZ[s] = cz;
        ChunkMesher m = new ChunkMesher(ids, meta, grass, foliage, blockInfo, blockBoxes);
        slot[s * 2] = buildPart(new ChunkMesher.Group[]{m.opaque, m.cutout}, new boolean[]{true, false});
        slot[s * 2 + 1] = buildPart(new ChunkMesher.Group[]{m.clear}, new boolean[]{false});
    }

    /** One search tree from up to two groups of squares (geometry 0 and 1); null if they're all empty. */
    private long[] buildPart(ChunkMesher.Group[] groups, boolean[] opaque) {
        int quads = 0;
        for (ChunkMesher.Group g : groups) quads += g.quads;
        if (quads == 0) return null;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long vBytes = quads * 48L, iBytes = quads * 24L, nBytes = (long) quads * 2 * ChunkMesher.INTS_PER_TRI * 4;
            long iOff = vBytes, nOff = (vBytes + iBytes + 15) / 16 * 16;
            long[] geo = fastHostBuffer(nOff + nBytes, VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR
                    | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
            long ptr = map(geo);
            int q0 = 0;
            for (ChunkMesher.Group g : groups) { // groups one after the other; indices shifted to the shared vertex list
                MemoryUtil.memFloatBuffer(ptr + q0 * 48L, g.quads * 12).put(g.v, 0, g.quads * 12);
                IntBuffer ib = MemoryUtil.memIntBuffer(ptr + iOff + q0 * 24L, g.quads * 6);
                for (int i = 0; i < g.quads * 6; i++) ib.put(g.idx[i] + q0 * 4);
                MemoryUtil.memIntBuffer(ptr + nOff + q0 * 2L * ChunkMesher.INTS_PER_TRI * 4, g.quads * 2 * ChunkMesher.INTS_PER_TRI)
                        .put(g.tri, 0, g.quads * 2 * ChunkMesher.INTS_PER_TRI);
                q0 += g.quads;
            }
            unmap(geo);
            long base = address(geo[0]);

            int nGeo = 0;
            for (ChunkMesher.Group g : groups) if (g.quads > 0) nGeo++;
            VkAccelerationStructureGeometryKHR.Buffer gb = VkAccelerationStructureGeometryKHR.calloc(nGeo, stack);
            VkAccelerationStructureBuildRangeInfoKHR.Buffer range = VkAccelerationStructureBuildRangeInfoKHR.calloc(nGeo, stack);
            IntBuffer counts = stack.mallocInt(nGeo);
            int gi = 0, first = 0, cutoutBase = 0;
            for (int k = 0; k < groups.length; k++) {
                ChunkMesher.Group g = groups[k];
                if (g.quads > 0) {
                    if (gi == 1) cutoutBase = first * 2; // the shader adds this for geometry 1
                    gb.get(gi).sType$Default().geometryType(VK_GEOMETRY_TYPE_TRIANGLES_KHR).flags(opaque[k] ? VK_GEOMETRY_OPAQUE_BIT_KHR : 0);
                    gb.get(gi).geometry().triangles().sType$Default().vertexFormat(VK_FORMAT_R32G32B32_SFLOAT)
                            .vertexData(VkDeviceOrHostAddressConstKHR.calloc(stack).deviceAddress(base)).vertexStride(12)
                            .maxVertex(quads * 4 - 1).indexType(VK_INDEX_TYPE_UINT32)
                            .indexData(VkDeviceOrHostAddressConstKHR.calloc(stack).deviceAddress(base + iOff + first * 24L));
                    range.get(gi).primitiveCount(g.quads * 2);
                    counts.put(gi, g.quads * 2);
                    gi++;
                }
                first += g.quads;
            }
            // only the cutout group present: it's geometry 0, but its triangles still sit after the (empty) opaque ones, at 0
            VkAccelerationStructureBuildGeometryInfoKHR.Buffer info = VkAccelerationStructureBuildGeometryInfoKHR.calloc(1, stack);
            info.get(0).sType$Default().type(VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR)
                    .flags(VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR).mode(VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR)
                    .geometryCount(nGeo).pGeometries(gb);
            VkAccelerationStructureBuildSizesInfoKHR sizes = VkAccelerationStructureBuildSizesInfoKHR.calloc(stack).sType$Default();
            vkGetAccelerationStructureBuildSizesKHR(device, VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, info.get(0), counts, sizes);
            long[] storage = buffer(sizes.accelerationStructureSize(),
                    VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
            LongBuffer lp = stack.mallocLong(1);
            check(vkCreateAccelerationStructureKHR(device, VkAccelerationStructureCreateInfoKHR.calloc(stack).sType$Default()
                    .buffer(storage[0]).size(sizes.accelerationStructureSize()).type(VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR), null, lp), "BLAS");
            long handle = lp.get(0);
            long scratchAddr = chunkScratchAddr;
            if (sizes.buildScratchSize() > chunkScratchSize) {
                long[] big = buffer(sizes.buildScratchSize() + 256, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT,
                        VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
                retired.add(new long[]{big[0], big[1], 0});
                scratchAddr = (address(big[0]) + 255) / 256 * 256;
            }
            info.get(0).dstAccelerationStructure(handle).scratchData(VkDeviceOrHostAddressKHR.calloc(stack).deviceAddress(scratchAddr));
            if (pending == null) pending = beginOneShot();
            else { // builds share the scratch space: each waits for the one before
                VkMemoryBarrier.Buffer mb = VkMemoryBarrier.calloc(1, stack);
                mb.get(0).sType$Default().srcAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR)
                        .dstAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR | VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR);
                vkCmdPipelineBarrier(pending, VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR,
                        VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR, 0, mb, null, null);
            }
            vkCmdBuildAccelerationStructuresKHR(pending, info, stack.mallocPointer(1).put(0, range.address()));
            long addr = vkGetAccelerationStructureDeviceAddressKHR(device, VkAccelerationStructureDeviceAddressInfoKHR.calloc(stack)
                    .sType$Default().accelerationStructure(handle));
            return new long[]{geo[0], geo[1], storage[0], storage[1], handle, addr, base + nOff, cutoutBase};
        }
    }

    /** Removes a chunk (unloaded, or about to be replaced). */
    public void dropChunk(int s) {
        for (int part = 0; part < 2; part++) {
            long[] r = slot[s * 2 + part];
            if (r == null) continue;
            retired.add(r);
            slot[s * 2 + part] = null;
        }
    }

    /** Builds everything setChunk recorded, waits, and frees replaced chunks. */
    public void flushChunks() {
        if (pending != null) { endOneShot(pending); pending = null; }
        if (!retired.isEmpty()) {
            vkDeviceWaitIdle(device);
            for (long[] r : retired) {
                if (r.length >= 6) {
                    vkDestroyAccelerationStructureKHR(device, r[4], null);
                    freeBuffer(new long[]{r[2], r[3]});
                }
                freeBuffer(new long[]{r[0], r[1]});
            }
            retired.clear();
        }
        // table the shader reads: where each chunk part's triangle info is
        ByteBuffer t = MemoryUtil.memByteBuffer(map(chunkTable), INSTANCES * 16);
        for (int i = 0; i < INSTANCES; i++) {
            long[] r = slot[i];
            t.putLong(i * 16, r == null ? 0 : r[6]);
            t.putInt(i * 16 + 8, r == null ? 0 : (int) r[7]);
            t.putInt(i * 16 + 12, 0);
        }
        unmap(chunkTable);
        out.put("chunks", count());
    }

    private int count() {
        int n = 0;
        for (long[] r : slot) if (r != null) n++;
        return n;
    }

    // ------------------------------------------------------------------ frame

    /**
     * One frame. f: 44 floats (11 vec4, see vkpath.comp Params), iv: 8 ints (resolution, frame, light
     * count, camera block, debug mask), lights: light count * 4 floats. Returns the GPU time in ms.
     */
    public double trace(float[] f, int[] iv, float[] lights) {
        flushChunks();
        GL11C.glFinish(); // OpenGL must be done reading last frame's images
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer p = MemoryUtil.memByteBuffer(map(params), 256);
            for (int i = 0; i < 44; i++) p.putFloat(i * 4, f[i]);
            for (int i = 0; i < Math.min(iv.length, 12); i++) p.putInt(176 + i * 4, iv[i]);
            unmap(params);
            int nl = Math.min(lights.length / 4, 256);
            if (nl > 0) { MemoryUtil.memFloatBuffer(map(lightBuf), nl * 4).put(lights, 0, nl * 4); unmap(lightBuf); }

            // the top tree: every chunk, moved so the camera's block is at the origin (as in the OpenGL tracer)
            int camX = iv[4], camY = iv[5], camZ = iv[6];
            long ip = map(instBuf);
            int n = 0;
            for (int i = 0; i < INSTANCES; i++) {
                long[] r = slot[i];
                if (r == null) continue;
                int s = i / 2;
                VkAccelerationStructureInstanceKHR inst = VkAccelerationStructureInstanceKHR.create(ip + (long) n * VkAccelerationStructureInstanceKHR.SIZEOF);
                VkTransformMatrixKHR m = inst.transform();
                for (int k = 0; k < 12; k++) m.matrix(k, 0f);
                m.matrix(0, 1f); m.matrix(5, 1f); m.matrix(10, 1f);
                m.matrix(3, slotX[s] * 16 - camX); m.matrix(7, -camY); m.matrix(11, slotZ[s] * 16 - camZ);
                inst.instanceCustomIndex(i).mask((i & 1) == 0 ? 1 : 2).instanceShaderBindingTableRecordOffset(0) // mask: solid 1, water/ice 2
                        .flags(VK_GEOMETRY_INSTANCE_TRIANGLE_FACING_CULL_DISABLE_BIT_KHR).accelerationStructureReference(r[5]);
                n++;
            }
            unmap(instBuf);

            VkCommandBuffer cb = beginOneShot();
            vkCmdResetQueryPool(cb, queries, 0, 4);
            vkCmdWriteTimestamp(cb, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, queries, 0);
            VkAccelerationStructureBuildGeometryInfoKHR.Buffer bi = VkAccelerationStructureBuildGeometryInfoKHR.calloc(1, stack);
            bi.put(0, tlasInfo(stack));
            bi.get(0).dstAccelerationStructure(tlas[2]).scratchData(VkDeviceOrHostAddressKHR.calloc(stack).deviceAddress(tlasScratchAddr));
            VkAccelerationStructureBuildRangeInfoKHR.Buffer range = VkAccelerationStructureBuildRangeInfoKHR.calloc(1, stack);
            range.get(0).primitiveCount(n);
            vkCmdBuildAccelerationStructuresKHR(cb, bi, stack.mallocPointer(1).put(0, range.address()));
            VkMemoryBarrier.Buffer mb = VkMemoryBarrier.calloc(1, stack);
            mb.get(0).sType$Default().srcAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR).dstAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR);
            vkCmdPipelineBarrier(cb, VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, mb, null, null);
            vkCmdWriteTimestamp(cb, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, queries, 1);
            vkCmdBindPipeline(cb, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);
            vkCmdBindDescriptorSets(cb, VK_PIPELINE_BIND_POINT_COMPUTE, pipeLayout, 0, stack.longs(set), null);
            vkCmdDispatch(cb, (width + 7) / 8, (height + 7) / 8, 1);
            vkCmdWriteTimestamp(cb, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, queries, 2);
            VkMemoryBarrier.Buffer done = VkMemoryBarrier.calloc(1, stack);
            done.get(0).sType$Default().srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT).dstAccessMask(VK_ACCESS_MEMORY_READ_BIT);
            vkCmdPipelineBarrier(cb, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, 0, done, null, null);
            endOneShot(cb);
            LongBuffer ts = stack.mallocLong(3);
            check(vkGetQueryPoolResults(device, queries, 0, 3, ts, 8, VK_QUERY_RESULT_64_BIT | VK_QUERY_RESULT_WAIT_BIT), "timestamps");
            out.put("tlasMs", (ts.get(1) - ts.get(0)) * nsPerTick / 1e6);
            out.put("instances", n);
            return (ts.get(2) - ts.get(0)) * nsPerTick / 1e6;
        }
    }

    public void close() {
        if (device != null) {
            vkDeviceWaitIdle(device);
            if (pending != null) { try { endOneShot(pending); } catch (Throwable ignored) {} pending = null; }
            for (int s = 0; s < SLOTS; s++) dropChunk(s);
            for (long[] r : retired) if (r.length >= 6) vkDestroyAccelerationStructureKHR(device, r[4], null);
            retired.clear();
            if (tlas != null) vkDestroyAccelerationStructureKHR(device, tlas[2], null);
            if (queries != 0) vkDestroyQueryPool(device, queries, null);
            if (pool != 0) vkDestroyDescriptorPool(device, pool, null);
            if (pipeline != 0) vkDestroyPipeline(device, pipeline, null);
            if (module != 0) vkDestroyShaderModule(device, module, null);
            if (pipeLayout != 0) vkDestroyPipelineLayout(device, pipeLayout, null);
            if (setLayout != 0) vkDestroyDescriptorSetLayout(device, setLayout, null);
            if (sampler != 0) vkDestroySampler(device, sampler, null);
            for (long v : new long[]{atlasView, cloudView}) if (v != 0) vkDestroyImageView(device, v, null);
            for (long i : new long[]{atlasImage, cloudImage}) if (i != 0) vkDestroyImage(device, i, null);
            for (int i = 0; i < OUTPUTS; i++) {
                if (outView[i] != 0) vkDestroyImageView(device, outView[i], null);
                if (outImage[i] != 0) vkDestroyImage(device, outImage[i], null);
            }
        }
        for (int i = 0; i < OUTPUTS; i++) {
            if (glTex[i] != 0) GL11C.glDeleteTextures(glTex[i]);
            if (glMem[i] != 0) EXTMemoryObject.glDeleteMemoryObjectsEXT(glMem[i]);
            glTex[i] = glMem[i] = 0;
        }
        cleanup(); // frees every buffer and memory, the device and the instance
        device = null;
    }
}
