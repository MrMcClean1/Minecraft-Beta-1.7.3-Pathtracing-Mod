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
    private enum Stage { WAIT_TITLE, LOADING, WARMUP, SAMPLE_PT, RAW_PT, MARKER_PLACED, MARKER_RESTORED, PAN_PT, SWEEP_PT, SWITCH_VANILLA, SAMPLE_VANILLA, SWEEP_VANILLA, DONE }

    // Times of day photographed in both renderers: Beta time 6000 is noon, 12000 sunset, 18000 midnight.
    private static final long[] SWEEP_TIMES = {6000, 12000, 12800, 18000, 23300};
    private static final String[] SWEEP_NAMES = {"noon", "sunset", "dusk", "midnight", "sunrise"};
    private static int sweepIndex;
    private static long originalTime;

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
     * While the test drives the path tracer, it hands it the exact locked camera instead of
     * the player's. The player still runs physics each tick, and after a slow frame (saving a
     * screenshot takes ~0.3 s) several ticks run at once and nudge the view for a frame,
     * which made some shots come out from a slightly different spot.
     */
    public static com.alexmcclellan.betapt.render.Camera lockedCamera() {
        if (!running() || stage == Stage.LOADING || stage.ordinal() > Stage.SWEEP_PT.ordinal()) return null;
        return com.alexmcclellan.betapt.render.Camera.at(lockX, lockY, lockZ, camYaw + panDegrees, camPitch);
    }

    /** Short status for the on-screen banner. */
    public static String status() {
        return "Automatic test running (" + stage.name().toLowerCase().replace('_', ' ') + "), hands off for a few seconds";
    }

    /** Called at the start of every game tick. */
    public static void onTick(Minecraft mc) {
        if (!BetaPTConfig.autotest) return;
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
                if (mc.world != null && mc.player != null && mc.currentScreen == null) {
                    applyLeftoverUndo(mc);
                    // Peaceful while testing: mobs would wander into the vanilla shots (the path
                    // tracer can't draw them until M6) and could attack the locked-in-place player.
                    savedDifficulty = mc.options.difficulty;
                    mc.options.difficulty = 0;
                    mc.world.difficulty = 0;
                    // Always test from the same spot: standing on the ground at the world spawn,
                    // wherever the player was left last time.
                    int sx = mc.world.getProperties().getSpawnX(), sz = mc.world.getProperties().getSpawnZ();
                    int top = mc.world.getTopY(sx, sz);
                    chooseView(mc, sx + 0.5, top + 1.62, sz + 0.5);
                    mc.player.setPositionAndAngles(sx + 0.5, top + 1.62 + camLift, sz + 0.5, camYaw, camPitch);
                    lockX = mc.player.x; lockY = mc.player.y; lockZ = mc.player.z;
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
                    screenshot(mc, pt ? "pathtracer" : "vanilla");
                    captureHudNext = true; // afterHud() grabs the same frame with the HUD drawn, then moves on
                    mc.options.debugHud = true; // the HUD (drawn after this) shows our F3 lines; the world was drawn without ID labels
                }
            }
            case RAW_PT -> {
                keepLooking(mc);
                if (--frameCountdown <= 0) {
                    screenshot(mc, "pathtracer-raw");
                    PathTracer.INSTANCE.denoise = true;
                    placeMarker(mc);
                    next(Stage.MARKER_PLACED, 3);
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
                        stageEndNanos = now + 2_500_000_000L;
                    } else {
                        mc.world.setTime(originalTime);
                        if (pt) {
                            PathTracer.INSTANCE.enabled = false;
                            next(Stage.SWITCH_VANILLA, 3); // give vanilla time to rebuild its chunk meshes
                        } else {
                            finish(mc);
                        }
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
        if (!captureHudNext) return;
        captureHudNext = false;
        mc.options.debugHud = false;
        if (stage == Stage.SAMPLE_PT) {
            screenshot(mc, "pathtracer-hud");
            // one frame with the denoiser off, to compare with the raw 1-sample image
            PathTracer.INSTANCE.denoise = false;
            next(Stage.RAW_PT, 0);
            frameCountdown = 1;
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

    private static void startSweep(Minecraft mc, Stage s) {
        next(s, 2.5); // 2.5 s per time of day: lets auto exposure settle
        sweepIndex = 0;
        mc.world.setTime(SWEEP_TIMES[0]);
    }

    private static void keepLooking(Minecraft mc) {
        mc.player.yaw = mc.player.prevYaw = camYaw + panDegrees;
        mc.player.pitch = mc.player.prevPitch = camPitch;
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
                pt ? String.format(", GPU time for our pass %.3f ms", PathTracer.INSTANCE.gpuMs()) : "");
        report.append(line);
        BetaPT.LOGGER.info("Autotest: {}", line.trim());
    }

    private static void screenshot(Minecraft mc, String name) {
        int w = mc.displayWidth, h = mc.displayHeight;
        ByteBuffer buf = BufferUtils.createByteBuffer(w * h * 4);
        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
        GL11.glReadPixels(0, 0, w, h, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int i = ((h - 1 - y) * w + x) * 4; // GL rows run bottom to top
                img.setRGB(x, y, (buf.get(i) & 0xFF) << 16 | (buf.get(i + 1) & 0xFF) << 8 | (buf.get(i + 2) & 0xFF));
            }
        }
        try {
            Path dir = outDir();
            Path file = dir.resolve(name + ".png");
            ImageIO.write(img, "png", file.toFile());
            report.append("Screenshot: ").append(file.getFileName()).append('\n');
            BetaPT.LOGGER.info("Autotest screenshot: {}", file);
        } catch (IOException e) {
            BetaPT.LOGGER.error("Autotest screenshot failed", e);
        }
    }

    private static int savedDifficulty = -1;
    private static boolean savedDebugHud;

    private static void finish(Minecraft mc) {
        stage = Stage.DONE;
        if (savedDifficulty >= 0) {
            mc.options.difficulty = savedDifficulty;
            if (mc.world != null) mc.world.difficulty = savedDifficulty;
            savedDifficulty = -1;
        }
        mc.options.debugHud = savedDebugHud;
        PathTracer.INSTANCE.enabled = BetaPTConfig.startEnabled;
        try {
            Files.writeString(outDir().resolve("autotest-report.txt"), report.toString());
        } catch (IOException e) {
            BetaPT.LOGGER.error("Autotest report failed", e);
        }
        BetaPT.LOGGER.info("Autotest finished:\n{}", report);
        if (BetaPTConfig.autotestQuit) mc.scheduleStop();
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
