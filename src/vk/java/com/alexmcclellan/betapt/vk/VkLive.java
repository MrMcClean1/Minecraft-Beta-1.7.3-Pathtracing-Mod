package com.alexmcclellan.betapt.vk;

import org.lwjgl.PointerBuffer;
import org.lwjgl.opengl.EXTMemoryObject;
import org.lwjgl.opengl.EXTMemoryObjectFD;
import org.lwjgl.opengl.EXTMemoryObjectWin32;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.Platform;
import org.lwjgl.vulkan.*;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.HashMap;
import java.util.Map;

import static org.lwjgl.vulkan.KHRAccelerationStructure.*;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK11.*;

/**
 * M8c step 1: hardware ray tracing live, every frame, shown by OpenGL.
 *
 * The picture Vulkan draws lives in GPU memory that OpenGL is given access to as an ordinary
 * texture ("external memory"), so nothing is copied: Vulkan writes the pixels, the game's
 * OpenGL draws that same memory to the screen. For now the two take turns on the CPU (OpenGL
 * finishes, Vulkan traces and finishes, OpenGL carries on), which is simple and safe; GPU-side
 * hand-offs (semaphores) come later.
 *
 * Called by the game (through VkBridge, by reflection) with plain Java values only:
 * open(Map) -> instance, glTexture(), setWorld(Map), trace(float[], int, int), close().
 */
public final class VkLive extends VkBase {
    private int width, height, glTexture, glMemory;
    private long image, view, setLayout, pipeLayout, module, pipeline, pool, set, queries;
    private long[] blas, tlas, vbuf, ibuf, infoBuf, instBuf;
    private double nsPerTick;
    private final boolean windows = Platform.get() == Platform.WINDOWS;

    private VkLive() {}

    /** in: width, height. Must be called on the game's render thread (OpenGL context current). */
    public static Object open(Map<String, Object> in) {
        VkLive v = new VkLive();
        try {
            v.start((Integer) in.get("width"), (Integer) in.get("height"));
            return v;
        } catch (Throwable t) {
            v.close();
            throw t instanceof RuntimeException ? (RuntimeException) t : new RuntimeException(t);
        }
    }

    public int glTexture() { return glTexture; }
    public Map<String, Object> info() { return out; }

    private void start(int w, int h) throws Exception {
        width = w;
        height = h;
        // ---- OpenGL side: which GPU is it on, and can it import memory? ----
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
        if (Boolean.getBoolean("betapt.vk.anyDevice")) uuid = null; // test harness: GL and VK drivers may report different UUIDs
        String memExt = windows ? KHRExternalMemoryWin32.VK_KHR_EXTERNAL_MEMORY_WIN32_EXTENSION_NAME : KHRExternalMemoryFd.VK_KHR_EXTERNAL_MEMORY_FD_EXTENSION_NAME;
        createDevice(uuid, memExt);
        out.put("glRenderer", GL11C.glGetString(GL11C.GL_RENDERER));

        // ---- the shared image ----
        int handleType = windows ? VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT : VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_FD_BIT;
        image = image(w, h, handleType);
        view = imageView(image);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            int prevTex = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
            glMemory = EXTMemoryObject.glCreateMemoryObjectsEXT();
            EXTMemoryObject.glMemoryObjectParameterivEXT(glMemory, EXTMemoryObject.GL_DEDICATED_MEMORY_OBJECT_EXT, stack.ints(GL11C.GL_TRUE));
            if (windows) {
                PointerBuffer handle = stack.mallocPointer(1);
                check(KHRExternalMemoryWin32.vkGetMemoryWin32HandleKHR(device, VkMemoryGetWin32HandleInfoKHR.calloc(stack).sType$Default()
                        .memory(lastImageMemory).handleType(handleType), handle), "vkGetMemoryWin32HandleKHR");
                EXTMemoryObjectWin32.glImportMemoryWin32HandleEXT(glMemory, lastImageSize, EXTMemoryObjectWin32.GL_HANDLE_TYPE_OPAQUE_WIN32_EXT, handle.get(0));
            } else {
                IntBuffer fd = stack.mallocInt(1);
                check(KHRExternalMemoryFd.vkGetMemoryFdKHR(device, VkMemoryGetFdInfoKHR.calloc(stack).sType$Default()
                        .memory(lastImageMemory).handleType(handleType), fd), "vkGetMemoryFdKHR");
                EXTMemoryObjectFD.glImportMemoryFdEXT(glMemory, lastImageSize, EXTMemoryObjectFD.GL_HANDLE_TYPE_OPAQUE_FD_EXT, fd.get(0));
            }
            glTexture = GL11C.glGenTextures();
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, glTexture);
            EXTMemoryObject.glTexStorageMem2DEXT(GL11C.GL_TEXTURE_2D, 1, GL11C.GL_RGBA8, w, h, glMemory, 0);
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_NEAREST);
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_NEAREST);
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, prevTex);
            int err = GL11C.glGetError();
            if (err != 0) throw new IllegalStateException("OpenGL error 0x" + Integer.toHexString(err) + " importing the Vulkan image");
        }

        // ---- pipeline (same shader as the probe) ----
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorSetLayoutBinding.Buffer b = VkDescriptorSetLayoutBinding.calloc(3, stack);
            b.get(0).binding(0).descriptorType(VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR).descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            b.get(1).binding(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            b.get(2).binding(2).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            LongBuffer lp = stack.mallocLong(1);
            check(vkCreateDescriptorSetLayout(device, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default().pBindings(b), null, lp), "descriptor layout");
            setLayout = lp.get(0);
            VkPushConstantRange.Buffer push = VkPushConstantRange.calloc(1, stack);
            push.get(0).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT).offset(0).size(96);
            check(vkCreatePipelineLayout(device, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                    .pSetLayouts(stack.longs(setLayout)).pPushConstantRanges(push), null, lp), "pipeline layout");
            pipeLayout = lp.get(0);
            ByteBuffer spv;
            try (InputStream s = VkLive.class.getResourceAsStream("/vkprobe.spv")) {
                if (s == null) throw new IllegalStateException("vkprobe.spv missing");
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
            VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(3, stack);
            sizes.get(0).type(VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR).descriptorCount(1);
            sizes.get(1).type(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).descriptorCount(1);
            sizes.get(2).type(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1);
            check(vkCreateDescriptorPool(device, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default().maxSets(1).pPoolSizes(sizes), null, lp), "descriptor pool");
            pool = lp.get(0);
            check(vkAllocateDescriptorSets(device, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                    .descriptorPool(pool).pSetLayouts(stack.longs(setLayout)), lp), "descriptor set");
            set = lp.get(0);
            check(vkCreateQueryPool(device, VkQueryPoolCreateInfo.calloc(stack).sType$Default()
                    .queryType(VK_QUERY_TYPE_TIMESTAMP).queryCount(2), null, lp), "query pool");
            queries = lp.get(0);
            VkPhysicalDeviceProperties props = VkPhysicalDeviceProperties.calloc(stack);
            vkGetPhysicalDeviceProperties(physical, props);
            nsPerTick = props.limits().timestampPeriod();

            VkCommandBuffer cb = beginOneShot();
            imageBarrier(cb, image, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL, 0, VK_ACCESS_SHADER_WRITE_BIT,
                    VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
            endOneShot(cb);
        }
    }

    /** (Re)builds the hardware search tree from a block grid (same inputs as the probe). Returns stats. */
    public Map<String, Object> setWorld(Map<String, Object> in) {
        Map<String, Object> r = new HashMap<>();
        long t0 = System.nanoTime();
        Mesher mesh = new Mesher((byte[]) in.get("ids"), (Integer) in.get("sx"), (Integer) in.get("sy"), (Integer) in.get("sz"),
                (boolean[]) in.get("solid"), (int[]) in.get("colors"));
        r.put("triangles", mesh.faces * 2);
        r.put("meshMs", (System.nanoTime() - t0) / 1e6);
        long t1 = System.nanoTime();
        vkDeviceWaitIdle(device);
        dropScene();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            int asInput = VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR | VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;
            vbuf = hostBuffer((long) mesh.verts.length * 4, asInput);
            MemoryUtil.memFloatBuffer(map(vbuf), mesh.verts.length).put(mesh.verts); unmap(vbuf);
            ibuf = hostBuffer((long) mesh.indices.length * 4, asInput);
            MemoryUtil.memIntBuffer(map(ibuf), mesh.indices.length).put(mesh.indices); unmap(ibuf);
            infoBuf = hostBuffer((long) mesh.triInfo.length * 4, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
            MemoryUtil.memIntBuffer(map(infoBuf), mesh.triInfo.length).put(mesh.triInfo); unmap(infoBuf);

            VkAccelerationStructureGeometryKHR.Buffer geo = VkAccelerationStructureGeometryKHR.calloc(1, stack);
            geo.get(0).sType$Default().geometryType(VK_GEOMETRY_TYPE_TRIANGLES_KHR).flags(VK_GEOMETRY_OPAQUE_BIT_KHR);
            geo.get(0).geometry().triangles().sType$Default()
                    .vertexFormat(VK_FORMAT_R32G32B32_SFLOAT)
                    .vertexData(VkDeviceOrHostAddressConstKHR.calloc(stack).deviceAddress(address(vbuf[0])))
                    .vertexStride(12)
                    .maxVertex(Math.max(0, mesh.faces * 4 - 1))
                    .indexType(VK_INDEX_TYPE_UINT32)
                    .indexData(VkDeviceOrHostAddressConstKHR.calloc(stack).deviceAddress(address(ibuf[0])));
            blas = buildAs(VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR, geo, mesh.faces * 2);
            instBuf = hostBuffer(VkAccelerationStructureInstanceKHR.SIZEOF, asInput);
            VkAccelerationStructureInstanceKHR inst = VkAccelerationStructureInstanceKHR.create(map(instBuf));
            inst.transform().matrix(stack.floats(1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0));
            inst.instanceCustomIndex(0).mask(0xFF).instanceShaderBindingTableRecordOffset(0)
                    .flags(VK_GEOMETRY_INSTANCE_TRIANGLE_FACING_CULL_DISABLE_BIT_KHR).accelerationStructureReference(blas[3]);
            unmap(instBuf);
            VkAccelerationStructureGeometryKHR.Buffer tgeo = VkAccelerationStructureGeometryKHR.calloc(1, stack);
            tgeo.get(0).sType$Default().geometryType(VK_GEOMETRY_TYPE_INSTANCES_KHR).flags(VK_GEOMETRY_OPAQUE_BIT_KHR);
            tgeo.get(0).geometry().instances().sType$Default().arrayOfPointers(false)
                    .data(VkDeviceOrHostAddressConstKHR.calloc(stack).deviceAddress(address(instBuf[0])));
            tlas = buildAs(VK_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL_KHR, tgeo, 1);

            VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(3, stack);
            VkWriteDescriptorSetAccelerationStructureKHR asWrite = VkWriteDescriptorSetAccelerationStructureKHR.calloc(stack)
                    .sType$Default().pAccelerationStructures(stack.longs(tlas[2]));
            writes.get(0).sType$Default().pNext(asWrite.address()).dstSet(set).dstBinding(0).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR);
            writes.get(1).sType$Default().dstSet(set).dstBinding(1).descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                    .pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(view).imageLayout(VK_IMAGE_LAYOUT_GENERAL));
            writes.get(2).sType$Default().dstSet(set).dstBinding(2).descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                    .pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack).buffer(infoBuf[0]).offset(0).range(VK_WHOLE_SIZE));
            vkUpdateDescriptorSets(device, writes, null);
        }
        r.put("buildMs", (System.nanoTime() - t1) / 1e6);
        r.put("bvhMB", (blas[4] + tlas[4]) / 1048576.0);
        return r;
    }

    private void dropScene() {
        if (tlas != null) { vkDestroyAccelerationStructureKHR(device, tlas[2], null); freeBuffer(new long[]{tlas[0], tlas[1]}); tlas = null; }
        if (blas != null) { vkDestroyAccelerationStructureKHR(device, blas[2], null); freeBuffer(new long[]{blas[0], blas[1]}); blas = null; }
        freeBuffer(vbuf); freeBuffer(ibuf); freeBuffer(infoBuf); freeBuffer(instBuf);
        vbuf = ibuf = infoBuf = instBuf = null;
    }

    /**
     * One frame into the shared image. cam: the probe's 17 floats (position relative to the
     * grid given to setWorld). Waits for OpenGL to finish first and for Vulkan to finish after,
     * so OpenGL can draw the image straight away. Returns the GPU time of the trace in ms.
     */
    public double trace(float[] cam, int mode, int frame) {
        if (tlas == null) return -1;
        GL11C.glFinish(); // OpenGL must be done with the image from the last frame
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer p = stack.malloc(96);
            p.putFloat(cam[0]).putFloat(cam[1]).putFloat(cam[2]).putFloat(cam[12]);
            p.putFloat(cam[3]).putFloat(cam[4]).putFloat(cam[5]).putFloat(cam[16]);
            p.putFloat(cam[6]).putFloat(cam[7]).putFloat(cam[8]).putFloat(0);
            p.putFloat(cam[9]).putFloat(cam[10]).putFloat(cam[11]).putFloat(0);
            p.putFloat(cam[13]).putFloat(cam[14]).putFloat(cam[15]).putFloat(0);
            p.putInt(mode | 16).putInt(frame).putInt(width).putInt(height); // 16: OpenGL row order
            p.flip();
            VkCommandBuffer cb = beginOneShot();
            vkCmdResetQueryPool(cb, queries, 0, 2);
            vkCmdWriteTimestamp(cb, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, queries, 0);
            vkCmdBindPipeline(cb, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);
            vkCmdBindDescriptorSets(cb, VK_PIPELINE_BIND_POINT_COMPUTE, pipeLayout, 0, stack.longs(set), null);
            vkCmdPushConstants(cb, pipeLayout, VK_SHADER_STAGE_COMPUTE_BIT, 0, p);
            vkCmdDispatch(cb, (width + 7) / 8, (height + 7) / 8, 1);
            vkCmdWriteTimestamp(cb, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, queries, 1);
            VkMemoryBarrier.Buffer done = VkMemoryBarrier.calloc(1, stack);
            done.get(0).sType$Default().srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT).dstAccessMask(VK_ACCESS_MEMORY_READ_BIT);
            vkCmdPipelineBarrier(cb, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, 0, done, null, null);
            endOneShot(cb);
            LongBuffer ts = stack.mallocLong(2);
            check(vkGetQueryPoolResults(device, queries, 0, 2, ts, 8, VK_QUERY_RESULT_64_BIT | VK_QUERY_RESULT_WAIT_BIT), "timestamps");
            return (ts.get(1) - ts.get(0)) * nsPerTick / 1e6;
        }
    }

    public void close() {
        if (device != null) {
            vkDeviceWaitIdle(device);
            dropScene();
            if (queries != 0) vkDestroyQueryPool(device, queries, null);
            if (pool != 0) vkDestroyDescriptorPool(device, pool, null);
            if (pipeline != 0) vkDestroyPipeline(device, pipeline, null);
            if (module != 0) vkDestroyShaderModule(device, module, null);
            if (pipeLayout != 0) vkDestroyPipelineLayout(device, pipeLayout, null);
            if (setLayout != 0) vkDestroyDescriptorSetLayout(device, setLayout, null);
            if (view != 0) vkDestroyImageView(device, view, null);
            if (image != 0) vkDestroyImage(device, image, null);
        }
        if (glTexture != 0) GL11C.glDeleteTextures(glTexture);
        if (glMemory != 0) EXTMemoryObject.glDeleteMemoryObjectsEXT(glMemory);
        glTexture = glMemory = 0;
        cleanup();
        device = null;
    }
}
