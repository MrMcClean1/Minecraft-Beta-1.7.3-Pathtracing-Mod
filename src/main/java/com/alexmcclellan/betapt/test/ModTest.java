package com.alexmcclellan.betapt.test;

import com.alexmcclellan.betapt.BetaPT;
import com.alexmcclellan.betapt.config.BetaPTConfig;
import com.alexmcclellan.betapt.render.PathTracer;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.SingleplayerInteractionManager;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The modpack test (betapt.properties: modtest=true), separate from AutoTest. In its own singleplayer world it
 * checks everything the mods add, each with Beta's renderer, the OpenGL tracer and the Vulkan tracer:
 *  1. block gallery: every block the mods add, on a platform in the sky, a page of 24 at a time. Each block's
 *     colour in the traced shots is compared with Beta's own picture; big differences are flagged.
 *  2. held items: every modded item in your hand, traced hand and Beta-drawn hand, as contact sheets;
 *     items that don't show up at all are flagged.
 *  3. lights: every light-giving modded block at night; flagged when the tracer doesn't light the floor.
 *  4. dimensions: every dimension the mods register (through StationAPI): shots and frame times there.
 * Results: .minecraft/betapt/modtest/<date>_<time>/modtest-report.txt plus the pictures. About 2 to 4 minutes.
 * Everything runs off a queue of steps; each waits a few frames for the denoiser and exposure to settle.
 */
public final class ModTest {
    private ModTest() {}

    private static final int VANILLA_BLOCKS = 97;  // Beta 1.7.3's own block IDs end at 96 (trapdoor)
    private static final int PER_PAGE_X = 6, PER_PAGE_Z = 4, SPACING = 2;
    private static int SETTLE = 28, SETTLE_HAND = 12;
    private static final String WORLD = "BetaPTModTest";

    private enum State { WAIT_TITLE, LOADING, RUNNING, DONE }
    private static State state = State.WAIT_TITLE;
    private static final ArrayDeque<Step> steps = new ArrayDeque<>();
    private static int wait;
    private static Step current;
    private static final StringBuilder report = new StringBuilder();
    private static Path dir;
    private static double lockX, lockY, lockZ;
    private static float lockYaw, lockPitch;
    private static long holdTime = -1;
    private static int baseX, baseY, baseZ;
    private static final java.util.concurrent.ExecutorService WRITER = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "betapt-modtest-writer");
        t.setDaemon(true);
        return t;
    });

    private interface Step { void run(Minecraft mc); }

    public static boolean running() { return BetaPTConfig.modtest && (state == State.LOADING || state == State.RUNNING); }

    public static String status() { return "Modpack test running (" + steps.size() + " steps left), hands off"; }

    // ------------------------------------------------------------------ hooks (MinecraftMixin, GameRendererMixin)

    public static void onTick(Minecraft mc) {
        if (!BetaPTConfig.modtest || BetaPTConfig.autotest) return;
        if (state == State.WAIT_TITLE && mc.world == null && mc.currentScreen instanceof TitleScreen) {
            BetaPT.LOGGER.info("Modpack test: opening world {}", WORLD);
            state = State.LOADING;
            mc.setScreen(null);
            mc.interactionManager = new SingleplayerInteractionManager(mc);
            mc.startGame(WORLD, WORLD, 20261006L);
            mc.setScreen(null);
        }
    }

    public static void afterTick(Minecraft mc) {
        if (state != State.RUNNING || mc.player == null) return;
        mc.player.setPositionAndAngles(lockX, lockY, lockZ, lockYaw, lockPitch);
        mc.player.prevX = mc.player.lastTickX = lockX;
        mc.player.prevY = mc.player.lastTickY = lockY;
        mc.player.prevZ = mc.player.lastTickZ = lockZ;
        mc.player.prevYaw = lockYaw;
        mc.player.prevPitch = lockPitch;
        mc.player.velocityX = mc.player.velocityY = mc.player.velocityZ = 0;
        ((com.alexmcclellan.betapt.mixin.EntityAccessor) mc.player).betapt$setFallDistance(0f);
        if (holdTime >= 0 && mc.world != null) mc.world.setTime(holdTime);
    }

    /** After the world is drawn (any renderer), before the HUD: where shots are taken. */
    public static void afterWorld(Minecraft mc) {
        if (!BetaPTConfig.modtest || BetaPTConfig.autotest || mc.world == null || mc.player == null) return;
        if (state == State.LOADING) {
            if (mc.currentScreen != null) return;
            start(mc);
            return;
        }
        if (state != State.RUNNING) return;
        PathTracer.INSTANCE.snapExposure = true;
        captureMatrices(mc);
        if (wait > 0) { wait--; return; }
        Step s = steps.poll();
        if (s == null) { finish(mc); return; }
        try {
            s.run(mc);
        } catch (Throwable t) {
            BetaPT.LOGGER.error("Modpack test step failed", t);
            report.append("Step failed: ").append(t).append('\n');
        }
    }

    // ------------------------------------------------------------------ setup

    private static void start(Minecraft mc) {
        state = State.RUNNING;
        try {
            String stamp = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss"));
            dir = BetaPTConfig.gameDir().resolve("betapt").resolve("modtest").resolve(stamp);
            Files.createDirectories(dir);
        } catch (Exception e) {
            BetaPT.LOGGER.error("Modpack test folder unavailable", e);
            state = State.DONE;
            return;
        }
        report.append("Beta Path Tracer ").append(BetaPT.version).append(" modpack test, ").append(java.time.LocalDateTime.now()).append('\n');
        report.append("Window ").append(mc.displayWidth).append('x').append(mc.displayHeight).append('\n');
        savedHideHud = mc.options.hideHud;
        savedBob = mc.options.bobView;
        savedHand = mc.player.inventory.main[mc.player.inventory.selectedSlot];
        savedHandMode = PathTracer.INSTANCE.handMode;
        savedHardwareRt = PathTracer.INSTANCE.hardwareRt;
        mc.options.bobView = false;
        mc.options.hideHud = true;
        savedDifficulty = mc.options.difficulty;
        mc.options.difficulty = 0;
        mc.world.difficulty = 0;
        baseX = (int) Math.floor(mc.player.x) - 6;
        baseZ = (int) Math.floor(mc.player.z) + 4;
        baseY = 100;
        holdTime = mc.world.getTime() - mc.world.getTime() % 24000 + 6000; // noon

        List<Integer> blocks = new ArrayList<>(), lights = new ArrayList<>();
        int beyond = 0;
        for (int id = VANILLA_BLOCKS; id < Block.BLOCKS.length; id++) {
            Block b = Block.BLOCKS[id];
            if (b == null) continue;
            if (id > 255) beyond++;
            blocks.add(id);
            if (id < Block.BLOCKS_LIGHT_LUMINANCE.length && Block.BLOCKS_LIGHT_LUMINANCE[id] > 0) lights.add(id);
        }
        List<Integer> items = new ArrayList<>();
        for (int id = 360; id < Item.ITEMS.length; id++) if (Item.ITEMS[id] != null && id != 2256 && id != 2257) items.add(id);
        for (int id : blocks) if (id < 256 && Item.ITEMS[id] != null) items.add(id);
        if (BetaPTConfig.modtestQuick) { // smoke test on a slow machine: a little of everything
            SETTLE = 2; SETTLE_HAND = 1;
            blocks = new ArrayList<>(blocks.subList(0, Math.min(blocks.size(), PER_PAGE_X * PER_PAGE_Z)));
            lights = new ArrayList<>(lights.subList(0, Math.min(lights.size(), 4)));
            items = new ArrayList<>(items.subList(0, Math.min(items.size(), 4)));
            report.append("QUICK RUN (modtest.quick): one page, 4 lights, 4 items, short waits\n");
        }
        report.append(String.format("Modded blocks: %d (%d with IDs above 255, which the tracer can't show yet), light-giving %d, modded items %d%n",
                blocks.size(), beyond, lights.size(), items.size()));
        BetaPT.LOGGER.info("Modpack test: {} blocks, {} lights, {} items", blocks.size(), lights.size(), items.size());

        steps.add(m -> clearArea(m, 0));
        // page 0: Beta's own blocks, as a reference (they should match between the renderers)
        final List<Integer> reference = List.of(1, 2, 3, 4, 5, 12, 13, 17, 18, 20, 24, 35, 41, 42, 45, 47, 48, 49, 57, 79, 80, 82, 87, 89);
        steps.add(m -> placePage(m, reference));
        threeShots("gallery-0-vanilla", reference, false);
        for (int p = 0; p * PER_PAGE_X * PER_PAGE_Z < blocks.size(); p++) {
            List<Integer> page = blocks.subList(p * PER_PAGE_X * PER_PAGE_Z, Math.min(blocks.size(), (p + 1) * PER_PAGE_X * PER_PAGE_Z));
            final int pageNo = p + 1;
            final List<Integer> ids = new ArrayList<>(page);
            steps.add(m -> placePage(m, ids));
            threeShots("gallery-" + pageNo, ids, false);
        }
        steps.add(m -> report.append(galleryReport()));
        steps.add(m -> heldItemsStart(m));
        for (int id : items) {
            steps.add(m -> holdItem(m, id, PathTracer.HAND_TRACED));
            steps.add(m -> grabHand(m, id, true));
            steps.add(m -> holdItem(m, id, PathTracer.HAND_BETA));
            steps.add(m -> grabHand(m, id, false));
        }
        steps.add(ModTest::heldItemsReport);
        if (!lights.isEmpty()) {
            final List<Integer> lightIds = lights;
            steps.add(m -> placeLights(m, lightIds));
            threeShots("lights-night", lightIds, true);
            steps.add(m -> report.append(lightsReport()));
        }
        steps.add(ModTest::dimensionsStart);
    }

    /** Beta's renderer, then the OpenGL tracer, then Vulkan: same view, each settled before the shot. */
    private static void threeShots(String name, List<Integer> ids, boolean lightsTest) {
        steps.add(m -> { PathTracer.INSTANCE.enabled = false; wait = BetaPTConfig.modtestQuick ? 1 : 6; });
        steps.add(m -> shot(m, name + "-beta", ids, 0, lightsTest));
        steps.add(m -> { PathTracer.INSTANCE.enabled = true; PathTracer.INSTANCE.hardwareRt = false; PathTracer.INSTANCE.view = PathTracer.View.PATH; wait = SETTLE; });
        steps.add(m -> shot(m, name + "-gl", ids, 1, lightsTest));
        steps.add(m -> { PathTracer.INSTANCE.view = PathTracer.View.VULKAN; wait = SETTLE + (BetaPTConfig.modtestQuick ? 0 : 8); });
        steps.add(m -> shot(m, name + (PathTracer.INSTANCE.vkActive ? "-vk" : "-vk-unavailable"), ids, 2, lightsTest));
    }

    private static void look(Minecraft mc, double x, double y, double z, float yaw, float pitch) {
        lockX = x; lockY = y; lockZ = z; lockYaw = yaw; lockPitch = pitch;
        afterTick(mc);
    }

    /** Air above the test platform, and a white floor (wool) under it. */
    private static void clearArea(Minecraft mc, int unused) {
        for (int x = baseX - 4; x < baseX + PER_PAGE_X * SPACING + 4; x++)
            for (int z = baseZ - 10; z < baseZ + PER_PAGE_Z * SPACING + 6; z++) {
                mc.world.setBlock(x, baseY - 1, z, 35, 0);
                for (int y = baseY; y < baseY + 14; y++) if (mc.world.getBlockId(x, y, z) != 0) mc.world.setBlock(x, y, z, 0);
            }
        wait = BetaPTConfig.modtestQuick ? 2 : 20; // the tracer re-reads those chunks
    }

    private static void clearPage(Minecraft mc) {
        for (int x = baseX - 1; x < baseX + PER_PAGE_X * SPACING + 1; x++)
            for (int z = baseZ - 1; z < baseZ + PER_PAGE_Z * SPACING + 1; z++)
                for (int y = baseY; y < baseY + 3; y++) if (mc.world.getBlockId(x, y, z) != 0) mc.world.setBlock(x, y, z, 0);
        for (Object o : new ArrayList<>(mc.world.entities))
            if (o instanceof net.minecraft.entity.ItemEntity it && Math.abs(it.x - baseX) < 30 && Math.abs(it.z - baseZ) < 30) it.markDead();
    }

    private static final List<String> placeProblems = new ArrayList<>();

    private static void placePage(Minecraft mc, List<Integer> ids) {
        clearPage(mc);
        for (int i = 0; i < ids.size(); i++) {
            int id = ids.get(i), x = baseX + (i % PER_PAGE_X) * SPACING, z = baseZ + (i / PER_PAGE_X) * SPACING;
            try {
                mc.world.setBlock(x, baseY, z, id, 0);
                if (mc.world.getBlockId(x, baseY, z) != id) placeProblems.add(id + " " + name(id) + ": doesn't stay placed");
            } catch (Throwable t) {
                placeProblems.add(id + " " + name(id) + ": placing it threw " + t);
            }
        }
        look(mc, baseX + (PER_PAGE_X - 1) * SPACING / 2.0 + 0.5, baseY + 6.2, baseZ - 4.5, 0f, 45f);
        wait = BetaPTConfig.modtestQuick ? 1 : 8;
    }

    private static void placeLights(Minecraft mc, List<Integer> ids) {
        clearPage(mc);
        holdTime = holdTime - holdTime % 24000 + 18000; // midnight
        int n = Math.min(ids.size(), PER_PAGE_X * PER_PAGE_Z);
        for (int i = 0; i < n; i++) {
            int x = baseX + (i % PER_PAGE_X) * SPACING, z = baseZ + (i / PER_PAGE_X) * SPACING;
            try { mc.world.setBlock(x, baseY, z, ids.get(i), 0); } catch (Throwable ignored) {}
        }
        if (ids.size() > n) report.append("Lights test: only the first ").append(n).append(" of ").append(ids.size()).append(" light blocks fit\n");
        look(mc, baseX + (PER_PAGE_X - 1) * SPACING / 2.0 + 0.5, baseY + 6.2, baseZ - 4.5, 0f, 45f);
        wait = BetaPTConfig.modtestQuick ? 2 : 30;
    }

    private static String name(int id) {
        try {
            Block b = Block.BLOCKS[id];
            String n = b.getTranslatedName();
            return n == null || n.isEmpty() ? b.getClass().getSimpleName() : n + " (" + b.getClass().getSimpleName() + ")";
        } catch (Throwable t) {
            return Block.BLOCKS[id] == null ? "?" : Block.BLOCKS[id].getClass().getSimpleName();
        }
    }

    // ------------------------------------------------------------------ screen capture and projection

    private static float[] mv = new float[16], pr = new float[16];
    private static double camX, camY, camZ;

    private static void captureMatrices(Minecraft mc) {
        FloatBuffer a = BufferUtils.createFloatBuffer(16), b = BufferUtils.createFloatBuffer(16);
        GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, a);
        GL11.glGetFloat(GL11.GL_PROJECTION_MATRIX, b);
        a.get(mv); b.get(pr);
        camX = mc.player.x; camY = mc.player.y; camZ = mc.player.z;
    }

    /** World point to window pixel (x right, y down), or null when behind the camera. */
    private static int[] project(Minecraft mc, double wx, double wy, double wz) {
        double x = wx - camX, y = wy - camY, z = wz - camZ;
        double ex = mv[0] * x + mv[4] * y + mv[8] * z + mv[12];
        double ey = mv[1] * x + mv[5] * y + mv[9] * z + mv[13];
        double ez = mv[2] * x + mv[6] * y + mv[10] * z + mv[14];
        double cx = pr[0] * ex + pr[4] * ey + pr[8] * ez + pr[12];
        double cy = pr[1] * ex + pr[5] * ey + pr[9] * ez + pr[13];
        double cw = pr[3] * ex + pr[7] * ey + pr[11] * ez + pr[15];
        if (cw <= 0.01) return null;
        return new int[]{(int) ((cx / cw * 0.5 + 0.5) * mc.displayWidth), (int) ((1 - (cy / cw * 0.5 + 0.5)) * mc.displayHeight)};
    }

    private static int[] grab(Minecraft mc) {
        int w = mc.displayWidth, h = mc.displayHeight;
        ByteBuffer buf = BufferUtils.createByteBuffer(w * h * 4);
        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
        GL11.glReadPixels(0, 0, w, h, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
        int[] px = new int[w * h];
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                int i = ((h - 1 - y) * w + x) * 4;
                px[y * w + x] = (buf.get(i) & 255) << 16 | (buf.get(i + 1) & 255) << 8 | (buf.get(i + 2) & 255);
            }
        return px;
    }

    private static void save(int[] px, int w, int h, String name) {
        WRITER.submit(() -> {
            BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            img.setRGB(0, 0, w, h, px, 0, w);
            try { ImageIO.write(img, "png", dir.resolve(name + ".png").toFile()); } catch (Exception e) { BetaPT.LOGGER.error("Modtest screenshot", e); }
        });
    }

    /** Per block and renderer (0 Beta, 1 OpenGL, 2 Vulkan): {r, g, b, contrast} of the block's middle, and the floor's brightness around it. */
    private static final java.util.Map<String, double[][]> measured = new java.util.LinkedHashMap<>();
    private static final java.util.Map<String, BufferedImage[]> crops = new java.util.LinkedHashMap<>();

    private static void shot(Minecraft mc, String name, List<Integer> ids, int renderer, boolean lightsTest) {
        int w = mc.displayWidth, h = mc.displayHeight;
        int[] px = grab(mc);
        save(px, w, h, name);
        report.append("Screenshot: ").append(name).append(".png\n");
        int n = lightsTest ? Math.min(ids.size(), PER_PAGE_X * PER_PAGE_Z) : ids.size();
        for (int i = 0; i < n; i++) {
            int id = ids.get(i);
            double bx = baseX + (i % PER_PAGE_X) * SPACING + 0.5, bz = baseZ + (i / PER_PAGE_X) * SPACING + 0.5;
            int[] c = project(mc, bx, baseY + 0.5, bz), e = project(mc, bx + 0.5, baseY + 0.5, bz);
            if (c == null || e == null) continue;
            int r = Math.max(3, Math.abs(e[0] - c[0]) / 2);
            String key = (lightsTest ? "L" : "B") + id;
            double[][] m = measured.computeIfAbsent(key, k -> new double[3][6]);
            m[renderer] = stats(px, w, h, c[0], c[1], r);
            if (lightsTest) { // the floor one block in front of the light (towards the camera)
                int[] f = project(mc, bx, baseY - 0.02, bz - 1.0);
                if (f != null) m[renderer][4] = stats(px, w, h, f[0], f[1], r)[4];
            }
            BufferedImage[] cr = crops.computeIfAbsent(key, k -> new BufferedImage[3]);
            cr[renderer] = crop(px, w, h, c[0], c[1], r * 3);
        }
    }

    private static double[] stats(int[] px, int w, int h, int cx, int cy, int r) {
        double sr = 0, sg = 0, sb = 0, sl = 0, sl2 = 0;
        int n = 0;
        for (int y = Math.max(0, cy - r); y < Math.min(h, cy + r); y++)
            for (int x = Math.max(0, cx - r); x < Math.min(w, cx + r); x++) {
                int p = px[y * w + x];
                double R = p >> 16 & 255, G = p >> 8 & 255, B = p & 255, L = 0.2126 * R + 0.7152 * G + 0.0722 * B;
                sr += R; sg += G; sb += B; sl += L; sl2 += L * L; n++;
            }
        if (n == 0) return new double[6];
        double ml = sl / n;
        return new double[]{sr / n, sg / n, sb / n, Math.sqrt(Math.max(0, sl2 / n - ml * ml)), ml, n};
    }

    private static BufferedImage crop(int[] px, int w, int h, int cx, int cy, int r) {
        BufferedImage out = new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 64; y++)
            for (int x = 0; x < 64; x++) {
                int sx = cx - r + x * 2 * r / 64, sy = cy - r + y * 2 * r / 64;
                out.setRGB(x, y, sx < 0 || sy < 0 || sx >= w || sy >= h ? 0 : px[sy * w + sx]);
            }
        return out;
    }

    /** Colour of a measurement with brightness divided out (lighting differs between Beta and the tracer). */
    private static double chromaDistance(double[] a, double[] b) {
        double sa = a[0] + a[1] + a[2] + 1e-3, sb = b[0] + b[1] + b[2] + 1e-3;
        double dr = a[0] / sa - b[0] / sb, dg = a[1] / sa - b[1] / sb, db = a[2] / sa - b[2] / sb;
        return Math.sqrt(dr * dr + dg * dg + db * db);
    }

    private static String galleryReport() {
        StringBuilder s = new StringBuilder("\nBlock gallery (each block's middle: traced colour against Beta's, brightness divided out)\n");
        List<String> flagged = new ArrayList<>();
        List<BufferedImage[]> sheet = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        for (var e : measured.entrySet()) {
            if (!e.getKey().startsWith("B")) continue;
            int id = Integer.parseInt(e.getKey().substring(1));
            double[][] m = e.getValue();
            double dGl = chromaDistance(m[0], m[1]), dVk = chromaDistance(m[0], m[2]);
            boolean flatGl = m[0][3] > 12 && m[1][3] < m[0][3] * 0.25, flatVk = m[0][3] > 12 && m[2][3] < m[0][3] * 0.25;
            String verdict = (dGl > 0.08 || flatGl ? "GL looks wrong " : "") + (dVk > 0.08 || flatVk ? "VK looks wrong" : "");
            s.append(String.format(Locale.ROOT, "  %4d %-45s colour diff GL %.3f VK %.3f  detail Beta %.0f GL %.0f VK %.0f  %s%n",
                    id, trim(name(id), 45), dGl, dVk, m[0][3], m[1][3], m[2][3], verdict));
            if (!verdict.isEmpty()) { flagged.add(id + " " + name(id) + ": " + verdict.trim()); sheet.add(crops.get(e.getKey())); labels.add(id + ""); }
        }
        if (!placeProblems.isEmpty()) s.append("Couldn't place:\n").append(String.join("\n", placeProblems.stream().map(x -> "  " + x).toList())).append('\n');
        s.append("Flagged (").append(flagged.size()).append("):\n");
        for (String f : flagged) s.append("  ").append(f).append('\n');
        if (!sheet.isEmpty()) { contactSheet(sheet, labels, "gallery-flagged", new String[]{"Beta", "OpenGL", "Vulkan"}); s.append("Sheet: gallery-flagged.png (Beta | OpenGL | Vulkan per row)\n"); }
        return s.toString();
    }

    private static String lightsReport() {
        StringBuilder s = new StringBuilder("\nLight blocks at midnight (floor in front: brightness 0-255)\n");
        for (var e : measured.entrySet()) {
            if (!e.getKey().startsWith("L")) continue;
            int id = Integer.parseInt(e.getKey().substring(1));
            double[][] m = e.getValue();
            String verdict = m[0][4] > 40 && (m[1][4] < m[0][4] * 0.2 || m[2][4] < m[0][4] * 0.2) ? "tracer barely lights it" : "";
            s.append(String.format(Locale.ROOT, "  %4d %-45s floor Beta %.0f GL %.0f VK %.0f; the block itself Beta %.0f GL %.0f VK %.0f  %s%n",
                    id, trim(name(id), 45), m[0][4], m[1][4], m[2][4], lum(m[0]), lum(m[1]), lum(m[2]), verdict));
        }
        return s.toString();
    }

    private static double lum(double[] m) { return 0.2126 * m[0] + 0.7152 * m[1] + 0.0722 * m[2]; }

    private static String trim(String s, int n) { return s.length() <= n ? s : s.substring(0, n - 1) + "~"; }

    private static void contactSheet(List<BufferedImage[]> rows, List<String> labels, String name, String[] cols) {
        int cw = 64, rh = 64, lw = 60;
        int perCol = 20, columns = (rows.size() + perCol - 1) / perCol;
        int setW = lw + cols.length * cw + 12;
        BufferedImage img = new BufferedImage(setW * columns, 18 + Math.min(perCol, rows.size()) * rh, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.DARK_GRAY);
        g.fillRect(0, 0, img.getWidth(), img.getHeight());
        g.setColor(Color.WHITE);
        for (int c = 0; c < columns; c++)
            for (int k = 0; k < cols.length; k++) g.drawString(cols[k], c * setW + lw + k * cw + 4, 13);
        for (int i = 0; i < rows.size(); i++) {
            int c = i / perCol, r = i % perCol, x0 = c * setW, y0 = 18 + r * rh;
            g.drawString(labels.get(i), x0 + 4, y0 + rh / 2);
            for (int k = 0; k < cols.length; k++) if (rows.get(i)[k] != null) g.drawImage(rows.get(i)[k], x0 + lw + k * cw, y0, null);
        }
        g.dispose();
        WRITER.submit(() -> { try { ImageIO.write(img, "png", dir.resolve(name + ".png").toFile()); } catch (Exception e) { BetaPT.LOGGER.error("Modtest sheet", e); } });
    }

    // ------------------------------------------------------------------ held items

    private static final List<BufferedImage[]> handRows = new ArrayList<>();
    private static final List<String> handLabels = new ArrayList<>(), handFlags = new ArrayList<>();
    private static final java.util.Map<Integer, BufferedImage> tracedHand = new java.util.HashMap<>();
    private static final java.util.Map<Integer, double[]> tracedHandStats = new java.util.HashMap<>();

    private static void heldItemsStart(Minecraft mc) {
        clearPage(mc);
        holdTime = holdTime - holdTime % 24000 + 6000;
        mc.options.hideHud = false;
        PathTracer.INSTANCE.enabled = true;
        PathTracer.INSTANCE.view = PathTracer.View.VULKAN;
        look(mc, baseX + 5.5, baseY + 1.62, baseZ - 6.5, 0f, 10f);
        mc.player.inventory.main[mc.player.inventory.selectedSlot] = null;
        PathTracer.INSTANCE.handMode = PathTracer.HAND_TRACED;
        steps.addFirst(m -> emptyGridBeta = gridOf(m));
        steps.addFirst(m -> { PathTracer.INSTANCE.handMode = PathTracer.HAND_BETA; wait = SETTLE_HAND; });
        steps.addFirst(m -> emptyGridTraced = gridOf(m));
        wait = SETTLE;
    }

    private static void holdItem(Minecraft mc, int id, int mode) {
        mc.player.inventory.main[mc.player.inventory.selectedSlot] = new ItemStack(id, 1, 0);
        PathTracer.INSTANCE.handMode = mode;
        wait = SETTLE_HAND;
    }

    /** The hand's corner of the screen: bottom right. */
    private static double[] handStats(Minecraft mc, BufferedImage[] into) {
        int w = mc.displayWidth, h = mc.displayHeight;
        int[] px = grab(mc);
        int cx = (int) (w * 0.75), cy = (int) (h * 0.78), r = (int) (h * 0.22);
        if (into != null) into[0] = crop(px, w, h, cx, cy, r);
        double[] s = stats(px, w, h, cx, cy, r);
        if (into != null) { // remember the mean colour per pixel block for a crude difference against the empty hand
            s = java.util.Arrays.copyOf(s, 6 + 64);
            for (int i = 0; i < 64; i++) { int gx = cx - r + (i % 8) * r / 4, gy = cy - r + (i / 8) * r / 4; s[6 + i] = stats(px, w, h, gx + r / 8, gy + r / 8, r / 8)[4]; }
        }
        return s;
    }

    private static double[] emptyGridTraced, emptyGridBeta;

    private static void grabHand(Minecraft mc, int id, boolean traced) {
        BufferedImage[] im = new BufferedImage[1];
        double[] s = handStats(mc, im);
        double diff = 0;
        double[] base = traced ? emptyGridTraced : emptyGridBeta;
        for (int i = 0; i < 64; i++) diff += Math.abs(s[6 + i] - base[i]);
        diff /= 64;
        if (traced) { tracedHand.put(id, im[0]); tracedHandStats.put(id, new double[]{diff}); return; }
        handRows.add(new BufferedImage[]{im[0], tracedHand.get(id)});
        handLabels.add(String.valueOf(id));
        double dt = tracedHandStats.get(id)[0];
        String name = itemName(id);
        if (dt < 2.0 && diff >= 2.0) handFlags.add(id + " " + name + ": Beta draws it, the traced hand shows nothing");
        else if (dt < 2.0 && diff < 2.0) handFlags.add(id + " " + name + ": not visible in either hand mode");
    }

    /** The empty hand's 8 x 8 brightness grid, measured once from the current frame. Not exact (the hand
     *  sways a little), so only "nothing changed at all" counts as missing. */
    private static double[] gridOf(Minecraft mc) {
        int w = mc.displayWidth, h = mc.displayHeight;
        int[] px = grab(mc);
        int cx = (int) (w * 0.75), cy = (int) (h * 0.78), r = (int) (h * 0.22);
        double[] g = new double[64];
        for (int i = 0; i < 64; i++) { int gx = cx - r + (i % 8) * r / 4, gy = cy - r + (i / 8) * r / 4; g[i] = stats(px, w, h, gx + r / 8, gy + r / 8, r / 8)[4]; }
        return g;
    }

    private static String itemName(int id) {
        try { Item it = Item.ITEMS[id]; String n = it.getTranslatedName(); return n == null || n.isEmpty() ? it.getClass().getSimpleName() : n; }
        catch (Throwable t) { return "?"; }
    }

    private static void heldItemsReport(Minecraft mc) {
        mc.player.inventory.main[mc.player.inventory.selectedSlot] = null;
        mc.options.hideHud = true;
        report.append("\nHeld items: ").append(handRows.size()).append(" checked; sheets held-items-N.png (Beta-drawn | traced)\n");
        for (int i = 0; i * 60 < handRows.size(); i++)
            contactSheet(handRows.subList(i * 60, Math.min(handRows.size(), (i + 1) * 60)), handLabels.subList(i * 60, Math.min(handLabels.size(), (i + 1) * 60)),
                    "held-items-" + (i + 1), new String[]{"Beta", "traced"});
        report.append("Flagged (").append(handFlags.size()).append("):\n");
        for (String f : handFlags) report.append("  ").append(f).append('\n');
    }

    // ------------------------------------------------------------------ dimensions (StationAPI)

    private static void dimensionsStart(Minecraft mc) {
        report.append("\nDimensions\n");
        List<Object> dims = new ArrayList<>();
        try {
            Class<?> reg = Class.forName("net.modificationstation.stationapi.api.registry.DimensionRegistry");
            Object inst = reg.getField("INSTANCE").get(null);
            for (Object id : (java.util.Set<?>) reg.getMethod("getIds").invoke(inst)) {
                String s = id.toString();
                if (!s.equals("minecraft:overworld")) dims.add(id);
            }
        } catch (Throwable t) {
            report.append("  couldn't list StationAPI's dimensions: ").append(t).append('\n');
        }
        report.append("  found: ").append(dims).append('\n');
        PathTracer.INSTANCE.view = PathTracer.View.VULKAN;
        holdTime = -1;
        for (Object dim : dims) {
            String n = dim.toString().replace(':', '-');
            steps.add(m -> switchTo(m, dim));
            steps.add(m -> { if (m.world.dimension.id != lastDimId) arrived(m, dim); else report.append("  ").append(dim).append(": didn't switch\n"); });
            threeShots("dim-" + n, List.of(), false);
            steps.add(m -> timing(m, dim + " Vulkan", true));
            steps.add(m -> timing(m, dim + " OpenGL", false));
        }
        if (!dims.isEmpty()) steps.add(m -> switchTo(m, overworldId()));
    }

    private static int lastDimId;

    private static Object overworldId() {
        try {
            Class<?> idc = Class.forName("net.modificationstation.stationapi.api.util.Identifier");
            return idc.getMethod("of", String.class).invoke(null, "minecraft:overworld");
        } catch (Throwable t) { return null; }
    }

    private static void switchTo(Minecraft mc, Object id) {
        if (id == null) return;
        lastDimId = mc.world.dimension.id;
        try {
            Class<?> helper = Class.forName("net.modificationstation.stationapi.api.world.dimension.DimensionHelper");
            java.lang.reflect.Method sw = null;
            for (java.lang.reflect.Method m : helper.getMethods()) if (m.getName().equals("switchDimension") && m.getParameterCount() == 4) sw = m;
            net.minecraft.world.dimension.PortalForcer stay = new net.minecraft.world.dimension.PortalForcer() {
                @Override public void moveToPortal(net.minecraft.world.World w, net.minecraft.entity.Entity e) {} // no portal: stay put
            };
            sw.invoke(null, mc.player, id, 1.0, stay);
        } catch (Throwable t) {
            report.append("  switching to ").append(id).append(" failed: ").append(t.getCause() != null ? t.getCause() : t).append('\n');
            BetaPT.LOGGER.error("Modpack test: dimension switch failed", t);
        }
        wait = BetaPTConfig.modtestQuick ? 10 : 120; // new world: chunks generate, then the tracer reads them
    }

    private static void arrived(Minecraft mc, Object dim) {
        int x = (int) Math.floor(mc.player.x), z = (int) Math.floor(mc.player.z);
        int top = 0;
        // nearest column with ground within 64 blocks (the Aether is mostly sky), spiralling out in steps of 4
        search:
        for (int r = 0; r <= 64; r += 4)
            for (int dx = -r; dx <= r; dx += 4)
                for (int dz = -r; dz <= r; dz += 4) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    for (int y = 127; y > 0; y--) if (mc.world.getBlockId(x + dx, y, z + dz) != 0) { top = y; x += dx; z += dz; break search; }
                }
        int y = Math.max(top, 40) + 12;
        look(mc, x + 0.5, y + 1.62, z + 0.5, 30f, 25f);
        report.append(String.format(Locale.ROOT, "  %s: arrived at %d %d %d (ground at %d)%n", dim, x, y, z, top));
        wait = BetaPTConfig.modtestQuick ? 3 : 60;
    }

    private static final List<Double> times = new ArrayList<>();
    private static long lastFrame;

    private static void timing(Minecraft mc, String what, boolean vk) {
        PathTracer.INSTANCE.enabled = true;
        PathTracer.INSTANCE.hardwareRt = vk;
        PathTracer.INSTANCE.view = vk ? PathTracer.View.VULKAN : PathTracer.View.PATH;
        times.clear();
        lastFrame = 0;
        final long end = System.nanoTime() + (BetaPTConfig.modtestQuick ? 4_000_000_000L : 2_500_000_000L);
        Step sample = new Step() {
            @Override public void run(Minecraft m) {
                long now = System.nanoTime();
                if (lastFrame != 0 && now - end > -2_000_000_000L) times.add((now - lastFrame) / 1e6);
                lastFrame = now;
                if (now < end) { steps.addFirst(this); return; }
                double avg = times.stream().mapToDouble(d -> d).average().orElse(0);
                double worst = times.stream().mapToDouble(d -> d).max().orElse(0);
                report.append(String.format(Locale.ROOT, "  %s: %.2f ms a frame average, %.1f ms worst, over %d frames%n", what, avg, worst, times.size()));
            }
        };
        steps.addFirst(sample);
    }

    // ------------------------------------------------------------------ the end

    private static net.minecraft.item.ItemStack savedHand;
    private static boolean savedHideHud, savedBob, savedHardwareRt;
    private static int savedHandMode, savedDifficulty;

    private static void finish(Minecraft mc) {
        state = State.DONE;
        holdTime = -1;
        PathTracer.INSTANCE.snapExposure = false;
        PathTracer.INSTANCE.enabled = true;
        PathTracer.INSTANCE.hardwareRt = savedHardwareRt;
        PathTracer.INSTANCE.view = PathTracer.View.PATH;
        PathTracer.INSTANCE.handMode = savedHandMode;
        mc.options.hideHud = savedHideHud;
        mc.options.bobView = savedBob;
        mc.options.difficulty = savedDifficulty;
        if (mc.player != null) {
            mc.player.inventory.main[mc.player.inventory.selectedSlot] = savedHand;
            if (mc.world.dimension.id == 0) mc.player.setPositionAndAngles(baseX + 0.5, baseY + 1.62, baseZ - 3.5, 0f, 20f); // on the platform
            ((com.alexmcclellan.betapt.mixin.EntityAccessor) mc.player).betapt$setFallDistance(0f);
        }
        try {
            WRITER.submit(() -> {}).get(60, java.util.concurrent.TimeUnit.SECONDS);
            Files.writeString(dir.resolve("modtest-report.txt"), report.toString());
            BetaPT.LOGGER.info("Modpack test finished: {}", dir.resolve("modtest-report.txt"));
        } catch (Exception e) {
            BetaPT.LOGGER.error("Modpack test report", e);
        }
        if (BetaPTConfig.modtestQuit) mc.scheduleStop();
    }
}
