package com.mrmcclean.betapt.test;

import static com.mrmcclean.betapt.test.AutoTestScene.*;
import static com.mrmcclean.betapt.test.AutoTestReport.*;

import com.mrmcclean.betapt.BetaPT;
import com.mrmcclean.betapt.config.BetaPTConfig;
import com.mrmcclean.betapt.gl.GlProbe;
import com.mrmcclean.betapt.render.PathTracer;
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
    enum Stage { WAIT_TITLE, LOADING, WARMUP, SAMPLE_PT, PROBE_PT, VK_PROBE, VK_LIVE, VK_BOUNCE2, RTX, RAW_PT, PHOTO, TIMELAPSE, MARKER_PLACED, MARKER_RESTORED, PAN_PT, SWEEP_PT, LOOK_PT, SWITCH_VANILLA, SAMPLE_VANILLA, SWEEP_VANILLA, GALLERY_VANILLA, GALLERY_PT, FLASH_PT, FLASH_VK, PBR_VK, LAVA_NIGHT_VK, HAND_TRACED_VK, DN_SETTLE, DN_AFTER, DN_SETTLED, FALLBACK_GL, FLASH_VANILLA, MENU, MP_JOIN, MP_SETTLE, MP_LEAVE, DONE }

    // Times of day photographed in both renderers: Beta time 6000 is noon, 12000 sunset, 18000 midnight.
    static final long[] SWEEP_TIMES = {6000, 12000, 12800, 18000, 23300};
    static final String[] SWEEP_NAMES = {"noon", "sunset", "dusk", "midnight", "sunrise"};
    static int sweepIndex;
    static long originalTime;
    static long worldTimeAtStart = -1;
    static final java.util.EnumSet<Stage> NOON_STAGES = java.util.EnumSet.of(Stage.WARMUP, Stage.SAMPLE_PT, Stage.PROBE_PT,
            Stage.VK_PROBE, Stage.VK_LIVE, Stage.VK_BOUNCE2, Stage.RAW_PT, Stage.MARKER_PLACED, Stage.MARKER_RESTORED, Stage.PAN_PT,
            Stage.SWITCH_VANILLA, Stage.SAMPLE_VANILLA);

    static Stage stage = Stage.WAIT_TITLE;
    static long stageEndNanos;
    static final java.util.ArrayList<Double> samples = new java.util.ArrayList<>();
    static boolean captureHudNext;
    static final java.util.ArrayList<int[]> markerUndo = new java.util.ArrayList<>(); // x, y, z, id, meta
    static int frameCountdown;
    static long lastNanos, loadingLogged;
    static final StringBuilder report = new StringBuilder();

    static double lockX, lockY, lockZ;
    static long testStartNanos;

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
                    ((com.mrmcclean.betapt.mixin.CreeperAccessor) c).betapt$setFuseTime(20);
                    ((com.mrmcclean.betapt.mixin.CreeperAccessor) c).betapt$setLastFuseTime(20);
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

    static long spotWaitStart;

    /**
     * Cost probe: the same view, measured with parts of the work switched off one at a time,
     * GPU time averaged over one second each. The difference from "everything" is what that
     * part costs. "Old frame order" draws the path tracer the pre-M6 way (Beta's own drawing
     * cancelled), to see whether sharing the frame with Beta slows the tracer down.
     */
    record Probe(String name, int mask, boolean legacy, float scale, String shot, int viewDistance) {
        Probe(String name, int mask, boolean legacy) { this(name, mask, legacy, 1f, null, -1); }
        Probe(String name, int mask, boolean legacy, float scale, String shot) { this(name, mask, legacy, scale, shot, -1); }
    }
    static final Probe[] PROBES = {
            new Probe("everything", 0, false, 1f, "scale-100"),
            new Probe("no sun shadow ray", 1, false),
            new Probe("no torch/lava light ray", 2, false),
            new Probe("no bounce (and its sun ray)", 4 | 8, false),
            new Probe("no sun ray from the bounce", 8, false),
            new Probe("camera rays only", 15, false),
            new Probe("camera + sun shadow rays", 2 | 4 | 8, false), // M8b: compare with the Vulkan probe
            new Probe("no cloud shadows", 128, false, 1f, "clouds-off"), // M8: compare with scale-100
            new Probe("mobs drawn by Beta (not traced)", 32, false, 1f, "mobs-beta"),
            // the Effects page (256: god rays alone, 512: all six; wet surfaces only cost anything in rain)
            new Probe("+ god rays (Effects)", 256, false, 1f, "fx-godrays"),
            new Probe("+ all six effects", 512, false),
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
    static int probeSavedViewDistance = -1;
    static int probeIndex;
    static final java.util.ArrayList<double[]> vkLiveSamples = new java.util.ArrayList<>();
    static long probeMeasureNanos;
    static boolean probeMeasuring;

    static void startProbe(Minecraft mc) {
        if (probeIndex == 0) {
            report.append("Cost probe (GPU ms per frame, averaged over 1 s each; Normal render distance unless noted):\n");
            probeSavedViewDistance = mc.options.viewDistance;
        }
        int vd = PROBES[probeIndex].viewDistance;
        mc.options.viewDistance = vd >= 0 ? vd : probeSavedViewDistance;
        PathTracer.INSTANCE.debugMask = PROBES[probeIndex].mask & ~(32 | 64 | 128 | 256 | 512);
        int m = PROBES[probeIndex].mask;
        PathTracer.INSTANCE.setEffects((m & 512) != 0 ? 63 : (m & 256) != 0 ? PathTracer.FX_GODRAYS : 0);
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
    static boolean testSpotReady(Minecraft mc, long now) {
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
        ((com.mrmcclean.betapt.mixin.EntityAccessor) mc.player).betapt$setFallDistance(0f);
        return false;
    }

    /** Short status for the on-screen banner. */
    public static String status() {
        return "Automatic test running (" + stage.name().toLowerCase().replace('_', ' ') + "), hands off for a few seconds";
    }

    /** Called at the start of every game tick. */
    public static void onTick(Minecraft mc) {
        WorldShots.tick(mc);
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
            com.mrmcclean.betapt.bots.TestQuiet.mute(mc.options); // muted while it runs, put back at the end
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
        WorldShots.frame(mc);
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
                if (now - loadingLogged > 10_000_000_000L) {
                    loadingLogged = now;
                    BetaPT.LOGGER.info("Autotest: loading (world {}, player {}, screen {})", mc.world != null, mc.player != null,
                            mc.currentScreen == null ? "none" : mc.currentScreen.getClass().getName());
                }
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
                    // effects off, so timings compare with runs from before they existed; the probes time them separately
                    savedEffects = PathTracer.INSTANCE.effects();
                    PathTracer.INSTANCE.setEffects(0);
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
                    if (pt) report.append("Per-dimension settings self-test: ").append(com.mrmcclean.betapt.config.PtSettings.selfTest()).append('\n');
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
                        java.util.Map<String, Object> r = com.mrmcclean.betapt.render.VkBridge.probe(mc, pt.lastCam, pt.tanHalfFov(),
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
                    vkLiveSamples.add(new double[]{System.nanoTime(), com.mrmcclean.betapt.render.VkBridge.liveGpuMs, com.mrmcclean.betapt.render.VkBridge.liveCpuMs, com.mrmcclean.betapt.render.VkBridge.liveSendMs,
                            com.mrmcclean.betapt.render.VkBridge.chunksSent, com.mrmcclean.betapt.render.VkBridge.chunksMeshed});
                if (now >= stageEndNanos) {
                    report.append("Vulkan path tracer (RT hardware, mobs included; same denoiser, FSR and screen as the normal tracer):\n");
                    if (pt.view != PathTracer.View.VULKAN) {
                        report.append("  failed: ").append(com.mrmcclean.betapt.render.VkBridge.liveError).append('\n');
                        report.append("  (Vulkan stages skipped; the rest of the test carries on with OpenGL)\n");
                        pt.view = PathTracer.View.PATH;
                        pt.denoise = false;
                        next(Stage.RAW_PT, 0);
                        frameCountdown = 2;
                        return;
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
                        report.append("  ").append(com.mrmcclean.betapt.render.VkBridge.liveInfo).append('\n');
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
                    vkLiveSamples.add(new double[]{System.nanoTime(), com.mrmcclean.betapt.render.VkBridge.liveGpuMs});
                if (now >= stageEndNanos) {
                    double g = 0;
                    for (double[] v : vkLiveSamples) g += v[1];
                    int n = Math.max(1, vkLiveSamples.size());
                    double frame = n > 1 ? (vkLiveSamples.get(n - 1)[0] - vkLiveSamples.get(0)[0]) / 1e6 / (n - 1) : 0;
                    report.append(String.format("Second bounce (Vulkan, same view): frame %.2f ms average, Vulkan %.2f ms GPU%n", frame, g / n));
                    screenshot(mc, "vk-bounce2");
                    pt.bounces = 1;
                    rtxStep = 0;
                    rtxStart();
                }
            }
            case RTX -> {
                keepLooking(mc);
                if (now >= stageEndNanos) {
                    PathTracer pt = PathTracer.INSTANCE;
                    String nv = com.mrmcclean.betapt.render.VkBridge.nvStatus, win = com.mrmcclean.betapt.render.VkBridge.presentStatus;
                    // DLSS-G turns itself off while the window isn't focused (a test in the background): it's checked as switched on
                    boolean ok = rtxStep == 0 ? nv.contains("DLSS running") : rtxStep == 1 ? nv.contains("Ray Reconstruction running")
                            : win.startsWith("Vulkan window: ") && !win.contains("stopped") && !win.contains("off") && nv.contains("Frame Generation on");
                    if (rtxStep == 0) report.append("NVIDIA RTX (Vulkan tracer, render scale 67%):\n");
                    report.append("  ").append(ok ? "PASS " : "FAIL ").append(RTX_NAMES[rtxStep]).append(": ").append(nv);
                    if (rtxStep == 2) report.append("; ").append(win);
                    report.append('\n');
                    screenshot(mc, "rtx-" + rtxStep);
                    if (++rtxStep < RTX_NAMES.length) { rtxStart(); return; }
                    pt.rayReconstruction = false; pt.frameGeneration = false;
                    pt.upscaler = PathTracer.UPSCALER_FSR; pt.renderScale = 1f;
                    com.mrmcclean.betapt.render.VkBridge.reopen();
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
                    // photo mode: stills added up from many samples (PhotoCheck), then on with the marker
                    PhotoCheck.start(mc, report);
                    next(Stage.PHOTO, 0);
                }
            }
            case PHOTO -> {
                keepLooking(mc);
                if (PhotoCheck.frame(mc, report)) {
                    TimeLapseCheck.start(mc, report); // then a short time-lapse from the same view
                    next(Stage.TIMELAPSE, 0);
                }
            }
            case TIMELAPSE -> {
                if (TimeLapseCheck.frame(mc, report)) {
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
                        int signs = com.mrmcclean.betapt.render.EntityCapture.lastSignsTraced;
                        report.append(signs >= 2 ? "PASS" : "FAIL").append(" signs traced (board and post): ").append(signs).append(" of 2 in the gallery\n");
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
                            report.append(String.format("Vulkan mobs: %d boxes traced%n", com.mrmcclean.betapt.render.EntityCapture.lastUploadedCount()));
                        } else report.append("Vulkan mobs: failed: ").append(com.mrmcclean.betapt.render.VkBridge.liveError).append('\n');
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
                        report.append("LabPBR test pack: ").append(com.mrmcclean.betapt.render.BlockPalette.hasPbr() ? "maps loaded" : "maps NOT found").append('\n');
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
                        com.mrmcclean.betapt.render.VkBridge.simulateUnavailable(true);
                        next(Stage.FALLBACK_GL, 1.5);
                    } else if (stage == Stage.FALLBACK_GL) {
                        PathTracer pt = PathTracer.INSTANCE;
                        boolean ok = pt.enabled && pt.pathView() && !pt.vkActive;
                        screenshot(mc, "fallback-gl");
                        report.append("Fallback with Vulkan unavailable: ").append(ok ? "OpenGL tracer took over" : "FAILED")
                                .append(" (F3 says: ").append(com.mrmcclean.betapt.render.VkBridge.liveError).append(")\n");
                        com.mrmcclean.betapt.render.VkBridge.simulateUnavailable(false);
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
                        mc.setScreen(new com.mrmcclean.betapt.gui.PathTracerOptionsScreen(null));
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
     * How long each time-of-day shot waits. Path traced: exposure jumps straight to its target
     * during the test (PathTracer.snapExposure), so it only needs the denoiser's ~24 frames.
     * Vanilla: Beta rebuilds its chunk meshes when the sky brightness changes.
     */
    static long shotNanos(Stage s) {
        return s == Stage.SWEEP_VANILLA ? 1_200_000_000L : 600_000_000L;
    }

    static void startSweep(Minecraft mc, Stage s) {
        next(s, shotNanos(s) / 1e9);
        sweepIndex = 0;
        mc.world.setTime(SWEEP_TIMES[0]);
    }

    static void keepLooking(Minecraft mc) {
        mc.player.yaw = mc.player.prevYaw = camYaw + panDegrees;
        mc.player.pitch = mc.player.prevPitch = pitchNow();
        // Hold the player in place so walking during the test can't change the scene.
        mc.player.setPosition(lockX, lockY, lockZ);
        mc.player.prevX = mc.player.lastTickX = lockX;
        mc.player.prevY = mc.player.lastTickY = lockY;
        mc.player.prevZ = mc.player.lastTickZ = lockZ;
        mc.player.velocityX = mc.player.velocityY = mc.player.velocityZ = 0;
        ((com.mrmcclean.betapt.mixin.EntityAccessor) mc.player).betapt$setFallDistance(0f); // the camera may hover a few blocks up; no fall damage when released
    }

    // NVIDIA RTX: DLSS, then with Ray Reconstruction, then with Frame Generation (its Vulkan window), 4 s each
    static final String[] RTX_NAMES = {"DLSS", "DLSS + Ray Reconstruction", "DLSS + Frame Generation"};
    static int rtxStep;
    static void rtxStart() {
        PathTracer pt = PathTracer.INSTANCE;
        pt.upscaler = PathTracer.UPSCALER_DLSS;
        pt.renderScale = 0.67f;
        pt.rayReconstruction = rtxStep == 1;
        pt.frameGeneration = rtxStep == 2;
        com.mrmcclean.betapt.render.VkBridge.reopen();
        next(Stage.RTX, rtxStep == 0 ? 8.0 : 4.0); // the first one starts Streamline: a new Vulkan device, every chunk sent again
    }

    static void next(Stage s, double seconds) {
        stage = s;
        stageEndNanos = System.nanoTime() + (long) (seconds * 1e9);
        samples.clear();
        BetaPT.LOGGER.info("Autotest: {}", s);
    }

    static int MC_W, MC_H;

    static boolean savedDebugHud;

    static void finish(Minecraft mc) {
        stage = Stage.DONE;
        if (BetaPTConfig.autotestOnce) BetaPTConfig.setTestMode(BetaPTConfig.TestMode.OFF); // started from the menu: once
        restore(mc);
        com.mrmcclean.betapt.bots.TestQuiet.restore();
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
    static void multiplayerFrame(Minecraft mc) {
        long now = System.nanoTime();
        PathTracer pt = PathTracer.INSTANCE;
        if (stageEndNanos - now < 2_000_000_000L && pt.vkActive)
            mpSamples.add(new double[]{now, com.mrmcclean.betapt.render.VkBridge.liveGpuMs});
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
                    frame, g / Math.max(1, n), n, com.mrmcclean.betapt.render.EntityCapture.lastUploadedCount()));
            report.append("  ").append(com.mrmcclean.betapt.render.VkBridge.liveInfo).append('\n');
        } else {
            report.append("  Vulkan view didn't run: ").append(com.mrmcclean.betapt.render.VkBridge.liveError).append('\n');
        }
        pt.view = PathTracer.View.PATH;
        stage = Stage.MP_LEAVE;
        stageEndNanos = now + 500_000_000L;
    }

    static int savedEffects = -1;

    static void restore(Minecraft mc) {
        if (savedEffects >= 0) { PathTracer.INSTANCE.setEffects(savedEffects); savedEffects = -1; }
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
            ((com.mrmcclean.betapt.mixin.EntityAccessor) mc.player).betapt$setFallDistance(0f);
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
    static final java.util.ArrayList<double[]> mpSamples = new java.util.ArrayList<>();

    static void startMultiplayer(Minecraft mc) {
        restore(mc);
        lockX = lockY = lockZ = 0; // never move the player on the server
        String[] hp = BetaPTConfig.autotestServer.split(":");
        int port = hp.length > 1 ? Integer.parseInt(hp[1].trim()) : 25565;
        report.append("Multiplayer (").append(BetaPTConfig.autotestServer).append("):\n");
        mc.setWorld(null); // saves and closes the test world, as Save and Quit does
        mc.setScreen(new net.minecraft.client.gui.screen.ConnectScreen(mc, hp[0].trim(), port));
        stage = Stage.MP_JOIN;
        com.mrmcclean.betapt.bots.TestQuiet.mute(mc.options);
        stageEndNanos = System.nanoTime() + 25_000_000_000L;
    }

    static Path runDir;

    /** Each run gets its own folder, betapt/runs/<date>_<time>, so earlier results are kept for comparison. */
    static Path outDir() throws IOException {
        if (runDir == null) {
            String stamp = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss"));
            runDir = BetaPTConfig.gameDir().resolve("betapt").resolve("runs").resolve(stamp);
        }
        Files.createDirectories(runDir);
        return runDir;
    }
}
