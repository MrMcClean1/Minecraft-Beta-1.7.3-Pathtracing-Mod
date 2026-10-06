package com.alexmcclellan.betapt.test;

import com.alexmcclellan.betapt.BetaPT;
import com.alexmcclellan.betapt.config.BetaPTConfig;
import com.alexmcclellan.betapt.gl.GlProbe;
import com.alexmcclellan.betapt.render.PathTracer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.SingleplayerInteractionManager;
import net.minecraft.client.gui.screen.TitleScreen;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Arrays;

/**
 * Hands-free test run, so a build can be checked without anyone at the keyboard.
 *
 * Enabled by autotest=true in betapt.properties. It opens (or creates) a fixed-seed
 * world, points the camera a fixed way, lets things settle, measures frame times with
 * the path tracer on, saves a screenshot, does the same with vanilla rendering for
 * comparison, writes a report to .minecraft/betapt/, and quits.
 */
public final class AutoTest {
    private enum Stage { WAIT_TITLE, LOADING, WARMUP, SAMPLE_PT, PROBE_PT, VK_PROBE, VK_LIVE, VK_BOUNCE2, RAW_PT, MARKER_PLACED, MARKER_RESTORED, PAN_PT, SWEEP_PT, LOOK_PT, SWITCH_VANILLA, SAMPLE_VANILLA, SWEEP_VANILLA, GALLERY_VANILLA, GALLERY_PT, FLASH_PT, FLASH_VK, PBR_VK, LAVA_NIGHT_VK, HAND_TRACED_VK, DN_SETTLE, DN_AFTER, DN_SETTLED, FALLBACK_GL, FLASH_VANILLA, MENU, MP_JOIN, MP_SETTLE, MP_LEAVE, DONE }

    // Times of day photographed in both renderers: Beta time 6000 is noon, 12000 sunset, 18000 midnight.
    private static final long[] SWEEP_TIMES = {6000, 12000, 12800, 18000, 23300};
    private static final String[] SWEEP_NAMES = {"noon", "sunset", "dusk", "midnight", "sunrise"};
    private static int sweepIndex;
    private static long originalTime;
    private static long worldTimeAtStart = -1;
    private static final java.util.EnumSet<Stage> NOON_STAGES = java.util.EnumSet.of(Stage.WARMUP, Stage.SAMPLE_PT, Stage.PROBE_PT,
            Stage.VK_PROBE, Stage.VK_LIVE, Stage.VK_BOUNCE2, Stage.RAW_PT, Stage.MARKER_PLACED, Stage.MARKER_RESTORED, Stage.PAN_PT,
            Stage.SWITCH_VANILLA, Stage.SAMPLE_VANILLA);

    private static Stage stage = Stage.WAIT_TITLE;
    private static long stageEndNanos;
    private static final java.util.ArrayList<Double> samples = new java.util.ArrayList<>();
    private static boolean captureHudNext;
    private static final java.util.ArrayList<int[]> markerUndo = new java.util.ArrayList<>(); // x, y, z, id, meta
    private static int frameCountdown;
    private static long lastNanos;
    private static final StringBuilder report = new StringBuilder();

    private static double lockX, lockY, lockZ;
    private static long testStartNanos;

    private AutoTest() {}

    /** True while the test is driving the game. F7/F8 are ignored and the player is held still. */
    public static boolean running() {
        return BetaPTConfig.autotest && stage != Stage.WAIT_TITLE && stage != Stage.DONE;
    }

    /**
     * End of every game tick: put the player back on the locked spot. Physics (gravity,
     * pushing out of blocks) runs during the tick and, after a slow frame such as saving a
     * screenshot, several ticks run at once and could nudge the view. Resetting here means
     * every frame, path traced or vanilla, is drawn from exactly the same place.
     */
    public static void afterTick(Minecraft mc) {
        if (!running() || stage.ordinal() <= Stage.LOADING.ordinal() || mc.player == null) return;
        if (stage.ordinal() >= Stage.MP_JOIN.ordinal()) return; // on the server: hands off the player
        keepLooking(mc);
        // Timings and comparison shots always at noon: a run at dusk skips the sun rays entirely and looks
        // much faster than one at noon or night. (Sweeps, the look shots and the gallery set their own times.)
        if (NOON_STAGES.contains(stage) && worldTimeAtStart >= 0)
            mc.world.setTime(worldTimeAtStart - worldTimeAtStart % 24000 + 6000);
        for (int i = 0; i < galleryMobEntities.size(); i++) { // gallery animals: stay put, face the camera
            net.minecraft.entity.Entity e = galleryMobEntities.get(i);
            double[] p = galleryMobs.get(i);
            e.setPositionAndAngles(p[0], p[1], p[2], (float) p[3], 0f);
            e.prevX = e.lastTickX = p[0]; e.prevY = e.lastTickY = p[1]; e.prevZ = e.lastTickZ = p[2];
            e.prevYaw = e.yaw;
            e.velocityX = e.velocityY = e.velocityZ = 0;
            if (e instanceof net.minecraft.entity.LivingEntity le) { le.bodyYaw = le.lastBodyYaw = e.yaw; }
            e.fireTicks = 0; // undead catch fire in daylight; keep the shots comparable
            if (flashMobs) {
                if (e instanceof net.minecraft.entity.mob.CreeperEntity c) {
                    // fuse 20 of 30: an odd tenth of the swell, so it's in a white-flash phase
                    ((com.alexmcclellan.betapt.mixin.CreeperAccessor) c).betapt$setFuseTime(20);
                    ((com.alexmcclellan.betapt.mixin.CreeperAccessor) c).betapt$setLastFuseTime(20);
                } else if (e instanceof net.minecraft.entity.passive.SheepEntity sh) {
                    sh.setColor(11); // blue wool
                } else if (e instanceof net.minecraft.entity.passive.PigEntity || e instanceof net.minecraft.entity.mob.ZombieEntity
                        || e instanceof net.minecraft.entity.mob.SpiderEntity) {
                    ((net.minecraft.entity.LivingEntity) e).hurtTime = 5; // red hurt flash, held on
                }
            }
        }
        if (galleryView) {
            mc.player.health = 20; // in case a mob gets a hit in
            for (Object o : new java.util.ArrayList<>(mc.world.entities))
                if (o instanceof net.minecraft.entity.projectile.ArrowEntity arrow) arrow.markDead();
        }
    }

    private static long spotWaitStart;

    /**
     * Cost probe: the same view, measured with parts of the work switched off one at a time,
     * GPU time averaged over one second each. The difference from "everything" is what that
     * part costs. "Old frame order" draws the path tracer the pre-M6 way (Beta's own drawing
     * cancelled), to see whether sharing the frame with Beta slows the tracer down.
     */
    private record Probe(String name, int mask, boolean legacy, float scale, String shot, int viewDistance) {
        Probe(String name, int mask, boolean legacy) { this(name, mask, legacy, 1f, null, -1); }
        Probe(String name, int mask, boolean legacy, float scale, String shot) { this(name, mask, legacy, scale, shot, -1); }
    }
    private static final Probe[] PROBES = {
            new Probe("everything", 0, false, 1f, "scale-100"),
            new Probe("no sun shadow ray", 1, false),
            new Probe("no torch/lava light ray", 2, false),
            new Probe("no bounce (and its sun ray)", 4 | 8, false),
            new Probe("no sun ray from the bounce", 8, false),
            new Probe("camera rays only", 15, false),
            new Probe("camera + sun shadow rays", 2 | 4 | 8, false), // M8b: compare with the Vulkan probe
            new Probe("no cloud shadows", 128, false, 1f, "clouds-off"), // M8: compare with scale-100
            new Probe("mobs drawn by Beta (not traced)", 32, false, 1f, "mobs-beta"),
            // M7 render scale: same view traced at fewer pixels and upscaled (screenshots for the quality check)
            new Probe("render scale 85%", 0, false, 0.85f, "scale-85"),
            new Probe("render scale 75%", 0, false, 0.75f, "scale-75"),
            new Probe("render scale 67%", 0, false, 0.67f, "scale-67"),
            new Probe("render scale 50%", 0, false, 0.5f, "scale-50"),
            // M8: the same with the M7 basic upscaler (Catmull-Rom + RCAS) instead of FSR 3.1, for comparison
            new Probe("basic upscaler, 100%", 64, false, 1f, "basic-100"),
            new Probe("basic upscaler, 67%", 64, false, 0.67f, "basic-67"),
            // Far render distance (Beta's option 0: 256 blocks, vs Normal's 128): rays travel twice as far
            new Probe("Far distance, 100%", 0, false, 1f, "far-100", 0),
            new Probe("Far distance, 75%", 0, false, 0.75f, null, 0),
            new Probe("Far distance, 67%", 0, false, 0.67f, null, 0),
    };
    private static int probeSavedViewDistance = -1;
    private static int probeIndex;
    private static final java.util.ArrayList<double[]> vkLiveSamples = new java.util.ArrayList<>();
    private static long probeMeasureNanos;
    private static boolean probeMeasuring;

    private static void startProbe(Minecraft mc) {
        if (probeIndex == 0) {
            report.append("Cost probe (GPU ms per frame, averaged over 1 s each; Normal render distance unless noted):\n");
            probeSavedViewDistance = mc.options.viewDistance;
        }
        int vd = PROBES[probeIndex].viewDistance;
        mc.options.viewDistance = vd >= 0 ? vd : probeSavedViewDistance;
        PathTracer.INSTANCE.debugMask = PROBES[probeIndex].mask & ~(32 | 64 | 128);
        PathTracer.INSTANCE.cloudShadows = (PROBES[probeIndex].mask & 128) == 0 ? PathTracer.DEFAULT_CLOUD_SHADOWS : 0f;
        PathTracer.INSTANCE.upscaler = (PROBES[probeIndex].mask & 64) != 0 ? PathTracer.UPSCALER_BASIC : PathTracer.UPSCALER_FSR;
        PathTracer.INSTANCE.entityShadows = (PROBES[probeIndex].mask & 32) == 0;
        PathTracer.INSTANCE.legacyFrame = PROBES[probeIndex].legacy;
        PathTracer.INSTANCE.renderScale = PROBES[probeIndex].scale;
        next(Stage.PROBE_PT, 1.5);
        probeMeasureNanos = System.nanoTime() + 500_000_000L; // half a second to settle, then one second measured
        probeMeasuring = false;
    }

    /**
     * Beta only keeps the chunks around the player in memory. Asked about anywhere else, it
     * answers with an empty chunk: height 0, so the player got put at y=1.6, inside the ground.
     * So first move the player high above the test spot (held there, no falling), wait until
     * its terrain has loaded and settled, and only then measure the ground height.
     */
    private static boolean testSpotReady(Minecraft mc, long now) {
        int sx = BetaPTConfig.autotestX != null ? BetaPTConfig.autotestX : mc.world.getProperties().getSpawnX();
        int sz = BetaPTConfig.autotestZ != null ? BetaPTConfig.autotestZ : mc.world.getProperties().getSpawnZ();
        if (spotWaitStart == 0) spotWaitStart = now;
        boolean loaded = mc.world.getTopY(sx, sz) > 1;
        boolean settled = now - spotWaitStart > 2_000_000_000L; // nearby chunks keep generating for a moment
        if ((loaded && settled) || now - spotWaitStart > 20_000_000_000L) {
            spotWaitStart = 0;
            return true;
        }
        mc.player.setPositionAndAngles(sx + 0.5, 120, sz + 0.5, mc.player.yaw, mc.player.pitch);
        mc.player.velocityX = mc.player.velocityY = mc.player.velocityZ = 0;
        ((com.alexmcclellan.betapt.mixin.EntityAccessor) mc.player).betapt$setFallDistance(0f);
        return false;
    }

    /** Short status for the on-screen banner. */
    public static String status() {
        return "Automatic test running (" + stage.name().toLowerCase().replace('_', ' ') + "), hands off for a few seconds";
    }

    /** Called at the start of every game tick. */
    public static void onTick(Minecraft mc) {
        if (!BetaPTConfig.autotest) return;
        long now = System.nanoTime();
        if (stage == Stage.MP_JOIN) {
            if (mc.world != null && mc.world.isRemote && mc.player != null) {
                PathTracer.INSTANCE.enabled = BetaPTConfig.autotestMpTracer;
                PathTracer.INSTANCE.view = PathTracer.View.VULKAN;
                mc.player.pitch = 12f; // look a little down at the ground, not wherever the player last faced
                mpSamples.clear();
                BetaPT.LOGGER.info("Autotest MP: joined at {} {} {}", mc.player.x, mc.player.y, mc.player.z);
                stage = Stage.MP_SETTLE;
                stageEndNanos = now + 10_000_000_000L; // chunks arrive, Vulkan gets them, the denoiser settles
            } else if (now >= stageEndNanos) {
                report.append("  failed: couldn't join within 25 s (screen: ")
                        .append(mc.currentScreen == null ? "none" : mc.currentScreen.getClass().getSimpleName()).append(")\n");
                if (mc.world == null) mc.setScreen(new TitleScreen());
                finish(mc);
            }
        } else if (stage == Stage.MP_LEAVE && now >= stageEndNanos) {
            if (mc.world != null && mc.world.isRemote) mc.world.disconnect();
            mc.setWorld(null);
            mc.setScreen(new TitleScreen());
            finish(mc);
        }
        if (stage == Stage.WAIT_TITLE && mc.world == null && mc.currentScreen instanceof TitleScreen
                && BetaPTConfig.autotestMpOnly && !BetaPTConfig.autotestServer.isEmpty()) {
            BetaPT.LOGGER.info("Autotest: multiplayer only, joining {}", BetaPTConfig.autotestServer);
            startMultiplayer(mc);
            return;
        }
        if (stage == Stage.WAIT_TITLE && mc.world == null && mc.currentScreen instanceof TitleScreen) {
            BetaPT.LOGGER.info("Autotest: opening world {} (seed {})", BetaPTConfig.autotestWorld, BetaPTConfig.autotestSeed);
            stage = Stage.LOADING;
            // Same steps as Beta's own Create World button: close the menu, set up a
            // singleplayer session, load or generate the world, then close the menu again.
            mc.setScreen(null);
            mc.interactionManager = new SingleplayerInteractionManager(mc);
            mc.startGame(BetaPTConfig.autotestWorld, BetaPTConfig.autotestWorld, BetaPTConfig.autotestSeed);
            mc.setScreen(null);
        }
    }

    /** Called after the world has been drawn each frame (by either renderer), before the HUD. */
    public static void afterWorld(Minecraft mc) {
        if (!BetaPTConfig.autotest || stage == Stage.DONE) return;
        PathTracer.INSTANCE.snapExposure = stage == Stage.SWEEP_PT || stage == Stage.LOOK_PT || stage == Stage.GALLERY_PT || stage == Stage.FLASH_PT || stage == Stage.FLASH_VK || stage == Stage.PBR_VK || stage == Stage.LAVA_NIGHT_VK || stage == Stage.HAND_TRACED_VK
                || stage == Stage.DN_SETTLE || stage == Stage.DN_AFTER || stage == Stage.DN_SETTLED;
        if (stage == Stage.MP_SETTLE) { multiplayerFrame(mc); return; }
        if (stage == Stage.MP_JOIN || stage == Stage.MP_LEAVE) return;
        if (mc.world != null && mc.world.isRemote && stage != Stage.WAIT_TITLE) {
            // Joined a server mid-test: the test only makes sense in its own singleplayer world.
            BetaPT.LOGGER.warn("Autotest stopped: switched to multiplayer");
            report.append("Stopped: switched to multiplayer before the test finished\n");
            finish(mc);
            return;
        }
        long now = System.nanoTime();
        double ms = lastNanos == 0 ? 0 : (now - lastNanos) / 1.0e6;
        lastNanos = now;

        switch (stage) {
            case LOADING -> {
                if (mc.world != null && mc.player != null && mc.currentScreen == null && !testSpotReady(mc, now)) {
                    // still waiting for the terrain at the test spot to load (see testSpotReady)
                } else if (mc.world != null && mc.player != null && mc.currentScreen == null) {
                    applyLeftoverUndo(mc);
                    // Peaceful while testing: mobs would wander into the vanilla shots (the path
                    // tracer can't draw them until M6) and could attack the locked-in-place player.
                    // The test always runs with the default look, so runs stay comparable; your menu settings come back after.
                    savedLook = new float[]{PathTracer.INSTANCE.realism, PathTracer.INSTANCE.brightness, PathTracer.INSTANCE.denoise ? 1 : 0,
                            PathTracer.INSTANCE.renderScale, PathTracer.INSTANCE.sharpen, PathTracer.INSTANCE.upscaler,
                            PathTracer.INSTANCE.cloudShadows, PathTracer.INSTANCE.traceDistance};
                    PathTracer.INSTANCE.traceDistance = 0; // Auto: follows the render distance the probes set
                    PathTracer.INSTANCE.cloudShadows = PathTracer.DEFAULT_CLOUD_SHADOWS;
                    PathTracer.INSTANCE.renderScale = 1f;
                    PathTracer.INSTANCE.upscaler = PathTracer.UPSCALER_FSR;
                    worldTimeAtStart = mc.world.getTime();
                    report.append("Timings and main shots at noon (world time held there; put back at the end)\n");
                    PathTracer.INSTANCE.sharpen = 0.5f;
                    savedMobShadows = PathTracer.INSTANCE.entityShadows;
                    savedHardwareRt = PathTracer.INSTANCE.hardwareRt;
                    PathTracer.INSTANCE.hardwareRt = false; // the timings and shots below are the OpenGL tracer's; Vulkan has its own stages
                    PathTracer.INSTANCE.entityShadows = true;
                    PathTracer.INSTANCE.realism = PathTracer.DEFAULT_REALISM;
                    PathTracer.INSTANCE.brightness = 1f;
                    PathTracer.INSTANCE.denoise = true;
                    savedDifficulty = mc.options.difficulty;
                    mc.options.difficulty = 0;
                    mc.world.difficulty = 0;
                    // Always test from the same spot: standing on the ground at the world spawn,
                    // wherever the player was left last time.
                    int sx = BetaPTConfig.autotestX != null ? BetaPTConfig.autotestX : mc.world.getProperties().getSpawnX();
                    int sz = BetaPTConfig.autotestZ != null ? BetaPTConfig.autotestZ : mc.world.getProperties().getSpawnZ();
                    int top = mc.world.getTopY(sx, sz);
                    chooseView(mc, sx + 0.5, top + 1.62, sz + 0.5);
                    mc.player.setPositionAndAngles(sx + 0.5, top + 1.62 + camLift, sz + 0.5, camYaw, camPitch);
                    lockX = mc.player.x; lockY = mc.player.y; lockZ = mc.player.z;
                    clearStrayItems(mc);
                    spawnHerd(mc);
                    if (BetaPTConfig.autotestFullscreen && !org.lwjgl.opengl.Display.isFullscreen()) mc.toggleFullscreen();
                    testStartNanos = now;
                    PathTracer.INSTANCE.enabled = true;
                    // F3 off for the world shots: with it on, Beta labels every mob with its
                    // entity ID. It's switched on only for the frame of each HUD screenshot.
                    savedDebugHud = mc.options.debugHud;
                    mc.options.debugHud = false;
                    report.append("Beta Path Tracer ").append(BetaPT.version).append(" autotest, ").append(LocalDateTime.now()).append('\n')
                            .append("GPU: ").append(GlProbe.renderer).append(" | GL ").append(GlProbe.glVersion).append('\n')
                            .append("Window: ").append(mc.displayWidth).append('x').append(mc.displayHeight).append('\n')
                            .append(String.format("Player: x=%.2f y=%.2f z=%.2f yaw=%.1f pitch=%.1f%n",
                                    mc.player.x, mc.player.y, mc.player.z, camYaw, camPitch))
                            .append(viewNote).append('\n');
                    next(Stage.WARMUP, BetaPTConfig.autotestWarmupSeconds);
                }
            }
            case WARMUP -> {
                keepLooking(mc);
                if (now >= stageEndNanos) next(Stage.SAMPLE_PT, BetaPTConfig.autotestSampleSeconds);
            }
            case SAMPLE_PT, SAMPLE_VANILLA -> {
                keepLooking(mc);
                samples.add(ms);
                if (now >= stageEndNanos && !captureHudNext) {
                    boolean pt = stage == Stage.SAMPLE_PT;
                    MC_W = mc.displayWidth;
                    MC_H = mc.displayHeight;
                    summarize(pt ? "Path tracer" : "Vanilla", pt);
                    if (pt) report.append("Upscaler: ").append(PathTracer.INSTANCE.fsrActive ? "AMD FSR 3.1 (OpenGL port)" : "basic (FSR 3.1 did not run, see latest.log)").append('\n');
                    screenshot(mc, pt ? "pathtracer" : "vanilla");
                    captureHudNext = true; // afterHud() grabs the same frame with the HUD drawn, then moves on
                    mc.options.debugHud = true; // the HUD (drawn after this) shows our F3 lines; the world was drawn without ID labels
                }
            }
            case VK_PROBE -> {
                keepLooking(mc);
                if (now >= stageEndNanos) {
                    // M8b: the same view traced by the GPU's ray-tracing hardware through Vulkan (see VkBridge)
                    PathTracer pt = PathTracer.INSTANCE;
                    Path png = null;
                    try { png = outDir().resolve("vk-probe.png"); } catch (IOException ignored) {}
                    if (pt.lastCam != null) {
                        java.util.Map<String, Object> r = com.alexmcclellan.betapt.render.VkBridge.probe(mc, pt.lastCam, pt.tanHalfFov(),
                                pt.sunDir, pt.maxDist, pt.outWidth(), pt.outHeight(), 60, png);
                        report.append("Vulkan ray-tracing probe (hardware RT, flat colours, ").append(pt.outWidth()).append('x').append(pt.outHeight()).append("):\n");
                        if (r.containsKey("error")) report.append("  failed: ").append(r.get("error")).append('\n');
                        else {
                            report.append("  device: ").append(r.get("device")).append('\n');
                            report.append(String.format("  %s triangles, mesh %.0f ms, BVH build %.0f ms, BVH %.1f MB%n",
                                    r.get("triangles"), (Double) r.get("meshMs"), (Double) r.get("buildMs"), (Double) r.get("bvhMB")));
                            report.append(String.format("  camera rays only:         %.2f ms (compare GL 'camera rays only' trace)%n", (Double) r.get("ms.camera")));
                            report.append(String.format("  camera + sun shadow rays: %.2f ms (compare GL 'camera + sun shadow rays' trace)%n", (Double) r.get("ms.cameraSun")));
                            report.append(String.format("  + bounce + its sun ray:   %.2f ms (compare GL 'no torch/lava light ray' trace)%n", (Double) r.get("ms.full")));
                            report.append("Screenshot: vk-probe.png\n");
                        }
                    }
                    // M8c: the same view drawn live by the hardware tracer through Vulkan, shown by OpenGL
                    PathTracer.INSTANCE.view = PathTracer.View.VULKAN;
                    vkLiveSamples.clear();
                    next(Stage.VK_LIVE, 4.0); // the first ~32 frames hand Vulkan the chunks; then let the denoiser settle
                }
            }
            case VK_LIVE -> {
                keepLooking(mc);
                PathTracer pt = PathTracer.INSTANCE;
                if (now >= stageEndNanos - 1_500_000_000L && now < stageEndNanos - 1_400_000_000L) pt.resetStageWindow();
                if (pt.view == PathTracer.View.VULKAN && stageEndNanos - now < 1_400_000_000L)
                    vkLiveSamples.add(new double[]{System.nanoTime(), com.alexmcclellan.betapt.render.VkBridge.liveGpuMs, com.alexmcclellan.betapt.render.VkBridge.liveCpuMs, com.alexmcclellan.betapt.render.VkBridge.liveSendMs,
                            com.alexmcclellan.betapt.render.VkBridge.chunksSent, com.alexmcclellan.betapt.render.VkBridge.chunksMeshed});
                if (now >= stageEndNanos) {
                    report.append("Vulkan path tracer (RT hardware, mobs included; same denoiser, FSR and screen as the normal tracer):\n");
                    if (pt.view != PathTracer.View.VULKAN) {
                        report.append("  failed: ").append(com.alexmcclellan.betapt.render.VkBridge.liveError).append('\n');
                    } else {
                        double g = 0, cpu = 0, send = 0, sent = 0, meshed = 0, worst = 0;
                        for (int i = 0; i < vkLiveSamples.size(); i++) {
                            double[] v = vkLiveSamples.get(i);
                            g += v[1]; cpu += v[2]; send += v[3]; sent += v[4]; meshed += v[5];
                            if (i > 0) worst = Math.max(worst, (v[0] - vkLiveSamples.get(i - 1)[0]) / 1e6);
                        }
                        int n = Math.max(1, vkLiveSamples.size());
                        // true average: time between the first and last sampled frame / frames in between
                        double frame = n > 1 ? (vkLiveSamples.get(n - 1)[0] - vkLiveSamples.get(0)[0]) / 1e6 / (n - 1) : 0;
                        report.append("  ").append(com.alexmcclellan.betapt.render.VkBridge.liveInfo).append('\n');
                        report.append(String.format("  frame %.2f ms average, %.1f ms slowest (whole game frame), Vulkan %.2f ms GPU (top tree + trace), over %d frames%n",
                                frame, worst, g / n, vkLiveSamples.size()));
                        report.append(String.format("  main thread in Vulkan code %.2f ms per frame (handing over chunks/mobs %.2f ms); chunks %.1f sent, %.1f built per frame%n",
                                cpu / n, send / n, sent / n, meshed / n));
                        report.append("  OpenGL stages: ").append(pt.stageWindowSummary()).append(" (trace = handing over to Vulkan and back)\n");
                        screenshot(mc, "vk-live");
                        // second-bounce test: the same view with 2 bounces
                        pt.bounces = 2;
                        vkLiveSamples.clear();
                        next(Stage.VK_BOUNCE2, 3.0);
                        return;
                    }
                }
            }
            case VK_BOUNCE2 -> {
                keepLooking(mc);
                PathTracer pt = PathTracer.INSTANCE;
                if (stageEndNanos - now < 1_400_000_000L)
                    vkLiveSamples.add(new double[]{System.nanoTime(), com.alexmcclellan.betapt.render.VkBridge.liveGpuMs});
                if (now >= stageEndNanos) {
                    double g = 0;
                    for (double[] v : vkLiveSamples) g += v[1];
                    int n = Math.max(1, vkLiveSamples.size());
                    double frame = n > 1 ? (vkLiveSamples.get(n - 1)[0] - vkLiveSamples.get(0)[0]) / 1e6 / (n - 1) : 0;
                    report.append(String.format("Second bounce (Vulkan, same view): frame %.2f ms average, Vulkan %.2f ms GPU%n", frame, g / n));
                    screenshot(mc, "vk-bounce2");
                    pt.bounces = 1;
                    {
                    }
                    pt.view = PathTracer.View.PATH;
                    // one frame with the denoiser off, to compare with the raw 1-sample image
                    pt.denoise = false;
                    next(Stage.RAW_PT, 0);
                    frameCountdown = 2;
                }
            }
            case PROBE_PT -> {
                keepLooking(mc);
                if (now >= probeMeasureNanos && !probeMeasuring) {   // settled: start averaging
                    PathTracer.INSTANCE.resetStageWindow();
                    probeMeasuring = true;
                }
                if (now >= stageEndNanos) {
                    report.append(String.format("  %-34s %s%n", PROBES[probeIndex].name + ":", PathTracer.INSTANCE.stageWindowSummary()));
                    if (PROBES[probeIndex].shot != null) screenshot(mc, PROBES[probeIndex].shot);
                    if (++probeIndex < PROBES.length) {
                        startProbe(mc);
                    } else {
                        PathTracer.INSTANCE.debugMask = 0;
                        PathTracer.INSTANCE.legacyFrame = false;
                        PathTracer.INSTANCE.renderScale = 1f;
                        PathTracer.INSTANCE.upscaler = PathTracer.UPSCALER_FSR;
                        PathTracer.INSTANCE.cloudShadows = PathTracer.DEFAULT_CLOUD_SHADOWS;
                        PathTracer.INSTANCE.entityShadows = true;
                        mc.options.viewDistance = probeSavedViewDistance;
                        next(Stage.VK_PROBE, 0.3);
                    }
                }
            }
            case RAW_PT -> {
                keepLooking(mc);
                if (--frameCountdown <= 0) {
                    screenshot(mc, "pathtracer-raw");
                    PathTracer.INSTANCE.denoise = true;
                    placeMarker(mc);
                    next(Stage.MARKER_PLACED, 1);
                    frameCountdown = 1; // the very next frame must already show it
                }
            }
            case PAN_PT -> {
                // Turn steadily, like a player looking around, to see how the denoiser copes with motion.
                panDegrees = PAN_SPEED * (now - panStartNanos) / 1e9f;
                keepLooking(mc);
                samples.add(ms);
                if (now >= stageEndNanos) {
                    summarize(String.format("Path tracer while turning %.0f deg/s", PAN_SPEED), true);
                    screenshot(mc, "pathtracer-turning");
                    panDegrees = 0;
                    startSweep(mc, Stage.SWEEP_PT);
                }
            }
            case MARKER_PLACED -> {
                keepLooking(mc);
                frameCountdown--;
                if (frameCountdown == 0) screenshot(mc, "map-marker"); // first frame after placing
                if (frameCountdown <= 0 && now >= stageEndNanos) { // then leave it up 3 s so a person can see it
                    restoreMarker(mc);
                    next(Stage.MARKER_RESTORED, 0);
                    frameCountdown = 1;
                }
            }
            case MARKER_RESTORED -> {
                keepLooking(mc);
                if (--frameCountdown <= 0) {
                    screenshot(mc, "map-restored");
                    originalTime = mc.world.getTime();
                    next(Stage.PAN_PT, 2.0);
                    panStartNanos = System.nanoTime();
                }
            }
            case SWEEP_PT, SWEEP_VANILLA -> {
                keepLooking(mc);
                mc.world.setTime(SWEEP_TIMES[sweepIndex]); // hold the time still while exposure settles
                if (now >= stageEndNanos) {
                    boolean pt = stage == Stage.SWEEP_PT;
                    screenshot(mc, (pt ? "pt-" : "vanilla-") + SWEEP_NAMES[sweepIndex]);
                    if (pt) {
                        float[] e = PathTracer.INSTANCE.exposureState();
                        report.append(String.format("  %s: exposure %.3f, average scene light %.4f%n", SWEEP_NAMES[sweepIndex], e[0], e[1]));
                    }
                    sweepIndex++;
                    if (sweepIndex < SWEEP_TIMES.length) {
                        stageEndNanos = now + shotNanos(stage);
                    } else {
                        mc.world.setTime(originalTime);
                        if (pt) {
                            // the look slider at both ends, noon and midnight
                            lookIndex = 0;
                            applyLook(mc);
                            next(Stage.LOOK_PT, 0.6);
                        } else {
                            // M6: build a small gallery of shaped blocks and photograph it in both renderers
                            buildGallery(mc);
                            mc.world.setTime(6000);
                            next(Stage.GALLERY_VANILLA, 1.5); // vanilla needs a moment to build the new blocks
                        }
                    }
                }
            }
            case GALLERY_VANILLA, GALLERY_PT -> {
                keepLooking(mc);
                mc.world.setTime(6000);
                if (now >= stageEndNanos) {
                    if (stage == Stage.GALLERY_VANILLA) {
                        screenshot(mc, "shapes-vanilla");
                        PathTracer.INSTANCE.enabled = true;
                        next(Stage.GALLERY_PT, 1.0); // let the denoiser settle
                    } else {
                        screenshot(mc, "shapes-pt");
                        // Same gallery with the mobs' colour effects on: red hurt flash (pig, zombie,
                        // spider), creeper part-way through its fuse (white flash), and a dyed sheep.
                        flashMobs = true;
                        next(Stage.FLASH_PT, 1.0);
                    }
                }
            }
            case FLASH_PT, FLASH_VK, PBR_VK, LAVA_NIGHT_VK, HAND_TRACED_VK, DN_SETTLE, DN_AFTER, DN_SETTLED, FALLBACK_GL, FLASH_VANILLA -> {
                keepLooking(mc);
                mc.world.setTime(stage == Stage.FLASH_PT || stage == Stage.FLASH_VK || stage == Stage.PBR_VK || stage == Stage.FLASH_VANILLA ? 6000 : 18000);
                if (now >= stageEndNanos) {
                    if (stage == Stage.FLASH_PT) {
                        screenshot(mc, "mobs-flash-pt");
                        // M8c: the same mobs from the Vulkan tracer; M9: with every reflection on (metal blocks at the back)
                        PathTracer.INSTANCE.view = PathTracer.View.VULKAN;
                        savedReflections = PathTracer.INSTANCE.reflections;
                        PathTracer.INSTANCE.reflections = PathTracer.REFLECT_ALL;
                        next(Stage.FLASH_VK, 2.0);
                    } else if (stage == Stage.FLASH_VK) {
                        if (PathTracer.INSTANCE.view == PathTracer.View.VULKAN) {
                            screenshot(mc, "mobs-flash-vk");
                            report.append(String.format("Vulkan mobs: %d boxes traced%n", com.alexmcclellan.betapt.render.EntityCapture.lastUploadedCount()));
                        } else report.append("Vulkan mobs: failed: ").append(com.alexmcclellan.betapt.render.VkBridge.liveError).append('\n');
                        // same scene at midnight: lava and torch light, with a torch in your hand
                        savedHandStack = mc.player.inventory.main[mc.player.inventory.selectedSlot];
                        mc.player.inventory.main[mc.player.inventory.selectedSlot] = new net.minecraft.item.ItemStack(50, 1, 0);
                        // M9: the same with the LabPBR test pack (scripts/make-pbr-test-pack.py), if it's installed
                        java.io.File pbr = new java.io.File(Minecraft.getRunDirectory(), "texturepacks/BetaPT-PBR-test.zip");
                        if (pbr.isFile()) {
                            savedPack = mc.texturePacks.selected;
                            mc.texturePacks.select(new net.minecraft.client.resource.pack.ZippedTexturePack(pbr));
                            mc.textureManager.reload();
                            next(Stage.PBR_VK, 3.0);
                            return;
                        }
                        PathTracer.INSTANCE.reflections = savedReflections;
                        next(Stage.LAVA_NIGHT_VK, 2.0);
                    } else if (stage == Stage.PBR_VK) {
                        screenshot(mc, "pbr-test-vk");
                        report.append("LabPBR test pack: ").append(com.alexmcclellan.betapt.render.BlockPalette.hasPbr() ? "maps loaded" : "maps NOT found").append('\n');
                        mc.texturePacks.select(savedPack);
                        mc.textureManager.reload();
                        PathTracer.INSTANCE.reflections = savedReflections;
                        next(Stage.LAVA_NIGHT_VK, 2.0);
                    } else if (stage == Stage.LAVA_NIGHT_VK) {
                        screenshot(mc, "lava-night-vk");
                        float[] hl = PathTracer.INSTANCE.handLight;
                        report.append(String.format("Torch in hand at midnight: hand drawn at %.2f %.2f %.2f of full brightness (traced light)%n", hl[0], hl[1], hl[2]));
                        savedHandMode = PathTracer.INSTANCE.handMode;
                        PathTracer.INSTANCE.handMode = PathTracer.HAND_TRACED; // the same, with the hand and torch traced
                        next(Stage.HAND_TRACED_VK, 1.5);
                    } else if (stage == Stage.HAND_TRACED_VK) {
                        screenshot(mc, "hand-traced-vk");
                        PathTracer.INSTANCE.handMode = savedHandMode;
                        // denoisers compared: how fast the scene darkens after the torch leaves your hand
                        savedDenoiser = PathTracer.INSTANCE.denoiserMode;
                        PathTracer.INSTANCE.denoiserMode = PathTracer.DENOISER_STANDARD;
                        report.append("Denoisers, torch taken out of your hand at midnight (centre of the screen):\n");
                        next(Stage.DN_SETTLE, 1.5);
                    } else if (stage == Stage.DN_SETTLE) {
                        dnLum[0] = centreBrightness(mc);
                        mc.player.inventory.main[mc.player.inventory.selectedSlot] = null;
                        next(Stage.DN_AFTER, 0.25);
                    } else if (stage == Stage.DN_AFTER) {
                        dnLum[1] = centreBrightness(mc);
                        screenshot(mc, PathTracer.INSTANCE.denoiserMode == PathTracer.DENOISER_ADVANCED ? "dn-advanced-0.25s" : "dn-standard-0.25s");
                        next(Stage.DN_SETTLED, 1.5);
                    } else if (stage == Stage.DN_SETTLED) {
                        dnLum[2] = centreBrightness(mc);
                        boolean adv = PathTracer.INSTANCE.denoiserMode == PathTracer.DENOISER_ADVANCED;
                        double done = Math.abs(dnLum[0] - dnLum[2]) < 1 ? 100 : 100 * (dnLum[0] - dnLum[1]) / (dnLum[0] - dnLum[2]);
                        report.append(String.format("  %s: brightness %.1f with torch, %.1f after 0.25 s, %.1f settled: %.0f%% of the change after 0.25 s%n",
                                adv ? "Advanced" : "Standard", dnLum[0], dnLum[1], dnLum[2], done));
                        if (!adv) {
                            PathTracer.INSTANCE.denoiserMode = PathTracer.DENOISER_ADVANCED;
                            mc.player.inventory.main[mc.player.inventory.selectedSlot] = new net.minecraft.item.ItemStack(50, 1, 0);
                            next(Stage.DN_SETTLE, 1.5);
                            return;
                        }
                        PathTracer.INSTANCE.denoiserMode = savedDenoiser;
                        mc.player.inventory.main[mc.player.inventory.selectedSlot] = savedHandStack;
                        // fallback: pretend this PC has no Vulkan ray tracing; the OpenGL tracer must take over
                        PathTracer.INSTANCE.view = PathTracer.View.PATH;
                        savedHardwareRtFb = PathTracer.INSTANCE.hardwareRt;
                        PathTracer.INSTANCE.hardwareRt = true;
                        com.alexmcclellan.betapt.render.VkBridge.simulateUnavailable(true);
                        next(Stage.FALLBACK_GL, 1.5);
                    } else if (stage == Stage.FALLBACK_GL) {
                        PathTracer pt = PathTracer.INSTANCE;
                        boolean ok = pt.enabled && pt.pathView() && !pt.vkActive;
                        screenshot(mc, "fallback-gl");
                        report.append("Fallback with Vulkan unavailable: ").append(ok ? "OpenGL tracer took over" : "FAILED")
                                .append(" (F3 says: ").append(com.alexmcclellan.betapt.render.VkBridge.liveError).append(")\n");
                        com.alexmcclellan.betapt.render.VkBridge.simulateUnavailable(false);
                        pt.hardwareRt = savedHardwareRtFb;
                        pt.view = PathTracer.View.PATH;
                        pt.enabled = false;
                        next(Stage.FLASH_VANILLA, 1.0);
                    } else {
                        screenshot(mc, "mobs-flash-vanilla");
                        PathTracer.INSTANCE.enabled = true;
                        flashMobs = false;
                        restoreQuietly(mc);
                        galleryView = false;
                        if (groundLockY != 0) { lockY = groundLockY; groundLockY = 0; keepLooking(mc); } // back down to the test spot
                        mc.world.setTime(originalTime);
                        // M7: open the Path Tracer settings page and photograph it (afterHud, once it's drawn)
                        mc.setScreen(new com.alexmcclellan.betapt.gui.PathTracerOptionsScreen(null));
                        next(Stage.MENU, 0.5);
                    }
                }
            }
            case LOOK_PT -> {
                keepLooking(mc);
                mc.world.setTime(LOOKS[lookIndex][0]);
                if (now >= stageEndNanos) {
                    String name = "look-" + LOOK_TIME_NAMES[lookIndex / LOOK_STEPS.length] + "-" + LOOKS[lookIndex][1];
                    screenshot(mc, name);
                    final int li = lookIndex;
                    WRITER.submit(() -> addToLookSheet(li)); // runs after that shot is decoded, on the writer thread
                    if (li == LOOKS.length - 1) report.append("Screenshot: look-steps.png (all look steps side by side)\n");
                    float[] e = PathTracer.INSTANCE.exposureState();
                    report.append(String.format("  %s: exposure %.3f%n", name, e[0]));
                    if (++lookIndex < LOOKS.length) {
                        applyLook(mc);
                        stageEndNanos = now + 600_000_000L;
                    } else {
                        PathTracer.INSTANCE.realism = PathTracer.DEFAULT_REALISM;
                        mc.world.setTime(originalTime);
                        PathTracer.INSTANCE.enabled = false;
                        next(Stage.SWITCH_VANILLA, 2); // give vanilla time to rebuild its chunk meshes
                    }
                }
            }
            case SWITCH_VANILLA -> {
                keepLooking(mc);
                if (now >= stageEndNanos) next(Stage.SAMPLE_VANILLA, BetaPTConfig.autotestSampleSeconds);
            }
            default -> {}
        }
    }

    /** Called at the very end of each frame, after the HUD and any menu are drawn. */
    public static void afterHud(Minecraft mc) {
        if (stage == Stage.MENU && System.nanoTime() >= stageEndNanos) {
            screenshot(mc, "menu");
            mc.setScreen(null);
            if (!BetaPTConfig.autotestServer.isEmpty()) startMultiplayer(mc);
            else finish(mc);
            return;
        }
        if (!captureHudNext) return;
        captureHudNext = false;
        mc.options.debugHud = false;
        if (stage == Stage.SAMPLE_PT) {
            screenshot(mc, "pathtracer-hud");
            // M7: what each part of the frame costs (see PROBES)
            probeIndex = 0;
            startProbe(mc);
        } else if (stage == Stage.SAMPLE_VANILLA) {
            screenshot(mc, "vanilla-hud");
            originalTime = mc.world.getTime();
            startSweep(mc, Stage.SWEEP_VANILLA);
        }
    }

    /**
     * Block-update test: build a 15 x 15 red wool ring with a glowstone centre, 24 blocks
     * south of the player (in view), sitting on the ground. The screenshot on the very next
     * frame must show it, and the one after restoring must not.
     */
    private static void placeMarker(Minecraft mc) {
        // Straight ahead of the camera, close enough to be in the open part of the view.
        double fx = -Math.sin(Math.toRadians(camYaw)), fz = Math.cos(Math.toRadians(camYaw));
        double dist = Math.max(10, Math.min(24, camOpen * 0.5));
        int cx = (int) Math.floor(mc.player.x + fx * dist), cz = (int) Math.floor(mc.player.z + fz * dist);
        markerUndo.clear();
        for (int dz = -7; dz <= 7; dz++) {
            for (int dx = -7; dx <= 7; dx++) {
                boolean ring = Math.abs(dx) == 7 || Math.abs(dz) == 7;
                boolean centre = dx == 0 && dz == 0;
                if (!ring && !centre) continue;
                int x = cx + dx, z = cz + dz;
                int y = Math.min(127, mc.world.getTopY(x, z));
                markerUndo.add(new int[]{x, y, z, mc.world.getBlockId(x, y, z), mc.world.getBlockMeta(x, y, z)});
            }
        }
        writeUndo(); // before touching the world
        for (int[] b : markerUndo) {
            boolean centre = b[0] == cx && b[2] == cz;
            if (centre) mc.world.setBlock(b[0], b[1], b[2], 89);       // glowstone
            else mc.world.setBlock(b[0], b[1], b[2], 35, 14);          // red wool
        }
        report.append("Marker: ").append(markerUndo.size()).append(" blocks placed around x=").append(cx).append(" z=").append(cz).append('\n');
    }

    private static void restoreMarker(Minecraft mc) {
        for (int[] b : markerUndo) mc.world.setBlock(b[0], b[1], b[2], b[3], b[4]);
        markerUndo.clear();
        try {
            Files.deleteIfExists(undoFile());
        } catch (IOException e) {
            BetaPT.LOGGER.error("Could not delete marker undo file", e);
        }
    }

    // The marker's original blocks are written to disk before it is built, so if the game is
    // closed mid-test the next run puts the world back before doing anything else.
    private static Path undoFile() {
        return BetaPTConfig.gameDir().resolve("betapt").resolve("marker-undo.txt");
    }

    private static boolean galleryView, flashMobs;
    // Every F10 step (0, 25, 50, 75, 100% realistic) at noon, sunset and midnight; realism in percent.
    private static final long[] LOOK_TIMES = {6000, 12000, 18000};
    private static final String[] LOOK_TIME_NAMES = {"noon", "sunset", "midnight"};
    private static final int[] LOOK_STEPS = {0, 25, 50, 75, 100};
    private static final long[][] LOOKS = new long[LOOK_TIMES.length * LOOK_STEPS.length][];
    static {
        int k = 0;
        for (long t : LOOK_TIMES) for (int r : LOOK_STEPS) LOOKS[k++] = new long[]{t, r};
    }
    private static int lookIndex;
    private static BufferedImage lookSheet;

    private static void applyLook(Minecraft mc) {
        PathTracer.INSTANCE.realism = LOOKS[lookIndex][1] / 100f;
        mc.world.setTime(LOOKS[lookIndex][0]);
    }

    /** Adds the shot just taken to look-steps.png: one row per time of day, one column per F10 step. */
    private static void addToLookSheet(int index) {
        int cw = 512, ch = 288, cols = LOOK_STEPS.length, rows = LOOK_TIMES.length;
        if (lookSheet == null) lookSheet = new BufferedImage(cw * cols, ch * rows, BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D g = lookSheet.createGraphics();
        g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        int col = index % cols, row = index / cols;
        g.drawImage(lastShot, col * cw, row * ch, cw, ch, null);
        g.setColor(java.awt.Color.BLACK);
        g.fillRect(col * cw, row * ch, 200, 22);
        g.setColor(java.awt.Color.WHITE);
        g.drawString(LOOK_TIME_NAMES[row] + ", " + LOOK_STEPS[col] + "% realistic", col * cw + 6, row * ch + 16);
        g.dispose();
        if (index == LOOKS.length - 1) {
            try {
                ImageIO.write(lookSheet, "png", outDir().resolve("look-steps.png").toFile());
            } catch (IOException e) {
                BetaPT.LOGGER.error("Could not write look-steps.png", e);
            }
            lookSheet = null;
        }
    }
    private static final java.util.ArrayList<double[]> galleryMobs = new java.util.ArrayList<>();
    private static final java.util.ArrayList<net.minecraft.entity.Entity> galleryMobEntities = new java.util.ArrayList<>();
    private static float pitchNow() { return galleryView ? 30f : camPitch; }
    private static double groundLockY;

    /**
     * A row of the block shapes M6 added (stairs in all 4 directions, a fence with a corner,
     * slab, cake, pressure plate, snow, lever, trapdoors, door, extended piston, and a torch,
     * button and ladder on walls), built on a stone platform floating in open sky above the
     * test spot, with the camera moved up onto it for the gallery shots.
     *
     * Why in the sky: it used to be built on the ground, clearing the space above it. Sand
     * hanging over that cleared space later fell in, and the undo journal can't put back
     * blocks it never recorded, so every run quietly dug a hole near spawn (and changed the
     * benchmark scene). In open air everything it touches is air, so the undo is exact.
     */
    private static void buildGallery(Minecraft mc) {
        double fx = -Math.sin(Math.toRadians(camYaw)), fz = Math.cos(Math.toRadians(camYaw));
        int ax, az; // forward, snapped to the nearest axis
        if (Math.abs(fx) > Math.abs(fz)) { ax = (int) Math.signum(fx); az = 0; } else { ax = 0; az = (int) Math.signum(fz); }
        int rx = -az, rz = ax;                      // screen right
        int bx = (int) Math.floor(lockX), bz = (int) Math.floor(lockZ);
        java.util.function.IntBinaryOperator X0 = (dist, col) -> bx + ax * dist + rx * col;
        java.util.function.IntBinaryOperator Z0 = (dist, col) -> bz + az * dist + rz * col;
        int highest = 0; // tallest thing under the platform
        for (int dist = -1; dist <= 9; dist++) for (int col = -5; col <= 5; col++)
            highest = Math.max(highest, mc.world.getTopY(X0.applyAsInt(dist, col), Z0.applyAsInt(dist, col)));
        int gy = Math.min(118, Math.max(100, highest + 6)); // platform height: clear sky, at least 6 above everything
        groundLockY = lockY;
        lockY = gy + 1 + 1.62;                            // stand on the platform for the gallery shots
        java.util.LinkedHashMap<Long, int[]> place = new java.util.LinkedHashMap<>();
        java.util.function.BiConsumer<int[], int[]> put = (pos, blk) -> place.put(
                ((long) pos[0] & 0xFFFFFFL) << 32 | ((long) pos[1] & 0xFFL) << 24 | ((long) pos[2] & 0xFFFFFFL),
                new int[]{pos[0], pos[1], pos[2], blk[0], blk[1]});
        java.util.function.IntBinaryOperator X = (dist, col) -> bx + ax * dist + rx * col;
        java.util.function.IntBinaryOperator Z = (dist, col) -> bz + az * dist + rz * col;
        for (int dist = -1; dist <= 9; dist++) for (int col = -5; col <= 5; col++) {
            int x = X.applyAsInt(dist, col), z = Z.applyAsInt(dist, col);
            put.accept(new int[]{x, gy, z}, new int[]{1, 0});                                   // stone floor (camera stands at dist 0)
            for (int y = gy + 1; y <= gy + 4; y++) put.accept(new int[]{x, y, z}, new int[]{0, 0}); // air (already is: recorded for the undo)
        }
        // metadata that points at the block the item hangs on (torch/button use one scheme, ladder another)
        int wallMeta = ax == -1 ? 1 : ax == 1 ? 2 : az == -1 ? 3 : 4;   // support is "forward" of the item
        int ladderMeta = ax == -1 ? 5 : ax == 1 ? 4 : az == -1 ? 3 : 2;
        int y1 = gy + 1;
        int[][] items = {
                // dist, col, id, meta
                {4, -4, 67, 0}, {4, -3, 67, 1}, {4, -2, 67, 2}, {4, -1, 67, 3},  // cobblestone stairs, 4 directions
                {4, 1, 44, 0}, {4, 2, 92, 2}, {4, 3, 70, 0}, {4, 4, 78, 3},       // slab, cake (bitten), pressure plate, snow
                {6, -4, 85, 0}, {6, -3, 85, 0}, {6, -2, 85, 0}, {7, -2, 85, 0},   // fence with a corner
                {6, 0, 69, 5}, {6, 2, 96, 0}, {6, 3, 96, 4},                      // floor lever, trapdoor shut and open
                {8, -1, 1, 0}, {8, 1, 1, 0}, {8, 3, 1, 0},                        // three stone posts for wall items
                {7, -1, 77, wallMeta}, {7, 1, 50, wallMeta}, {7, 3, 65, ladderMeta}, // button, torch, ladder
                {8, -4, 33, 1 | 8},                                                 // piston, extended upward
                {6, 1, 69, 5 | 8},                                                  // floor lever, switched on
                {8, 5, 1, 0}, {7, 5, 69, wallMeta},                                 // lever on a wall
        };
        for (int[] it : items) put.accept(new int[]{X.applyAsInt(it[0], it[1]), y1, Z.applyAsInt(it[0], it[1])}, new int[]{it[2], it[3]});
        put.accept(new int[]{X.applyAsInt(8, -4), y1 + 1, Z.applyAsInt(8, -4)}, new int[]{34, 1});   // its head
        put.accept(new int[]{X.applyAsInt(6, 4), y1, Z.applyAsInt(6, 4)}, new int[]{64, 0});         // door, lower half
        put.accept(new int[]{X.applyAsInt(6, 4), y1 + 1, Z.applyAsInt(6, 4)}, new int[]{64, 8});     // upper half
        // M9: shiny blocks for the reflection shots: diamond, gold | iron, obsidian
        put.accept(new int[]{X.applyAsInt(5, -5), gy + 1, Z.applyAsInt(5, -5)}, new int[]{57, 0});
        put.accept(new int[]{X.applyAsInt(5, -4), gy + 1, Z.applyAsInt(5, -4)}, new int[]{41, 0});
        put.accept(new int[]{X.applyAsInt(5, 4), gy + 1, Z.applyAsInt(5, 4)}, new int[]{42, 0});
        put.accept(new int[]{X.applyAsInt(5, 5), gy + 1, Z.applyAsInt(5, 5)}, new int[]{49, 0});
        // M9: two glass blocks in front of the creeper (the clear part reflects) and a small water pool on the right
        put.accept(new int[]{X.applyAsInt(2, 0), gy + 1, Z.applyAsInt(2, 0)}, new int[]{20, 0});
        put.accept(new int[]{X.applyAsInt(2, 1), gy + 1, Z.applyAsInt(2, 1)}, new int[]{20, 0});
        for (int col = 3; col <= 4; col++) {
            int x = X.applyAsInt(2, col), z = Z.applyAsInt(2, col);
            put.accept(new int[]{x, gy, z}, new int[]{9, 0});
            put.accept(new int[]{x, gy - 1, z}, new int[]{1, 0});
        }
        // a small lava pool sunk into the floor (stone underneath so it can't run out of the platform)
        for (int col = -2; col <= -1; col++) {
            int x = X.applyAsInt(2, col), z = Z.applyAsInt(2, col);
            put.accept(new int[]{x, gy, z}, new int[]{11, 0});
            put.accept(new int[]{x, gy - 1, z}, new int[]{1, 0});
        }

        markerUndo.clear();
        for (int[] p : place.values())
            markerUndo.add(new int[]{p[0], p[1], p[2], mc.world.getBlockId(p[0], p[1], p[2]), mc.world.getBlockMeta(p[0], p[1], p[2])});
        writeUndo();
        // Floor, cleared air and stone posts first, then the items: some blocks (buttons) check
        // for a wall to hang on the moment they're placed and drop as an item if it isn't there yet.
        for (int pass = 0; pass < 2; pass++)
            for (int[] p : place.values())
                if ((p[3] == 0 || p[3] == 1) == (pass == 0)) mc.world.setBlockWithoutNotifyingNeighbors(p[0], p[1], p[2], p[3], p[4]);
        dirtyAround(mc);

        // M6: a few animals in front of the blocks (peaceful mode removes monsters straight away).
        // afterTick holds them in place, facing the camera, so both shots show the same pose.
        for (net.minecraft.entity.Entity e : galleryMobEntities) e.markDead(); // the herd would stand inside the gallery
        galleryMobEntities.clear();
        galleryMobs.clear();
        // Hostile mobs need the difficulty above Peaceful (Peaceful deletes them on their first tick),
        // so the gallery runs on Easy. afterTick keeps your health full, holds every mob still, puts
        // out zombies and skeletons burning in the noon sun, and removes skeleton arrows. The creeper
        // stands 4 blocks away, out of its 3-block fuse range. Back to Peaceful when the gallery is gone.
        mc.options.difficulty = 1;
        mc.world.difficulty = 1;
        net.minecraft.world.World w = mc.world;
        Object[][] mobs = {
                // entity, distance ahead, column
                {new net.minecraft.entity.passive.PigEntity(w), 3, -5}, {new net.minecraft.entity.passive.SheepEntity(w), 3, -3},
                {new net.minecraft.entity.mob.ZombieEntity(w), 3, -1}, {new net.minecraft.entity.mob.SkeletonEntity(w), 3, 1},
                {new net.minecraft.entity.mob.SpiderEntity(w), 3, 4}, {new net.minecraft.entity.passive.ChickenEntity(w), 2, 2},
                {new net.minecraft.entity.mob.CreeperEntity(w), 4, 0}};
        for (Object[] m : mobs) {
            net.minecraft.entity.Entity e = (net.minecraft.entity.Entity) m[0];
            int dist = (Integer) m[1], col = (Integer) m[2];
            double x = X.applyAsInt(dist, col) + 0.5, z = Z.applyAsInt(dist, col) + 0.5;
            e.setPositionAndAngles(x, y1, z, camYaw + 180f, 0f);
            mc.world.spawnEntity(e);
            galleryMobs.add(new double[]{x, y1, z, camYaw + 180f});
            galleryMobEntities.add(e);
        }
        galleryView = true;
        report.append("Shape gallery: ").append(place.size()).append(" blocks placed\n");
    }

    /**
     * Animals scattered through the test view, 6 to 30 blocks out, so every shot (path traced,
     * vanilla, each time of day) has some to compare. Held in place each tick like the
     * player, so they don't wander between shots, and removed when the test ends.
     */
    private static void clearStrayItems(Minecraft mc) {
        int n = 0;
        for (Object o : new java.util.ArrayList<>(mc.world.entities)) {
            if (o instanceof net.minecraft.entity.ItemEntity item
                    && Math.abs(item.x - lockX) < 48 && Math.abs(item.z - lockZ) < 48) { item.markDead(); n++; }
        }
        if (n > 0) report.append("Removed ").append(n).append(" dropped items left by earlier runs\n");
    }

    private static void spawnHerd(Minecraft mc) {
        double fx = -Math.sin(Math.toRadians(camYaw)), fz = Math.cos(Math.toRadians(camYaw));
        double rx = -fz, rz = fx; // screen right
        double[][] spots = {{6, -3}, {8, 3}, {10, -6}, {12, 1}, {14, 6}, {17, -2}, {20, 4}, {24, -5}, {28, 2}, {32, -1}};
        float[] turn = {0, 60, 150, 220, 300, 30, 110, 260, 190, 330};
        int placed = 0;
        for (int i = 0; i < spots.length; i++) {
            double x = lockX + fx * spots[i][0] + rx * spots[i][1], z = lockZ + fz * spots[i][0] + rz * spots[i][1];
            int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
            int top = mc.world.getTopY(bx, bz);
            int below = mc.world.getBlockId(bx, top - 1, bz);
            if (below == 0 || below == 8 || below == 9 || below == 10 || below == 11) continue; // only on dry ground
            net.minecraft.entity.Entity e = switch (i % 5) {
                case 0 -> new net.minecraft.entity.passive.PigEntity(mc.world);
                case 1 -> new net.minecraft.entity.passive.SheepEntity(mc.world);
                case 2 -> new net.minecraft.entity.passive.CowEntity(mc.world);
                case 3 -> new net.minecraft.entity.passive.ChickenEntity(mc.world);
                default -> new net.minecraft.entity.passive.WolfEntity(mc.world);
            };
            float yaw = camYaw + turn[i];
            e.setPositionAndAngles(bx + 0.5, top, bz + 0.5, yaw, 0f);
            mc.world.spawnEntity(e);
            galleryMobs.add(new double[]{bx + 0.5, top, bz + 0.5, yaw});
            galleryMobEntities.add(e);
            placed++;
        }
        report.append("Animals placed in view: ").append(placed).append('\n');
    }

    /** Put the recorded blocks back without triggering block updates, then delete the journal. */
    private static void restoreQuietly(Minecraft mc) {
        mc.options.difficulty = 0; // back to Peaceful for the rest of the test (finish() restores your own setting)
        mc.world.difficulty = 0;
        for (net.minecraft.entity.Entity e : galleryMobEntities) e.markDead();
        galleryMobEntities.clear();
        galleryMobs.clear();
        for (int[] b : markerUndo) mc.world.setBlockWithoutNotifyingNeighbors(b[0], b[1], b[2], b[3], b[4]);
        dirtyAround(mc);
        markerUndo.clear();
        try {
            Files.deleteIfExists(undoFile());
        } catch (Exception e) {
            BetaPT.LOGGER.error("Could not delete marker undo file", e);
        }
    }

    /** Quiet block changes don't tell Beta's renderer to rebuild; do that by hand over the touched area. */
    private static void dirtyAround(Minecraft mc) {
        if (markerUndo.isEmpty()) return;
        int x0 = Integer.MAX_VALUE, y0 = Integer.MAX_VALUE, z0 = Integer.MAX_VALUE, x1 = Integer.MIN_VALUE, y1 = Integer.MIN_VALUE, z1 = Integer.MIN_VALUE;
        for (int[] b : markerUndo) {
            x0 = Math.min(x0, b[0]); y0 = Math.min(y0, b[1]); z0 = Math.min(z0, b[2]);
            x1 = Math.max(x1, b[0]); y1 = Math.max(y1, b[1]); z1 = Math.max(z1, b[2]);
        }
        mc.world.setBlocksDirty(x0 - 1, y0 - 1, z0 - 1, x1 + 1, y1 + 1, z1 + 1);
    }

    private static void writeUndo() {
        StringBuilder sb = new StringBuilder();
        for (int[] b : markerUndo) sb.append(b[0]).append(' ').append(b[1]).append(' ').append(b[2]).append(' ').append(b[3]).append(' ').append(b[4]).append('\n');
        try {
            Files.createDirectories(undoFile().getParent());
            Files.writeString(undoFile(), sb.toString());
        } catch (IOException e) {
            BetaPT.LOGGER.error("Could not write marker undo file", e);
        }
    }

    private static void applyLeftoverUndo(Minecraft mc) {
        if (!Files.exists(undoFile())) return;
        try {
            int n = 0;
            for (String line : Files.readAllLines(undoFile())) {
                String[] f = line.trim().split(" ");
                if (f.length != 5) continue;
                mc.world.setBlock(Integer.parseInt(f[0]), Integer.parseInt(f[1]), Integer.parseInt(f[2]), Integer.parseInt(f[3]), Integer.parseInt(f[4]));
                n++;
            }
            Files.delete(undoFile());
            BetaPT.LOGGER.info("Autotest: removed {} marker blocks left over from an interrupted run", n);
            report.append("Cleaned up ").append(n).append(" marker blocks from an interrupted run\n");
        } catch (Exception e) {
            BetaPT.LOGGER.error("Could not apply marker undo file", e);
        }
    }

    private static float camYaw, camPitch;
    private static float panDegrees;
    private static long panStartNanos;
    private static final float PAN_SPEED = 60f; // degrees per second, a relaxed look-around
    private static double camLift, camOpen;
    private static String viewNote = "";

    /**
     * Picks where the camera looks. A benchmark that stares at a wall 3 blocks away only
     * measures the easy case (every ray stops at once), so with autotest.yaw=auto we try
     * 16 compass directions at 3 heights and keep the one that sees farthest.
     */
    private static void chooseView(Minecraft mc, double x, double eyeY, double z) {
        camPitch = BetaPTConfig.autotestPitch;
        if (!Float.isNaN(BetaPTConfig.autotestYaw)) {
            camYaw = BetaPTConfig.autotestYaw; camLift = 0; camOpen = 24;
            viewNote = "View: fixed yaw from config";
            return;
        }
        double bestScore = -1;
        for (double lift : new double[]{0, 4, 8}) {
            for (int i = 0; i < 16; i++) {
                float yaw = i * 22.5f;
                double open = sightline(mc, x, eyeY + lift, z, yaw, 0) + sightline(mc, x, eyeY + lift, z, yaw, 6);
                double score = open - lift * 4; // prefer standing on the ground when it is nearly as good
                if (score > bestScore) { bestScore = score; camYaw = yaw; camLift = lift; camOpen = open * 0.5; }
            }
        }
        viewNote = String.format("View: auto, yaw %.1f, %.0f blocks above ground, sees ~%.0f blocks", camYaw, camLift, camOpen);
    }

    /** How far a ray from (x, y, z) travels before it enters a non-air block, capped at 96. */
    private static double sightline(Minecraft mc, double x, double y, double z, float yaw, float pitchDown) {
        double p = Math.toRadians(pitchDown), w = Math.toRadians(yaw);
        double dx = -Math.sin(w) * Math.cos(p), dy = -Math.sin(p), dz = Math.cos(w) * Math.cos(p);
        for (double t = 0.5; t < 96; t += 0.5) {
            int by = (int) Math.floor(y + dy * t);
            if (by < 0) return t;
            if (by > 127) return 96;
            if (mc.world.getBlockId((int) Math.floor(x + dx * t), by, (int) Math.floor(z + dz * t)) != 0) return t;
        }
        return 96;
    }

    /**
     * How long each time-of-day shot waits. Path traced: exposure jumps straight to its target
     * during the test (PathTracer.snapExposure), so it only needs the denoiser's ~24 frames.
     * Vanilla: Beta rebuilds its chunk meshes when the sky brightness changes.
     */
    private static long shotNanos(Stage s) {
        return s == Stage.SWEEP_VANILLA ? 1_200_000_000L : 600_000_000L;
    }

    private static void startSweep(Minecraft mc, Stage s) {
        next(s, shotNanos(s) / 1e9);
        sweepIndex = 0;
        mc.world.setTime(SWEEP_TIMES[0]);
    }

    private static void keepLooking(Minecraft mc) {
        mc.player.yaw = mc.player.prevYaw = camYaw + panDegrees;
        mc.player.pitch = mc.player.prevPitch = pitchNow();
        // Hold the player in place so walking during the test can't change the scene.
        mc.player.setPosition(lockX, lockY, lockZ);
        mc.player.prevX = mc.player.lastTickX = lockX;
        mc.player.prevY = mc.player.lastTickY = lockY;
        mc.player.prevZ = mc.player.lastTickZ = lockZ;
        mc.player.velocityX = mc.player.velocityY = mc.player.velocityZ = 0;
        ((com.alexmcclellan.betapt.mixin.EntityAccessor) mc.player).betapt$setFallDistance(0f); // the camera may hover a few blocks up; no fall damage when released
    }

    private static void next(Stage s, double seconds) {
        stage = s;
        stageEndNanos = System.nanoTime() + (long) (seconds * 1e9);
        samples.clear();
        BetaPT.LOGGER.info("Autotest: {}", s);
    }

    private static int MC_W, MC_H;

    private static void summarize(String label, boolean pt) {
        double[] sorted = samples.stream().mapToDouble(Double::doubleValue).toArray();
        Arrays.sort(sorted);
        double avg = Arrays.stream(sorted).average().orElse(0);
        double p50 = sorted[sorted.length / 2];
        double p99 = sorted[(int) Math.min(sorted.length - 1, Math.floor(sorted.length * 0.99))];
        String line = String.format("%s at %dx%d: %d frames, avg %.2f ms (%.0f fps), median %.2f ms, 99th pct %.2f ms%s%n",
                label, MC_W, MC_H, sorted.length, avg, 1000.0 / avg, p50, p99,
                pt ? String.format(", GPU time for our pass %.3f ms (%s)", PathTracer.INSTANCE.gpuMs(), PathTracer.INSTANCE.stageSummary()) : "");
        report.append(line);
        BetaPT.LOGGER.info("Autotest: {}", line.trim());
    }

    private static BufferedImage lastShot;

    /**
     * Screenshots: the pixels are copied off the GPU right away (fast), but turning them into
     * a PNG and saving it (~0.3 s for a 1440p image) happens on a background thread, so the
     * game doesn't freeze for every shot. One thread, so files are written in order.
     */
    private static final java.util.concurrent.ExecutorService WRITER = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "betapt-screenshots");
        t.setDaemon(true);
        return t;
    });

    private static void screenshot(Minecraft mc, String name) {
        int w = mc.displayWidth, h = mc.displayHeight;
        ByteBuffer buf = BufferUtils.createByteBuffer(w * h * 4);
        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
        GL11.glReadPixels(0, 0, w, h, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
        Path file;
        try {
            file = outDir().resolve(name + ".png");
        } catch (IOException e) {
            BetaPT.LOGGER.error("Autotest screenshot folder unavailable", e);
            return;
        }
        report.append("Screenshot: ").append(file.getFileName()).append('\n');
        WRITER.submit(() -> {
            BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int i = ((h - 1 - y) * w + x) * 4; // GL rows run bottom to top
                    img.setRGB(x, y, (buf.get(i) & 0xFF) << 16 | (buf.get(i + 1) & 0xFF) << 8 | (buf.get(i + 2) & 0xFF));
                }
            }
            lastShot = img;
            try {
                ImageIO.write(img, "png", file.toFile());
                BetaPT.LOGGER.info("Autotest screenshot: {}", file);
            } catch (IOException e) {
                BetaPT.LOGGER.error("Autotest screenshot failed", e);
            }
        });
    }

    /** Wait (up to 20 s) for the background thread to finish writing every screenshot. */
    private static void waitForScreenshots() {
        try {
            WRITER.submit(() -> {}).get(20, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception e) {
            BetaPT.LOGGER.error("Screenshots still saving after 20 s", e);
        }
    }

    private static int savedDifficulty = -1;
    private static float[] savedLook;
    private static boolean savedMobShadows = true;
    private static boolean savedHardwareRt = true;
    private static net.minecraft.item.ItemStack savedHandStack;
    private static int savedHandMode, savedDenoiser, savedReflections;
    private static net.minecraft.client.resource.pack.TexturePack savedPack;
    private static boolean savedHardwareRtFb;
    private static final double[] dnLum = new double[3];

    /** Average brightness (0..255) of the middle 512 x 512 pixels of what's on screen now. */
    private static double centreBrightness(Minecraft mc) {
        int s = Math.min(512, Math.min(mc.displayWidth, mc.displayHeight));
        int x0 = (mc.displayWidth - s) / 2, y0 = (mc.displayHeight - s) / 2;
        ByteBuffer b = BufferUtils.createByteBuffer(s * s * 3);
        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
        GL11.glReadPixels(x0, y0, s, s, GL11.GL_RGB, GL11.GL_UNSIGNED_BYTE, b);
        double sum = 0;
        for (int i = 0; i < s * s; i++) sum += 0.2126 * (b.get(i * 3) & 255) + 0.7152 * (b.get(i * 3 + 1) & 255) + 0.0722 * (b.get(i * 3 + 2) & 255);
        return sum / (s * s);
    }
    private static boolean savedDebugHud;

    private static void finish(Minecraft mc) {
        stage = Stage.DONE;
        restore(mc);
        waitForScreenshots();
        try {
            Files.writeString(outDir().resolve("autotest-report.txt"), report.toString());
        } catch (IOException e) {
            BetaPT.LOGGER.error("Autotest report failed", e);
        }
        BetaPT.LOGGER.info("Autotest finished:\n{}", report);
        if (BetaPTConfig.autotestQuit) mc.scheduleStop();
    }

    /** Puts the settings, world time and player back as they were before the test (safe to call twice). */
    private static void multiplayerFrame(Minecraft mc) {
        long now = System.nanoTime();
        PathTracer pt = PathTracer.INSTANCE;
        if (stageEndNanos - now < 2_000_000_000L && pt.vkActive)
            mpSamples.add(new double[]{now, com.alexmcclellan.betapt.render.VkBridge.liveGpuMs});
        if (now < stageEndNanos) return;
        // does the game itself have the terrain? (tells a server/sync problem apart from a tracer one)
        int bx = (int) Math.floor(mc.player.x), by = (int) Math.floor(mc.player.y), bz = (int) Math.floor(mc.player.z), solid = 0;
        for (int x = -8; x < 8; x++) for (int y = -8; y < 8; y++) for (int z = -8; z < 8; z++) if (mc.world.getBlockId(bx + x, by + y, bz + z) != 0) solid++;
        report.append(String.format("  at %d %d %d: %d of 4096 blocks around the player are not air; chunk type %s%n", bx, by, bz, solid,
                mc.world.getChunk(bx >> 4, bz >> 4).getClass().getSimpleName()));
        net.minecraft.world.chunk.ChunkSource cs = mc.world.getChunkSource();
        BetaPT.LOGGER.info("Autotest MP: at {} {} {}: {} of 4096 not air; chunk {}; source {} loaded={}; tracer slots loaded {}", bx, by, bz, solid,
                mc.world.getChunk(bx >> 4, bz >> 4).getClass().getName(), cs.getClass().getName(), cs.isChunkLoaded(bx >> 4, bz >> 4),
                PathTracer.INSTANCE.voxels.loadedSlots);
        if (!pt.vkActive) screenshot(mc, pt.enabled ? "mp-pt" : "mp-beta");
        if (pt.vkActive) {
            screenshot(mc, "mp-vk");
            int n = mpSamples.size();
            double frame = n > 1 ? (mpSamples.get(n - 1)[0] - mpSamples.get(0)[0]) / 1e6 / (n - 1) : 0, g = 0;
            for (double[] v : mpSamples) g += v[1];
            report.append(String.format("  Vulkan view: frame %.2f ms average, %.2f ms GPU, over %d frames; %d players and mobs boxes traced%n",
                    frame, g / Math.max(1, n), n, com.alexmcclellan.betapt.render.EntityCapture.lastUploadedCount()));
            report.append("  ").append(com.alexmcclellan.betapt.render.VkBridge.liveInfo).append('\n');
        } else {
            report.append("  Vulkan view didn't run: ").append(com.alexmcclellan.betapt.render.VkBridge.liveError).append('\n');
        }
        pt.view = PathTracer.View.PATH;
        stage = Stage.MP_LEAVE;
        stageEndNanos = now + 500_000_000L;
    }

    private static void restore(Minecraft mc) {
        if (worldTimeAtStart >= 0 && mc.world != null) mc.world.setTime(worldTimeAtStart);
        worldTimeAtStart = -1;
        flashMobs = false;
        PathTracer.INSTANCE.snapExposure = false;
        PathTracer.INSTANCE.debugMask = 0;
        PathTracer.INSTANCE.legacyFrame = false;
        if (probeSavedViewDistance >= 0 && stage == Stage.DONE && mc.options.viewDistance != probeSavedViewDistance) mc.options.viewDistance = probeSavedViewDistance;
        if (savedLook != null) {
            PathTracer.INSTANCE.realism = savedLook[0];
            PathTracer.INSTANCE.brightness = savedLook[1];
            PathTracer.INSTANCE.denoise = savedLook[2] != 0;
            PathTracer.INSTANCE.renderScale = savedLook[3];
            PathTracer.INSTANCE.sharpen = savedLook[4];
            PathTracer.INSTANCE.upscaler = (int) savedLook[5];
            PathTracer.INSTANCE.cloudShadows = savedLook[6];
            PathTracer.INSTANCE.traceDistance = (int) savedLook[7];
            PathTracer.INSTANCE.entityShadows = savedMobShadows;
            savedLook = null;
        }
        // Hand the player back one block above the test spot, so they never end up stuck in the ground.
        if (groundLockY != 0) { lockY = groundLockY; groundLockY = 0; } // stopped during the gallery: not up on the platform
        if (mc.player != null && lockY != 0) {
            mc.player.setPositionAndAngles(lockX, lockY + 1.0, lockZ, mc.player.yaw, mc.player.pitch);
            mc.player.velocityX = mc.player.velocityY = mc.player.velocityZ = 0;
            ((com.alexmcclellan.betapt.mixin.EntityAccessor) mc.player).betapt$setFallDistance(0f);
        }
        for (net.minecraft.entity.Entity e : galleryMobEntities) e.markDead(); // in case the gallery never ran
        galleryMobEntities.clear();
        galleryMobs.clear();
        if (savedDifficulty >= 0) {
            mc.options.difficulty = savedDifficulty;
            if (mc.world != null) mc.world.difficulty = savedDifficulty;
            savedDifficulty = -1;
        }
        mc.options.debugHud = savedDebugHud;
        PathTracer.INSTANCE.enabled = BetaPTConfig.startEnabled;
        PathTracer.INSTANCE.hardwareRt = savedHardwareRt;
        PathTracer.INSTANCE.view = PathTracer.View.PATH;
    }

    // ---- multiplayer check: leave the test world, join the server, look at it with the Vulkan tracer ----
    private static final java.util.ArrayList<double[]> mpSamples = new java.util.ArrayList<>();

    private static void startMultiplayer(Minecraft mc) {
        restore(mc);
        lockX = lockY = lockZ = 0; // never move the player on the server
        String[] hp = BetaPTConfig.autotestServer.split(":");
        int port = hp.length > 1 ? Integer.parseInt(hp[1].trim()) : 25565;
        report.append("Multiplayer (").append(BetaPTConfig.autotestServer).append("):\n");
        mc.setWorld(null); // saves and closes the test world, as Save and Quit does
        mc.setScreen(new net.minecraft.client.gui.screen.ConnectScreen(mc, hp[0].trim(), port));
        stage = Stage.MP_JOIN;
        stageEndNanos = System.nanoTime() + 25_000_000_000L;
    }

    private static Path runDir;

    /** Each run gets its own folder, betapt/runs/<date>_<time>, so earlier results are kept for comparison. */
    private static Path outDir() throws IOException {
        if (runDir == null) {
            String stamp = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss"));
            runDir = BetaPTConfig.gameDir().resolve("betapt").resolve("runs").resolve(stamp);
        }
        Files.createDirectories(runDir);
        return runDir;
    }
}
