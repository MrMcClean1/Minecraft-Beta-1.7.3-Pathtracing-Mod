package com.mrmcclean.betapt.test;

import static com.mrmcclean.betapt.test.AutoTest.*;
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

/** The autotest's scene: the marker ring, the block gallery, the mob herd, the undo file and picking a view. */
final class AutoTestScene {
    private AutoTestScene() {}

    /**
     * Block-update test: build a 15 x 15 red wool ring with a glowstone centre, 24 blocks
     * south of the player (in view), sitting on the ground. The screenshot on the very next
     * frame must show it, and the one after restoring must not.
     */
    static void placeMarker(Minecraft mc) {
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

    static void restoreMarker(Minecraft mc) {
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
    static Path undoFile() {
        return BetaPTConfig.gameDir().resolve("betapt").resolve("marker-undo.txt");
    }

    static boolean galleryView, flashMobs;
    // Every F10 step (0, 25, 50, 75, 100% realistic) at noon, sunset and midnight; realism in percent.
    static final long[] LOOK_TIMES = {6000, 12000, 18000};
    static final String[] LOOK_TIME_NAMES = {"noon", "sunset", "midnight"};
    static final int[] LOOK_STEPS = {0, 25, 50, 75, 100};
    static final long[][] LOOKS = new long[LOOK_TIMES.length * LOOK_STEPS.length][];
    static {
        int k = 0;
        for (long t : LOOK_TIMES) for (int r : LOOK_STEPS) LOOKS[k++] = new long[]{t, r};
    }
    static int lookIndex;
    static BufferedImage lookSheet;

    static void applyLook(Minecraft mc) {
        PathTracer.INSTANCE.realism = LOOKS[lookIndex][1] / 100f;
        mc.world.setTime(LOOKS[lookIndex][0]);
    }

    /** Adds the shot just taken to look-steps.png: one row per time of day, one column per F10 step. */
    static void addToLookSheet(int index) {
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
    static final java.util.ArrayList<double[]> galleryMobs = new java.util.ArrayList<>();
    static final java.util.ArrayList<net.minecraft.entity.Entity> galleryMobEntities = new java.util.ArrayList<>();
    static float pitchNow() { return galleryView ? 30f : camPitch; }
    static double groundLockY;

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
    /** Writes two lines on the sign at x, y, z (the sign's String[] of four lines). */
    private static void signText(Minecraft mc, int x, int y, int z, String a, String b) {
        Object be = mc.world.getBlockEntity(x, y, z);
        if (be == null) return;
        for (java.lang.reflect.Field f : be.getClass().getDeclaredFields())
            if (f.getType() == String[].class) {
                try { f.setAccessible(true); String[] t = (String[]) f.get(be); t[0] = a; t[1] = b; } catch (Exception ignored) {}
                return;
            }
    }

    static void buildGallery(Minecraft mc) {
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
        int signRot = az == 1 ? 8 : az == -1 ? 0 : ax == 1 ? 4 : 12;   // standing sign, text toward the camera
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
                {6, -1, 63, signRot}, {8, 0, 1, 0}, {7, 0, 68, ladderMeta},         // signs: standing, and on a stone post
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
        signText(mc, X.applyAsInt(6, -1), y1, Z.applyAsInt(6, -1), "Standing", "sign");
        signText(mc, X.applyAsInt(7, 0), y1, Z.applyAsInt(7, 0), "Wall", "sign");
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
    static void clearStrayItems(Minecraft mc) {
        int n = 0;
        for (Object o : new java.util.ArrayList<>(mc.world.entities)) {
            if (o instanceof net.minecraft.entity.ItemEntity item
                    && Math.abs(item.x - lockX) < 48 && Math.abs(item.z - lockZ) < 48) { item.markDead(); n++; }
        }
        if (n > 0) report.append("Removed ").append(n).append(" dropped items left by earlier runs\n");
    }

    static void spawnHerd(Minecraft mc) {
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
    static void restoreQuietly(Minecraft mc) {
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
    static void dirtyAround(Minecraft mc) {
        if (markerUndo.isEmpty()) return;
        int x0 = Integer.MAX_VALUE, y0 = Integer.MAX_VALUE, z0 = Integer.MAX_VALUE, x1 = Integer.MIN_VALUE, y1 = Integer.MIN_VALUE, z1 = Integer.MIN_VALUE;
        for (int[] b : markerUndo) {
            x0 = Math.min(x0, b[0]); y0 = Math.min(y0, b[1]); z0 = Math.min(z0, b[2]);
            x1 = Math.max(x1, b[0]); y1 = Math.max(y1, b[1]); z1 = Math.max(z1, b[2]);
        }
        mc.world.setBlocksDirty(x0 - 1, y0 - 1, z0 - 1, x1 + 1, y1 + 1, z1 + 1);
    }

    static void writeUndo() {
        StringBuilder sb = new StringBuilder();
        for (int[] b : markerUndo) sb.append(b[0]).append(' ').append(b[1]).append(' ').append(b[2]).append(' ').append(b[3]).append(' ').append(b[4]).append('\n');
        try {
            Files.createDirectories(undoFile().getParent());
            Files.writeString(undoFile(), sb.toString());
        } catch (IOException e) {
            BetaPT.LOGGER.error("Could not write marker undo file", e);
        }
    }

    static void applyLeftoverUndo(Minecraft mc) {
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

    static float camYaw, camPitch;
    static float panDegrees;
    static long panStartNanos;
    static final float PAN_SPEED = 60f; // degrees per second, a relaxed look-around
    static double camLift, camOpen;
    static String viewNote = "";

    /**
     * Picks where the camera looks. A benchmark that stares at a wall 3 blocks away only
     * measures the easy case (every ray stops at once), so with autotest.yaw=auto we try
     * 16 compass directions at 3 heights and keep the one that sees farthest.
     */
    static void chooseView(Minecraft mc, double x, double eyeY, double z) {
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
    static double sightline(Minecraft mc, double x, double y, double z, float yaw, float pitchDown) {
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
}
