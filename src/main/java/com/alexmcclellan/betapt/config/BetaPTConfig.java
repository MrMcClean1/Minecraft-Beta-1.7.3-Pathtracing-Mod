package com.alexmcclellan.betapt.config;

import com.alexmcclellan.betapt.BetaPT;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * Settings read from .minecraft/config/betapt.properties at startup.
 * Missing file or keys fall back to the defaults below.
 */
public final class BetaPTConfig {
    public static boolean startEnabled = true;
    public static boolean borderless = false; // fullscreen windowed on the primary monitor

    // Automated test run: load a fixed world, look a fixed way, measure, screenshot, quit.
    public static boolean autotest = false;
    public static String autotestWorld = "PTTest";
    public static long autotestSeed = 1234567890L;
    public static Integer autotestX, autotestZ; // null = use the world spawn
    public static float autotestYaw = Float.NaN; // NaN = "auto": pick the most open view from spawn
    public static float autotestPitch = 8f;
    public static double autotestWarmupSeconds = 3;
    public static double autotestSampleSeconds = 5;
    public static boolean autotestQuit = true;
    /** host:port of a b1.7.3 server the autotest joins at the end to check multiplayer; empty = skip. */
    public static String autotestServer = "";
    /** Skip the singleplayer stages and only run the multiplayer check (for testing a server). */
    public static boolean autotestMpOnly = false;
    /** The modpack test (test/ModTest): every modded block, item, light and dimension. */
    public static boolean modtest = false, modtestQuit = false, modtestQuick = false;
    /** modtest.only: run just some parts of the modpack test, e.g. "dims" or "gallery,lights" (empty = everything) */
    public static String modtestOnly = "";
    /** modtest.server: host:port of a modpack server to run the multiplayer test on instead (you need to be an op there) */
    public static String modtestServer = "";
    /** false: the multiplayer check runs with Beta's renderer (slow test machines). */
    public static boolean autotestMpTracer = true;
    public static boolean autotestFullscreen = false; // switch to fullscreen (native monitor resolution) for the test

    private BetaPTConfig() {}

    public static Path gameDir() {
        return FabricLoader.getInstance().getGameDir();
    }

    public static void load() {
        Path file = gameDir().resolve("config").resolve("betapt.properties");
        if (!Files.exists(file)) return;
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(file)) {
            p.load(r);
        } catch (IOException e) {
            BetaPT.LOGGER.error("Could not read {}", file, e);
            return;
        }
        startEnabled = bool(p, "enabled", startEnabled);
        borderless = bool(p, "borderless", borderless);
        autotest = bool(p, "autotest", autotest);
        autotestWorld = p.getProperty("autotest.world", autotestWorld);
        // Optional fixed test spot (block x/z). Beta picks a random spawn point even for the same
        // seed, so pinning the spot keeps the test scene identical across fresh copies of the world.
        String ax = p.getProperty("autotest.x"), az = p.getProperty("autotest.z");
        autotestX = ax == null || ax.isBlank() ? null : Integer.valueOf(ax.trim());
        autotestZ = az == null || az.isBlank() ? null : Integer.valueOf(az.trim());
        autotestSeed = Long.parseLong(p.getProperty("autotest.seed", Long.toString(autotestSeed)).trim());
        String yaw = p.getProperty("autotest.yaw", "auto").trim();
        autotestYaw = yaw.equalsIgnoreCase("auto") ? Float.NaN : Float.parseFloat(yaw);
        autotestPitch = Float.parseFloat(p.getProperty("autotest.pitch", Float.toString(autotestPitch)).trim());
        autotestWarmupSeconds = Double.parseDouble(p.getProperty("autotest.warmupSeconds", Double.toString(autotestWarmupSeconds)).trim());
        autotestSampleSeconds = Double.parseDouble(p.getProperty("autotest.sampleSeconds", Double.toString(autotestSampleSeconds)).trim());
        autotestQuit = bool(p, "autotest.quit", autotestQuit);
        autotestServer = p.getProperty("autotest.server", autotestServer).trim();
        autotestMpOnly = bool(p, "autotest.mpOnly", autotestMpOnly);
        modtest = bool(p, "modtest", modtest);
        modtestQuit = bool(p, "modtest.quit", modtestQuit);
        modtestQuick = bool(p, "modtest.quick", modtestQuick);
        modtestOnly = p.getProperty("modtest.only", modtestOnly).trim().toLowerCase(java.util.Locale.ROOT);
        modtestServer = p.getProperty("modtest.server", modtestServer).trim();
        autotestMpTracer = bool(p, "autotest.mpTracer", autotestMpTracer);
        autotestFullscreen = bool(p, "autotest.fullscreen", autotestFullscreen);
        BetaPT.LOGGER.info("Loaded {} (autotest={})", file, autotest);
    }

    private static boolean bool(Properties p, String key, boolean def) {
        return Boolean.parseBoolean(p.getProperty(key, Boolean.toString(def)).trim());
    }
}
