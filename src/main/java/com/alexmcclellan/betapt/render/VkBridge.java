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
 * M8b/M8c: the game's door to the Vulkan code in src/vk (the ray-tracing probe and the live
 * hardware tracer).
 *
 * The game uses LWJGL 2; Vulkan needs LWJGL 3, and both put classes in the same package
 * names. So the Vulkan code and LWJGL 3 ship inside our jar as resources, get unpacked to
 * .minecraft/betapt/vk/, and load in a class loader of their own that can't see the game's
 * classes at all. The two sides only pass plain Java values (arrays, numbers, strings, maps).
 */
public final class VkBridge {
    private VkBridge() {}

    private static final String[] FILES = {"betapt-vk", "lwjgl", "lwjgl-natives-windows", "lwjgl-vulkan", "lwjgl-opengl", "lwjgl-opengl-natives-windows"};
    private static final int GRID_X = 256, GRID_Y = 128, GRID_Z = 256;
    private static URLClassLoader loader;

    /** Unpacks the Vulkan side once and opens its class loader. */
    private static synchronized ClassLoader loader() throws Exception {
        if (loader != null) return loader;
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
        loader = new URLClassLoader(urls, ClassLoader.getPlatformClassLoader());
        return loader;
    }

    /**
     * LWJGL 2's natives folder (org.lwjgl.librarypath) also holds a 32-bit "lwjgl.dll" that LWJGL 3
     * would try to load; hide that setting while LWJGL 3 loads its native code, so it unpacks its own.
     */
    private interface Call<T> { T run() throws Exception; }
    private static <T> T withLwjgl3(Call<T> c) throws Exception {
        String lwjgl2Path = System.getProperty("org.lwjgl.librarypath");
        System.clearProperty("org.lwjgl.librarypath");
        try {
            return c.run();
        } finally {
            if (lwjgl2Path != null) System.setProperty("org.lwjgl.librarypath", lwjgl2Path);
        }
    }

    /** The blocks around the camera as the Vulkan side wants them; also returns the grid's corner. */
    private static Map<String, Object> blocks(Minecraft mc, Camera cam, int[] originOut) {
        int ox = (int) Math.floor(cam.x) - GRID_X / 2, oz = (int) Math.floor(cam.z) - GRID_Z / 2;
        byte[] ids = new byte[GRID_X * GRID_Y * GRID_Z];
        for (int y = 0; y < GRID_Y; y++)
            for (int z = 0; z < GRID_Z; z++)
                for (int x = 0; x < GRID_X; x++)
                    ids[x + GRID_X * (z + GRID_Z * y)] = (byte) mc.world.getBlockId(ox + x, y, oz + z);
        boolean[] solid = new boolean[256];
        for (int id = 1; id < 256; id++) {
            Block b = Block.BLOCKS[id];
            solid[id] = b != null && b.isFullCube() && b.material != Material.WATER && b.material != Material.LAVA;
        }
        Map<String, Object> in = new HashMap<>();
        in.put("ids", ids); in.put("sx", GRID_X); in.put("sy", GRID_Y); in.put("sz", GRID_Z);
        in.put("solid", solid); in.put("colors", BlockPalette.RGB.clone());
        originOut[0] = ox; originOut[1] = oz;
        return in;
    }

    private static float[] camera(Camera cam, int ox, int oz, float tanHalfFov, float[] sunDir, float maxDist) {
        return new float[]{(float) (cam.x - ox), (float) cam.y, (float) (cam.z - oz), cam.fx, cam.fy, cam.fz, cam.rx, cam.ry, cam.rz,
                cam.ux, cam.uy, cam.uz, tanHalfFov, sunDir[0], sunDir[1], sunDir[2], maxDist};
    }

    // ------------------------------------------------------------------ M8b probe

    /** Traces the blocks around the camera with Vulkan ray queries; returns the probe's results (see VkProbe.run). */
    public static Map<String, Object> probe(Minecraft mc, Camera cam, float tanHalfFov, float[] sunDir, float maxDist,
                                            int width, int height, int frames, Path png) {
        Map<String, Object> result;
        try {
            int[] o = new int[2];
            Map<String, Object> in = blocks(mc, cam, o);
            in.put("cam", camera(cam, o[0], o[1], tanHalfFov, sunDir, maxDist));
            in.put("width", width); in.put("height", height); in.put("frames", frames);
            in.put("png", png == null ? null : png.toString());
            ClassLoader cl = loader();
            result = withLwjgl3(() -> {
                Method run = cl.loadClass("com.alexmcclellan.betapt.vk.VkProbe").getMethod("run", Map.class);
                @SuppressWarnings("unchecked")
                Map<String, Object> r = (Map<String, Object>) run.invoke(null, in);
                return r;
            });
        } catch (Throwable t) {
            result = new HashMap<>();
            result.put("error", t.toString());
        }
        if (result.containsKey("error")) BetaPT.LOGGER.error("Vulkan probe: {}\n{}", result.get("error"), result.getOrDefault("stack", ""));
        else BetaPT.LOGGER.info("Vulkan probe: {}", result);
        return result;
    }

    // ------------------------------------------------------------------ M8c live tracer

    private static Object live;
    private static Method mTrace, mSetWorld, mGlTexture, mClose, mInfo;
    private static int liveW, liveH, originX, originZ;
    private static boolean hasWorld, liveFailed;
    /** Why the live tracer stopped (shown on F3), or null. */
    public static String liveError;
    /** GPU time of the last Vulkan trace, ms. */
    public static double liveGpuMs;
    /** Device names and scene size, for F3 and the test report. */
    public static String liveInfo = "";

    /**
     * Draws one frame with the hardware tracer into a texture OpenGL can show. Returns that
     * texture, or 0 if the live tracer can't run (the reason is in liveError).
     */
    public static int liveFrame(Minecraft mc, Camera cam, float tanHalfFov, float[] sunDir, float maxDist, int w, int h, int frame) {
        if (liveFailed) return 0;
        try {
            return withLwjgl3(() -> {
                if (live == null || w != liveW || h != liveH) {
                    closeLive();
                    Class<?> c = loader().loadClass("com.alexmcclellan.betapt.vk.VkLive");
                    Map<String, Object> in = new HashMap<>();
                    in.put("width", w); in.put("height", h);
                    live = c.getMethod("open", Map.class).invoke(null, in);
                    mTrace = c.getMethod("trace", float[].class, int.class, int.class);
                    mSetWorld = c.getMethod("setWorld", Map.class);
                    mGlTexture = c.getMethod("glTexture");
                    mClose = c.getMethod("close");
                    mInfo = c.getMethod("info");
                    liveW = w; liveH = h;
                    hasWorld = false;
                }
                double dx = cam.x - (originX + GRID_X / 2.0), dz = cam.z - (originZ + GRID_Z / 2.0);
                if (!hasWorld || dx * dx + dz * dz > 48 * 48) { // moved far from the middle of the traced area: rebuild it there
                    int[] o = new int[2];
                    Map<String, Object> in = blocks(mc, cam, o);
                    originX = o[0]; originZ = o[1];
                    Object stats = mSetWorld.invoke(live, in);
                    hasWorld = true;
                    liveInfo = mInfo.invoke(live) + " " + stats;
                    BetaPT.LOGGER.info("Vulkan live tracer: {}", liveInfo);
                }
                liveGpuMs = (Double) mTrace.invoke(live, camera(cam, originX, originZ, tanHalfFov, sunDir, maxDist), 1, frame);
                return (Integer) mGlTexture.invoke(live);
            });
        } catch (Throwable t) {
            Throwable cause = t instanceof java.lang.reflect.InvocationTargetException && t.getCause() != null ? t.getCause() : t;
            liveError = cause.toString();
            liveFailed = true;
            BetaPT.LOGGER.error("Vulkan live tracer stopped", cause);
            try { closeLive(); } catch (Throwable ignored) {}
            return 0;
        }
    }

    private static void closeLive() throws Exception {
        if (live != null) mClose.invoke(live);
        live = null;
        hasWorld = false;
    }
}
