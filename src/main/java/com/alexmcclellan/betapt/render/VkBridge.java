package com.alexmcclellan.betapt.render;

import com.alexmcclellan.betapt.BetaPT;
import com.alexmcclellan.betapt.config.BetaPTConfig;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.client.Minecraft;

import java.io.InputStream;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;

/**
 * M8b: runs the Vulkan ray-tracing probe (com.alexmcclellan.betapt.vk.VkProbe, built from
 * src/vk) next to the game.
 *
 * The game uses LWJGL 2; Vulkan needs LWJGL 3, and both put classes in the same package
 * names. So the probe and LWJGL 3 ship inside our jar as resources, get unpacked to
 * .minecraft/betapt/vk/, and load in a class loader of their own that can't see the game's
 * classes at all. The two sides only pass plain Java values (arrays, numbers, strings).
 */
public final class VkBridge {
    private VkBridge() {}

    private static final String[] FILES = {"betapt-vk", "lwjgl", "lwjgl-natives-windows", "lwjgl-vulkan"};

    /** Traces the blocks around the camera with Vulkan ray queries; returns the probe's results (see VkProbe.run). */
    public static Map<String, Object> probe(Minecraft mc, Camera cam, float tanHalfFov, float[] sunDir, float maxDist,
                                            int width, int height, int frames, Path png) {
        Map<String, Object> result;
        try {
            // the blocks: 256 x 128 x 256 around the camera, the same area the path tracer covers at Normal distance
            int sx = 256, sy = 128, sz = 256;
            int ox = (int) Math.floor(cam.x) - sx / 2, oz = (int) Math.floor(cam.z) - sz / 2;
            byte[] ids = new byte[sx * sy * sz];
            for (int y = 0; y < sy; y++)
                for (int z = 0; z < sz; z++)
                    for (int x = 0; x < sx; x++)
                        ids[x + sx * (z + sz * y)] = (byte) mc.world.getBlockId(ox + x, y, oz + z);
            boolean[] solid = new boolean[256];
            for (int id = 1; id < 256; id++) {
                Block b = Block.BLOCKS[id];
                solid[id] = b != null && b.isFullCube() && b.material != Material.WATER && b.material != Material.LAVA;
            }
            float[] c = {(float) (cam.x - ox), (float) cam.y, (float) (cam.z - oz), cam.fx, cam.fy, cam.fz, cam.rx, cam.ry, cam.rz,
                    cam.ux, cam.uy, cam.uz, tanHalfFov, sunDir[0], sunDir[1], sunDir[2], maxDist};
            Map<String, Object> in = new HashMap<>();
            in.put("ids", ids); in.put("sx", sx); in.put("sy", sy); in.put("sz", sz);
            in.put("solid", solid); in.put("colors", BlockPalette.RGB.clone()); in.put("cam", c);
            in.put("width", width); in.put("height", height); in.put("frames", frames);
            in.put("png", png == null ? null : png.toString());

            Path dir = BetaPTConfig.gameDir().resolve("betapt").resolve("vk");
            Files.createDirectories(dir);
            URL[] urls = new URL[FILES.length];
            for (int i = 0; i < FILES.length; i++) {
                Path target = dir.resolve(FILES[i] + ".jar");
                try (InputStream s = VkBridge.class.getResourceAsStream("/assets/betapt/vk/" + FILES[i] + ".bin")) {
                    if (s == null) throw new IllegalStateException("missing " + FILES[i] + " in the mod jar");
                    Files.copy(s, target, StandardCopyOption.REPLACE_EXISTING);
                }
                urls[i] = target.toUri().toURL();
            }
            // LWJGL 2's natives folder (org.lwjgl.librarypath) also holds a 32-bit "lwjgl.dll" that LWJGL 3
            // would try to load; hide that setting while LWJGL 3 starts, so it unpacks its own from the jar
            String lwjgl2Path = System.getProperty("org.lwjgl.librarypath");
            System.clearProperty("org.lwjgl.librarypath");
            try (URLClassLoader loader = new URLClassLoader(urls, ClassLoader.getPlatformClassLoader())) {
                Method run = loader.loadClass("com.alexmcclellan.betapt.vk.VkProbe").getMethod("run", Map.class);
                @SuppressWarnings("unchecked")
                Map<String, Object> r = (Map<String, Object>) run.invoke(null, in);
                result = r;
            } finally {
                if (lwjgl2Path != null) System.setProperty("org.lwjgl.librarypath", lwjgl2Path);
            }
        } catch (Throwable t) {
            result = new HashMap<>();
            result.put("error", t.toString());
        }
        if (result.containsKey("error")) BetaPT.LOGGER.error("Vulkan probe: {}\n{}", result.get("error"), result.getOrDefault("stack", ""));
        else BetaPT.LOGGER.info("Vulkan probe: {}", result);
        return result;
    }
}
