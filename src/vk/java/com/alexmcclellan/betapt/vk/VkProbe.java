package com.alexmcclellan.betapt.vk;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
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
 * M8b: can the GPU's ray-tracing hardware beat our OpenGL grid walk?
 *
 * A one-off Vulkan program, run beside the game (its own Vulkan device, nothing on screen):
 * it builds a hardware acceleration structure ("BVH", a tree of boxes the RT units search)
 * from the blocks around the test spot, traces the same kinds of rays as the path tracer at
 * the same resolution, times them with GPU timestamps, and saves a picture to check that
 * it saw the right world.
 *
 * Loaded in its own class loader with LWJGL 3 (the game runs on LWJGL 2, and the two can't
 * share one), and called through {@link #run(Map)} with plain Java values only.
 */
public final class VkProbe {
    private VkInstance instance;
    private VkPhysicalDevice physical;
    private VkDevice device;
    private VkQueue queue;
    private int queueFamily;
    private long commandPool;
    private VkPhysicalDeviceMemoryProperties memProps;
    private final List<long[]> buffers = new ArrayList<>(); // {buffer, memory}
    private final Map<String, Object> out = new HashMap<>();

    private VkProbe() {}

    /**
     * in: ids (byte[], x + sx*(z + sz*y)), sx, sy, sz, solid (boolean[256]), colors (int[256]),
     *     cam (float[17]: pos xyz, forward xyz, right xyz, up xyz, tanHalfFovY, sun xyz, maxDist), width, height,
     *     frames (timing repeats), png (output path or null)
     * out: device, error, triangles, meshMs, buildMs, bvhMB, ms.cameraSun, ms.full
     */
    public static Map<String, Object> run(Map<String, Object> in) {
        VkProbe p = new VkProbe();
        try {
            p.go(in);
        } catch (Throwable t) {
            p.out.put("error", t.toString());
            java.io.StringWriter sw = new java.io.StringWriter();
            t.printStackTrace(new java.io.PrintWriter(sw));
            p.out.put("stack", sw.toString());
        } finally {
            p.cleanup();
        }
        return p.out;
    }

    private static final boolean DEBUG = Boolean.getBoolean("betapt.vk.debug");
    private static void check(int r, String what) {
        if (DEBUG) System.err.println("[vk] " + what + " -> " + r);
        if (r != VK_SUCCESS) throw new IllegalStateException(what + " failed: VkResult " + r);
    }

    private void go(Map<String, Object> in) throws Exception {
        byte[] ids = (byte[]) in.get("ids");
        int sx = (Integer) in.get("sx"), sy = (Integer) in.get("sy"), sz = (Integer) in.get("sz");
        float[] cam = (float[]) in.get("cam");
        int w = (Integer) in.get("width"), h = (Integer) in.get("height"), frames = (Integer) in.get("frames");
        String png = (String) in.get("png");

        long t0 = System.nanoTime();
        Mesher mesh = new Mesher(ids, sx, sy, sz, (boolean[]) in.get("solid"), (int[]) in.get("colors"));
        out.put("triangles", mesh.faces * 2);
        out.put("meshMs", (System.nanoTime() - t0) / 1e6);

        createDevice();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // ---- geometry buffers (read by the BVH build) ----
            int asInput = VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;
            long[] vbuf = hostBuffer((long) mesh.verts.length * 4, asInput);
            MemoryUtil.memFloatBuffer(map(vbuf), mesh.verts.length).put(mesh.verts); unmap(vbuf);
            long[] ibuf = hostBuffer((long) mesh.indices.length * 4, asInput);
            MemoryUtil.memIntBuffer(map(ibuf), mesh.indices.length).put(mesh.indices); unmap(ibuf);
            long[] infoBuf = hostBuffer((long) mesh.triInfo.length * 4, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
            MemoryUtil.memIntBuffer(map(infoBuf), mesh.triInfo.length).put(mesh.triInfo); unmap(infoBuf);

            // ---- bottom level: the triangles ----
            long t1 = System.nanoTime();
            VkAccelerationStructureGeometryKHR.Buffer geo = VkAccelerationStructureGeometryKHR.calloc(1, stack);
            geo.get(0).sType$Default().geometryType(VK_GEOMETRY_TYPE_TRIANGLES_KHR).flags(VK_GEOMETRY_OPAQUE_BIT_KHR);
            geo.get(0).geometry().triangles().sType$Default()
                    .vertexFormat(VK_FORMAT_R32G32B32_SFLOAT)
                    .vertexData(VkDeviceOrHostAddressConstKHR.calloc(stack).deviceAddress(address(vbuf[0])))
                    .vertexStride(12)
                    .maxVertex(mesh.faces * 4 - 1)
                    .indexType(VK_INDEX_TYPE_UINT32)
                    .indexData(VkDeviceOrHostAddressConstKHR.calloc(stack).deviceAddress(address(ibuf[0])));
            long[] blas = buildAs(VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR, geo, mesh.faces * 2);

            // ---- top level: one instance of it ----
            long[] instBuf = hostBuffer(VkAccelerationStructureInstanceKHR.SIZEOF, asInput);
            VkAccelerationStructureInstanceKHR inst = VkAccelerationStructureInstanceKHR.create(map(instBuf));
            inst.transform().matrix(stack.floats(1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0));
            inst.instanceCustomIndex(0).mask(0xFF).instanceShaderBindingTableRecordOffset(0)
                    .flags(VK_GEOMETRY_INSTANCE_TRIANGLE_FACING_CULL_DISABLE_BIT_KHR)
                    .accelerationStructureReference(blas[3]);

            unmap(instBuf);
            VkAccelerationStructureGeometryKHR.Buffer tgeo = VkAccelerationStructureGeometryKHR.calloc(1, stack);
            tgeo.get(0).sType$Default().geometryType(VK_GEOMETRY_TYPE_INSTANCES_KHR).flags(VK_GEOMETRY_OPAQUE_BIT_KHR);
            tgeo.get(0).geometry().instances().sType$Default().arrayOfPointers(false)
                    .data(VkDeviceOrHostAddressConstKHR.calloc(stack).deviceAddress(address(instBuf[0])));
            long[] tlas = buildAs(VK_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL_KHR, tgeo, 1);
            out.put("buildMs", (System.nanoTime() - t1) / 1e6);
            out.put("bvhMB", (blas[4] + tlas[4]) / 1048576.0);

            // ---- output image + readback buffer ----
            long image = image(w, h);
            long view = imageView(image);
            long[] readback = hostBuffer((long) w * h * 4, VK_BUFFER_USAGE_TRANSFER_DST_BIT);

            // ---- pipeline ----
            VkDescriptorSetLayoutBinding.Buffer b = VkDescriptorSetLayoutBinding.calloc(3, stack);
            b.get(0).binding(0).descriptorType(VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR).descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            b.get(1).binding(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            b.get(2).binding(2).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            LongBuffer lp = stack.mallocLong(1);
            check(vkCreateDescriptorSetLayout(device, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default().pBindings(b), null, lp), "descriptor layout");
            long setLayout = lp.get(0);
            VkPushConstantRange.Buffer push = VkPushConstantRange.calloc(1, stack);
            push.get(0).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT).offset(0).size(96);
            check(vkCreatePipelineLayout(device, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                    .pSetLayouts(stack.longs(setLayout)).pPushConstantRanges(push), null, lp), "pipeline layout");
            long pipeLayout = lp.get(0);
            ByteBuffer spv;
            try (InputStream s = VkProbe.class.getResourceAsStream("/vkprobe.spv")) {
                if (s == null) throw new IllegalStateException("vkprobe.spv missing");
                byte[] bytes = s.readAllBytes();
                spv = stack.malloc(bytes.length);
                spv.put(bytes).flip();
            }
            check(vkCreateShaderModule(device, VkShaderModuleCreateInfo.calloc(stack).sType$Default().pCode(spv), null, lp), "shader module");
            long module = lp.get(0);
            VkComputePipelineCreateInfo.Buffer pci = VkComputePipelineCreateInfo.calloc(1, stack);
            pci.get(0).sType$Default().layout(pipeLayout).stage(VkPipelineShaderStageCreateInfo.calloc(stack).sType$Default()
                    .stage(VK_SHADER_STAGE_COMPUTE_BIT).module(module).pName(stack.UTF8("main")));
            check(vkCreateComputePipelines(device, VK_NULL_HANDLE, pci, null, lp), "compute pipeline");
            long pipeline = lp.get(0);

            VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(3, stack);
            sizes.get(0).type(VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR).descriptorCount(1);
            sizes.get(1).type(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).descriptorCount(1);
            sizes.get(2).type(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1);
            check(vkCreateDescriptorPool(device, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default().maxSets(1).pPoolSizes(sizes), null, lp), "descriptor pool");
            long pool = lp.get(0);
            check(vkAllocateDescriptorSets(device, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                    .descriptorPool(pool).pSetLayouts(stack.longs(setLayout)), lp), "descriptor set");
            long set = lp.get(0);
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

            check(vkCreateQueryPool(device, VkQueryPoolCreateInfo.calloc(stack).sType$Default()
                    .queryType(VK_QUERY_TYPE_TIMESTAMP).queryCount(2), null, lp), "query pool");
            long queries = lp.get(0);
            VkPhysicalDeviceProperties props = VkPhysicalDeviceProperties.calloc(stack);
            vkGetPhysicalDeviceProperties(physical, props);
            double nsPerTick = props.limits().timestampPeriod();

            // image to GENERAL once
            VkCommandBuffer cb = beginOneShot();
            imageBarrier(cb, image, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL, 0, VK_ACCESS_SHADER_WRITE_BIT,
                    VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
            endOneShot(cb);

            // ---- time both modes ----
            ByteBuffer pushData = stack.malloc(96);
            String[] names = {"ms.cameraSun", "ms.full"};
            for (int mode = 0; mode < 2; mode++) {
                double total = 0;
                int counted = 0;
                for (int f = 0; f < frames + 3; f++) {
                    pushData.clear();
                    pushData.putFloat(cam[0]).putFloat(cam[1]).putFloat(cam[2]).putFloat(cam[12]);
                    pushData.putFloat(cam[3]).putFloat(cam[4]).putFloat(cam[5]).putFloat(cam[16]);
                    pushData.putFloat(cam[6]).putFloat(cam[7]).putFloat(cam[8]).putFloat(0);
                    pushData.putFloat(cam[9]).putFloat(cam[10]).putFloat(cam[11]).putFloat(0);
                    pushData.putFloat(cam[13]).putFloat(cam[14]).putFloat(cam[15]).putFloat(0);
                    pushData.putInt(mode).putInt(f).putInt(w).putInt(h);
                    pushData.flip();
                    cb = beginOneShot();
                    vkCmdResetQueryPool(cb, queries, 0, 2);
                    vkCmdWriteTimestamp(cb, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, queries, 0);
                    vkCmdBindPipeline(cb, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);
                    vkCmdBindDescriptorSets(cb, VK_PIPELINE_BIND_POINT_COMPUTE, pipeLayout, 0, stack.longs(set), null);
                    vkCmdPushConstants(cb, pipeLayout, VK_SHADER_STAGE_COMPUTE_BIT, 0, pushData);
                    vkCmdDispatch(cb, (w + 7) / 8, (h + 7) / 8, 1);
                    vkCmdWriteTimestamp(cb, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, queries, 1);
                    endOneShot(cb);
                    LongBuffer ts = stack.mallocLong(2);
                    check(vkGetQueryPoolResults(device, queries, 0, 2, ts, 8, VK_QUERY_RESULT_64_BIT | VK_QUERY_RESULT_WAIT_BIT), "timestamps");
                    if (f >= 3) { total += (ts.get(1) - ts.get(0)) * nsPerTick / 1e6; counted++; } // first frames warm caches
                }
                out.put(names[mode], total / Math.max(1, counted));
            }

            // ---- picture of the last (full) frame ----
            if (png != null) {
                cb = beginOneShot();
                imageBarrier(cb, image, VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_GENERAL, VK_ACCESS_SHADER_WRITE_BIT, VK_ACCESS_TRANSFER_READ_BIT,
                        VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT);
                VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack);
                region.get(0).imageSubresource(s -> s.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1))
                        .imageExtent(e -> e.width(w).height(h).depth(1));
                vkCmdCopyImageToBuffer(cb, image, VK_IMAGE_LAYOUT_GENERAL, readback[0], region);
                endOneShot(cb);
                ByteBuffer px = MemoryUtil.memByteBuffer(map(readback), w * h * 4);
                BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
                for (int y = 0; y < h; y++)
                    for (int x = 0; x < w; x++) {
                        int i = (y * w + x) * 4;
                        img.setRGB(x, y, ((px.get(i) & 0xff) << 16) | ((px.get(i + 1) & 0xff) << 8) | (px.get(i + 2) & 0xff));
                    }
                unmap(readback);
                ImageIO.write(img, "png", new File(png));
            }

            vkDeviceWaitIdle(device);
            vkDestroyQueryPool(device, queries, null);
            vkDestroyDescriptorPool(device, pool, null);
            vkDestroyPipeline(device, pipeline, null);
            vkDestroyShaderModule(device, module, null);
            vkDestroyPipelineLayout(device, pipeLayout, null);
            vkDestroyDescriptorSetLayout(device, setLayout, null);
            vkDestroyImageView(device, view, null);
            vkDestroyImage(device, image, null);
            vkDestroyAccelerationStructureKHR(device, tlas[2], null);
            vkDestroyAccelerationStructureKHR(device, blas[2], null);
        }
    }

    // ---------------------------------------------------------------- device

    private void createDevice() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkApplicationInfo app = VkApplicationInfo.calloc(stack).sType$Default()
                    .pApplicationName(stack.UTF8("BetaPT RT probe")).apiVersion(VK_API_VERSION_1_2);
            PointerBuffer pp = stack.mallocPointer(1);
            check(vkCreateInstance(VkInstanceCreateInfo.calloc(stack).sType$Default().pApplicationInfo(app), null, pp), "vkCreateInstance");
            instance = new VkInstance(pp.get(0), VkInstanceCreateInfo.calloc(stack).sType$Default().pApplicationInfo(app));

            IntBuffer n = stack.mallocInt(1);
            vkEnumeratePhysicalDevices(instance, n, null);
            PointerBuffer devs = stack.mallocPointer(n.get(0));
            vkEnumeratePhysicalDevices(instance, n, devs);
            StringBuilder seen = new StringBuilder();
            VkPhysicalDevice best = null;
            int bestScore = -1;
            for (int i = 0; i < devs.capacity(); i++) {
                VkPhysicalDevice d = new VkPhysicalDevice(devs.get(i), instance);
                VkPhysicalDeviceProperties p = VkPhysicalDeviceProperties.calloc(stack);
                vkGetPhysicalDeviceProperties(d, p);
                boolean rt = hasExtensions(d, KHRAccelerationStructure.VK_KHR_ACCELERATION_STRUCTURE_EXTENSION_NAME,
                        KHRRayQuery.VK_KHR_RAY_QUERY_EXTENSION_NAME, KHRDeferredHostOperations.VK_KHR_DEFERRED_HOST_OPERATIONS_EXTENSION_NAME);
                seen.append(p.deviceNameString()).append(rt ? " (ray tracing)" : " (no ray tracing)").append("; ");
                int score = !rt ? -1 : p.deviceType() == VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU ? 3 : p.deviceType() == VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU ? 2 : 1;
                if (score > bestScore) { bestScore = score; best = d; }
            }
            out.put("devices", seen.toString());
            if (best == null || bestScore < 0) throw new IllegalStateException("no Vulkan device with ray queries: " + seen);
            physical = best;
            VkPhysicalDeviceProperties p = VkPhysicalDeviceProperties.calloc(stack);
            vkGetPhysicalDeviceProperties(physical, p);
            out.put("device", p.deviceNameString() + ", Vulkan " + VK_API_VERSION_MAJOR(p.apiVersion()) + "." + VK_API_VERSION_MINOR(p.apiVersion())
                    + "." + VK_API_VERSION_PATCH(p.apiVersion()) + ", driver " + p.driverVersion());
            memProps = VkPhysicalDeviceMemoryProperties.malloc();
            vkGetPhysicalDeviceMemoryProperties(physical, memProps);

            vkGetPhysicalDeviceQueueFamilyProperties(physical, n, null);
            VkQueueFamilyProperties.Buffer qf = VkQueueFamilyProperties.calloc(n.get(0), stack);
            vkGetPhysicalDeviceQueueFamilyProperties(physical, n, qf);
            queueFamily = -1;
            for (int i = 0; i < qf.capacity(); i++)
                if ((qf.get(i).queueFlags() & VK_QUEUE_COMPUTE_BIT) != 0 && qf.get(i).timestampValidBits() > 0) { queueFamily = i; break; }
            if (queueFamily < 0) throw new IllegalStateException("no compute queue with timestamps");

            VkPhysicalDeviceRayQueryFeaturesKHR rq = VkPhysicalDeviceRayQueryFeaturesKHR.calloc(stack).sType$Default().rayQuery(true);
            VkPhysicalDeviceAccelerationStructureFeaturesKHR as = VkPhysicalDeviceAccelerationStructureFeaturesKHR.calloc(stack)
                    .sType$Default().accelerationStructure(true).pNext(rq.address());
            VkPhysicalDeviceVulkan12Features v12 = VkPhysicalDeviceVulkan12Features.calloc(stack).sType$Default()
                    .bufferDeviceAddress(true).pNext(as.address());
            VkDeviceQueueCreateInfo.Buffer qci = VkDeviceQueueCreateInfo.calloc(1, stack);
            qci.get(0).sType$Default().queueFamilyIndex(queueFamily).pQueuePriorities(stack.floats(1f));
            PointerBuffer exts = stack.pointers(stack.UTF8(KHRAccelerationStructure.VK_KHR_ACCELERATION_STRUCTURE_EXTENSION_NAME),
                    stack.UTF8(KHRRayQuery.VK_KHR_RAY_QUERY_EXTENSION_NAME),
                    stack.UTF8(KHRDeferredHostOperations.VK_KHR_DEFERRED_HOST_OPERATIONS_EXTENSION_NAME));
            VkDeviceCreateInfo dci = VkDeviceCreateInfo.calloc(stack).sType$Default().pNext(v12.address())
                    .pQueueCreateInfos(qci).ppEnabledExtensionNames(exts);
            check(vkCreateDevice(physical, dci, null, pp), "vkCreateDevice");
            device = new VkDevice(pp.get(0), physical, dci, VK_API_VERSION_1_2);
            vkGetDeviceQueue(device, queueFamily, 0, pp);
            queue = new VkQueue(pp.get(0), device);
            LongBuffer lp = stack.mallocLong(1);
            check(vkCreateCommandPool(device, VkCommandPoolCreateInfo.calloc(stack).sType$Default()
                    .queueFamilyIndex(queueFamily).flags(VK_COMMAND_POOL_CREATE_TRANSIENT_BIT), null, lp), "command pool");
            commandPool = lp.get(0);
        }
    }

    private static boolean hasExtensions(VkPhysicalDevice d, String... names) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer n = stack.mallocInt(1);
            vkEnumerateDeviceExtensionProperties(d, (ByteBuffer) null, n, null);
            VkExtensionProperties.Buffer ext = VkExtensionProperties.malloc(n.get(0), stack);
            vkEnumerateDeviceExtensionProperties(d, (ByteBuffer) null, n, ext);
            outer:
            for (String name : names) {
                for (int i = 0; i < ext.capacity(); i++) if (ext.get(i).extensionNameString().equals(name)) continue outer;
                return false;
            }
            return true;
        }
    }

    // ---------------------------------------------------------------- memory

    private int memoryType(int bits, int flags) {
        for (int i = 0; i < memProps.memoryTypeCount(); i++)
            if ((bits & (1 << i)) != 0 && (memProps.memoryTypes(i).propertyFlags() & flags) == flags) return i;
        throw new IllegalStateException("no memory type for flags " + flags);
    }

    /** {buffer, memory} */
    private long[] buffer(long size, int usage, int memFlags) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer lp = stack.mallocLong(1);
            check(vkCreateBuffer(device, VkBufferCreateInfo.calloc(stack).sType$Default().size(Math.max(16, size)).usage(usage)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE), null, lp), "vkCreateBuffer");
            long buf = lp.get(0);
            VkMemoryRequirements req = VkMemoryRequirements.calloc(stack);
            vkGetBufferMemoryRequirements(device, buf, req);
            VkMemoryAllocateFlagsInfo flags = VkMemoryAllocateFlagsInfo.calloc(stack).sType$Default()
                    .flags((usage & VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT) != 0 ? VK_MEMORY_ALLOCATE_DEVICE_ADDRESS_BIT : 0);
            check(vkAllocateMemory(device, VkMemoryAllocateInfo.calloc(stack).sType$Default().pNext(flags.address())
                    .allocationSize(req.size()).memoryTypeIndex(memoryType(req.memoryTypeBits(), memFlags)), null, lp), "vkAllocateMemory");
            long mem = lp.get(0);
            check(vkBindBufferMemory(device, buf, mem, 0), "vkBindBufferMemory");
            long[] r = {buf, mem};
            buffers.add(r);
            return r;
        }
    }

    private long[] hostBuffer(long size, int usage) {
        return buffer(size, usage, VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
    }

    private long map(long[] b) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pp = stack.mallocPointer(1);
            check(vkMapMemory(device, b[1], 0, VK_WHOLE_SIZE, 0, pp), "vkMapMemory");
            return pp.get(0);
        }
    }

    private void unmap(long[] b) { vkUnmapMemory(device, b[1]); }

    private long address(long buffer) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            return vkGetBufferDeviceAddress(device, VkBufferDeviceAddressInfo.calloc(stack).sType$Default().buffer(buffer));
        }
    }

    // ---------------------------------------------------------------- acceleration structures

    /** Builds and waits. Returns {buffer, memory, handle, deviceAddress, sizeBytes}. */
    private long[] buildAs(int type, VkAccelerationStructureGeometryKHR.Buffer geo, int primitives) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkAccelerationStructureBuildGeometryInfoKHR.Buffer info = VkAccelerationStructureBuildGeometryInfoKHR.calloc(1, stack);
            info.get(0).sType$Default().type(type).flags(VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR)
                    .mode(VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR).geometryCount(geo.remaining()).pGeometries(geo); // pGeometries doesn't set the count
            VkAccelerationStructureBuildSizesInfoKHR sizes = VkAccelerationStructureBuildSizesInfoKHR.calloc(stack).sType$Default();
            vkGetAccelerationStructureBuildSizesKHR(device, VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, info.get(0), stack.ints(primitives), sizes);

            long[] storage = buffer(sizes.accelerationStructureSize(),
                    VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
            LongBuffer lp = stack.mallocLong(1);
            check(vkCreateAccelerationStructureKHR(device, VkAccelerationStructureCreateInfoKHR.calloc(stack).sType$Default()
                    .buffer(storage[0]).size(sizes.accelerationStructureSize()).type(type), null, lp), "vkCreateAccelerationStructureKHR");
            long handle = lp.get(0);

            VkPhysicalDeviceAccelerationStructurePropertiesKHR asProps = VkPhysicalDeviceAccelerationStructurePropertiesKHR.calloc(stack).sType$Default();
            VkPhysicalDeviceProperties2 p2 = VkPhysicalDeviceProperties2.calloc(stack).sType$Default().pNext(asProps.address());
            vkGetPhysicalDeviceProperties2(physical, p2);
            long align = Math.max(1, asProps.minAccelerationStructureScratchOffsetAlignment());
            long[] scratch = buffer(sizes.buildScratchSize() + align,
                    VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
            long scratchAddr = (address(scratch[0]) + align - 1) / align * align;

            info.get(0).dstAccelerationStructure(handle).scratchData(VkDeviceOrHostAddressKHR.calloc(stack).deviceAddress(scratchAddr));
            VkAccelerationStructureBuildRangeInfoKHR.Buffer range = VkAccelerationStructureBuildRangeInfoKHR.calloc(1, stack);
            range.get(0).primitiveCount(primitives).primitiveOffset(0).firstVertex(0).transformOffset(0);
            VkCommandBuffer cb = beginOneShot();
            vkCmdBuildAccelerationStructuresKHR(cb, info, stack.pointers(range.address()));
            endOneShot(cb);

            long addr = vkGetAccelerationStructureDeviceAddressKHR(device, VkAccelerationStructureDeviceAddressInfoKHR.calloc(stack)
                    .sType$Default().accelerationStructure(handle));
            return new long[]{storage[0], storage[1], handle, addr, sizes.accelerationStructureSize()};
        }
    }

    // ---------------------------------------------------------------- images and commands

    private long image(int w, int h) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer lp = stack.mallocLong(1);
            check(vkCreateImage(device, VkImageCreateInfo.calloc(stack).sType$Default().imageType(VK_IMAGE_TYPE_2D)
                    .format(VK_FORMAT_R8G8B8A8_UNORM).extent(e -> e.width(w).height(h).depth(1)).mipLevels(1).arrayLayers(1)
                    .samples(VK_SAMPLE_COUNT_1_BIT).tiling(VK_IMAGE_TILING_OPTIMAL)
                    .usage(VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE).initialLayout(VK_IMAGE_LAYOUT_UNDEFINED), null, lp), "vkCreateImage");
            long img = lp.get(0);
            VkMemoryRequirements req = VkMemoryRequirements.calloc(stack);
            vkGetImageMemoryRequirements(device, img, req);
            check(vkAllocateMemory(device, VkMemoryAllocateInfo.calloc(stack).sType$Default().allocationSize(req.size())
                    .memoryTypeIndex(memoryType(req.memoryTypeBits(), VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT)), null, lp), "image memory");
            buffers.add(new long[]{VK_NULL_HANDLE, lp.get(0)});
            check(vkBindImageMemory(device, img, lp.get(0), 0), "vkBindImageMemory");
            return img;
        }
    }

    private long imageView(long image) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer lp = stack.mallocLong(1);
            check(vkCreateImageView(device, VkImageViewCreateInfo.calloc(stack).sType$Default().image(image)
                    .viewType(VK_IMAGE_VIEW_TYPE_2D).format(VK_FORMAT_R8G8B8A8_UNORM)
                    .subresourceRange(r -> r.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1)), null, lp), "vkCreateImageView");
            return lp.get(0);
        }
    }

    private void imageBarrier(VkCommandBuffer cb, long image, int from, int to, int srcAccess, int dstAccess, int srcStage, int dstStage) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageMemoryBarrier.Buffer b = VkImageMemoryBarrier.calloc(1, stack);
            b.get(0).sType$Default().oldLayout(from).newLayout(to).srcAccessMask(srcAccess).dstAccessMask(dstAccess)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).image(image)
                    .subresourceRange(r -> r.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1));
            vkCmdPipelineBarrier(cb, srcStage, dstStage, 0, null, null, b);
        }
    }

    private VkCommandBuffer beginOneShot() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pp = stack.mallocPointer(1);
            check(vkAllocateCommandBuffers(device, VkCommandBufferAllocateInfo.calloc(stack).sType$Default()
                    .commandPool(commandPool).level(VK_COMMAND_BUFFER_LEVEL_PRIMARY).commandBufferCount(1), pp), "command buffer");
            VkCommandBuffer cb = new VkCommandBuffer(pp.get(0), device);
            check(vkBeginCommandBuffer(cb, VkCommandBufferBeginInfo.calloc(stack).sType$Default()
                    .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT)), "begin");
            return cb;
        }
    }

    private void endOneShot(VkCommandBuffer cb) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            check(vkEndCommandBuffer(cb), "end");
            LongBuffer lp = stack.mallocLong(1);
            check(vkCreateFence(device, VkFenceCreateInfo.calloc(stack).sType$Default(), null, lp), "fence");
            long fence = lp.get(0);
            check(vkQueueSubmit(queue, VkSubmitInfo.calloc(stack).sType$Default().pCommandBuffers(stack.pointers(cb)), fence), "submit");
            check(vkWaitForFences(device, lp, true, 60_000_000_000L), "wait");
            vkDestroyFence(device, fence, null);
            vkFreeCommandBuffers(device, commandPool, cb);
        }
    }

    private void cleanup() {
        if (device != null) {
            vkDeviceWaitIdle(device);
            for (long[] b : buffers) {
                if (b[0] != VK_NULL_HANDLE) vkDestroyBuffer(device, b[0], null);
                vkFreeMemory(device, b[1], null);
            }
            if (commandPool != 0) vkDestroyCommandPool(device, commandPool, null);
            vkDestroyDevice(device, null);
        }
        if (memProps != null) memProps.free();
        if (instance != null) vkDestroyInstance(instance, null);
    }
}
