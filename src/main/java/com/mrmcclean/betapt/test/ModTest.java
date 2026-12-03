package com.mrmcclean.betapt.test;

import com.mrmcclean.betapt.BetaPT;
import com.mrmcclean.betapt.config.BetaPTConfig;
import com.mrmcclean.betapt.render.PathTracer;
import com.mrmcclean.betapt.render.VkBridge;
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
 *  3. lights: every light-giving modded block at night; flagged when the tracer doesn't light the floor.
 *  2. features: the Path Tracer menu (screenshots, buttons overlapping), each preset, F7-F10 key clashes.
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
    private static float holdRain = -1f; // the effects part holds the rain at this (-1 = the weather's own)
    private static int baseX, baseY, baseZ;
    private static final java.util.concurrent.ExecutorService WRITER = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "betapt-modtest-writer");
        t.setDaemon(true);
        return t;
    });

    private interface Step { void run(Minecraft mc); }
    private static int written;

    public static boolean running() { return BetaPTConfig.modtest && (state == State.LOADING || state == State.RUNNING); }

    public static String status() { return "Modpack test running (" + steps.size() + " steps left), hands off"; }

    // ------------------------------------------------------------------ hooks (MinecraftMixin, GameRendererMixin)

    public static void onTick(Minecraft mc) {
        if (!BetaPTConfig.modtest || BetaPTConfig.autotest) return;
        if (state == State.RUNNING && mp && (mc.world == null || mc.currentScreen instanceof net.minecraft.client.gui.screen.DisconnectedScreen)) {
            lostConnection(mc);
            return;
        }
        if (state == State.LOADING && !BetaPTConfig.modtestServer.isEmpty() && mc.currentScreen instanceof net.minecraft.client.gui.screen.DisconnectedScreen) {
            BetaPT.LOGGER.warn("Modpack test: couldn't join {} (the server didn't answer, or dropped the connection while the world loaded)", BetaPTConfig.modtestServer);
            state = State.DONE;
            if (BetaPTConfig.modtestQuit) mc.scheduleStop();
            return;
        }
        if (state == State.WAIT_TITLE && mc.world == null && mc.currentScreen instanceof TitleScreen && !BetaPTConfig.modtestServer.isEmpty()) {
            // the multiplayer test: join the server (you need to be an op there for its commands)
            String[] hp = BetaPTConfig.modtestServer.split(":");
            BetaPT.LOGGER.info("Modpack test: joining {}", BetaPTConfig.modtestServer);
            state = State.LOADING;
            mc.setScreen(new net.minecraft.client.gui.screen.ConnectScreen(mc, hp[0].trim(), hp.length > 1 ? Integer.parseInt(hp[1].trim()) : 25565));
            return;
        }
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
        if (mp) { // the server owns where you are (and moves you): hold only the camera angle
            mc.player.yaw = mc.player.prevYaw = lockYaw;
            mc.player.pitch = mc.player.prevPitch = lockPitch;
            mc.player.velocityX = mc.player.velocityZ = 0;
            return;
        }
        // single player: the test's player can't die (a mob, a fall, lava placed near it); never in multiplayer, whose
        // faction checks need the hits to land
        mc.player.health = Math.max(mc.player.health, 20);
        mc.player.fireTicks = 0;
        mc.player.setPositionAndAngles(lockX, lockY, lockZ, lockYaw, lockPitch);
        mc.player.prevX = mc.player.lastTickX = lockX;
        mc.player.prevY = mc.player.lastTickY = lockY;
        mc.player.prevZ = mc.player.lastTickZ = lockZ;
        mc.player.prevYaw = lockYaw;
        mc.player.prevPitch = lockPitch;
        mc.player.velocityX = mc.player.velocityY = mc.player.velocityZ = 0;
        ((com.mrmcclean.betapt.mixin.EntityAccessor) mc.player).betapt$setFallDistance(0f);
        if (holdTime >= 0 && mc.world != null) mc.world.setTime(holdTime);
        if (holdRain >= 0f && mc.world != null) { mc.world.getProperties().setRaining(holdRain > 0f); mc.world.setRainGradient(holdRain); }
        keepPage(mc);
    }

    /** The blocks placed on the current page, by position; keepPage holds them there. */
    private static final java.util.Map<Long, Integer> layout = new java.util.HashMap<>();
    private static long cell(int x, int y, int z) { return ((long) x & 0xFFFFFF) << 32 | ((long) z & 0xFFFFFF) << 8 | (y & 0xFF); }

    private static boolean fluid(int id) {
        Block b = id > 0 && id < Block.BLOCKS.length ? Block.BLOCKS[id] : null;
        if (b == null) return false;
        try { if (b.material.isFluid()) return true; } catch (Throwable ignored) {}
        String n = b.getClass().getSimpleName();
        return n.contains("Fluid") || n.contains("Liquid");
    }

    /**
     * Fluids on a test page (BuildCraft's oil, fuel and milk, lava) flow while the three shots are taken, so the
     * later shots had oil spilt over the blocks next to them (Vulkan's lights shot showed a torch drowned in oil).
     * Every tick: fluid that has flowed out of its own spot goes, and a placed block a fluid flowed into comes back.
     */
    private static void keepPage(Minecraft mc) {
        if (layout.isEmpty() || mc.world == null || mc.world.dimension.id != 0) return;
        for (int x = baseX - 1; x < baseX + PER_PAGE_X * SPACING + 1; x++)
            for (int z = baseZ - 1; z < baseZ + PER_PAGE_Z * SPACING + 1; z++)
                for (int y = baseY; y < baseY + 2; y++) {
                    int now = mc.world.getBlockId(x, y, z);
                    Integer want = layout.get(cell(x, y, z));
                    if (want == null) { if (now != 0 && fluid(now)) mc.world.setBlock(x, y, z, 0); }
                    else if (now != want && fluid(now)) mc.world.setBlock(x, y, z, want, 0); // only where a fluid took its place
                }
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
        if (!mp) { keepAlive(mc); holdMobs(); }
        if (wait > 0) { wait--; return; }
        Step s = steps.poll();
        if (s == null) { finish(mc); return; }
        try {
            s.run(mc);
        } catch (Throwable t) {
            BetaPT.LOGGER.error("Modpack test step failed", t);
            report.append("Step failed: ").append(t).append('\n');
        }
        if (report.length() != written) { // keep the report on disk as it grows (a crash or a kill still leaves it)
            written = report.length();
            String text = report.toString();
            WRITER.submit(() -> { try { Files.writeString(dir.resolve("modtest-report.txt"), text); } catch (Exception ignored) {} });
        }
    }

    // ------------------------------------------------------------------ setup

    private static void start(Minecraft mc) {
        state = State.RUNNING;
        com.mrmcclean.betapt.bots.TestQuiet.mute(mc.options); // muted while it runs, put back at the end
        handOverReported = false;
        testStart = System.nanoTime();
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
        startPos = new double[]{mc.player.x, mc.player.y, mc.player.z, mc.player.yaw, mc.player.pitch};
        startDim = mc.world.dimension.id;
        startDimId = currentDimId(mc);
        startTime = mc.world.getTime();
        savedHideHud = mc.options.hideHud;
        savedBob = mc.options.bobView;
        savedHand = mc.player.inventory.main[mc.player.inventory.selectedSlot];
        savedSlot = mc.player.inventory.selectedSlot;
        savedHandMode = PathTracer.INSTANCE.handMode;
        savedHardwareRt = PathTracer.INSTANCE.hardwareRt;
        savedFastLeaves = PathTracer.INSTANCE.fastLeaves;
        mc.options.bobView = false;
        mc.options.hideHud = true;
        savedDifficulty = mc.options.difficulty;
        mc.options.difficulty = 0;
        mc.world.difficulty = 0;
        baseX = (int) Math.floor(mc.player.x) - 6;
        baseZ = (int) Math.floor(mc.player.z) + 4;
        baseY = 100;
        holdTime = mc.world.getTime() - mc.world.getTime() % 24000 + 6000; // noon
        mp = mc.world.isRemote;
        if (mp) { holdTime = -1; mc.options.difficulty = savedDifficulty; mpStart(mc); return; }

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
        List<String> wants = new ArrayList<>(); // modtest.only=...,match=pipe,match=lamp: only blocks whose class name has one of those in it
        for (String tok : BetaPTConfig.modtestOnly.split("[,; ]+")) if (tok.startsWith("match=")) wants.add(tok.substring(6));
        if (!wants.isEmpty())
            blocks.removeIf(id -> wants.stream().noneMatch(w -> Block.BLOCKS[id].getClass().getSimpleName().toLowerCase(Locale.ROOT).contains(w)));
        if (BetaPTConfig.modtestQuick) { // smoke test on a slow machine: a little of everything
            SETTLE = 2; SETTLE_HAND = 1;
            blocks = new ArrayList<>(blocks.subList(0, Math.min(blocks.size(), PER_PAGE_X * PER_PAGE_Z)));
            lights = new ArrayList<>(lights.subList(0, Math.min(lights.size(), 4)));
            report.append("QUICK RUN (modtest.quick): one page, 4 lights, short waits\n");
        }
        report.append("Per-dimension settings self-test: ").append(com.mrmcclean.betapt.config.PtSettings.selfTest()).append('\n');
        report.append(String.format("Modded blocks: %d (%d with IDs above 255), light-giving %d, modded items %d%n",
                blocks.size(), beyond, lights.size(), items.size()));
        BetaPT.LOGGER.info("Modpack test: {} blocks, {} lights, {} items", blocks.size(), lights.size(), items.size());

        // a test world saved in another dimension (the last run ended in the Twilight Forest) ran every part there:
        // the gallery, lights and effects belong in the overworld, so go there first and call that home
        if (mc.world.dimension.id != 0 && overworldId() != null) {
            report.append("Started in dimension ").append(mc.world.dimension.id).append(": moving to the overworld first\n");
            startDimId = overworldId();
            steps.add(m -> switchTo(m, overworldId()));
            steps.add(m -> steps.addFirst(this_wait()));
            steps.add(m -> {
                // stand on the ground there (the overworld timing looks from here)
                int gx = (int) Math.floor(m.player.x), gz = (int) Math.floor(m.player.z), gy = 126;
                while (gy > 1 && m.world.getBlockId(gx, gy, gz) == 0) gy--;
                startPos = new double[]{m.player.x, gy + 1 + 1.62, m.player.z, m.player.yaw, 8f};
                look(m, startPos[0], startPos[1], startPos[2], (float) startPos[3], 8f);
                wait = 40;
            });
        }
        steps.add(m -> partStart = System.nanoTime());
        // the overworld where you are: how fast your normal view runs (Leaves: Fancy), both tracers
        if (part("overworld")) {
            steps.add(m -> {
                report.append("\nOverworld (your spot, your settings, Leaves: Fancy)\n");
                PathTracer t = PathTracer.INSTANCE; // what the timings ran with, so runs can be compared
                report.append(String.format(Locale.ROOT, "  settings: render scale %.0f%%%s, bounces %d, reflections %d, effects %d, Look %.0f%%, hand %s%n",
                        t.renderScale * 100, t.upscaler == PathTracer.UPSCALER_OFF ? " (not used: Upscaler off renders every pixel)" : "",
                        t.bounces, t.reflections, t.effects(), t.realism * 100,
                        t.handMode == PathTracer.HAND_TRACED ? "traced (collision " + (t.handCollide ? "on" : "off") + ")" : "Beta"));
            });
            steps.add(m -> { look(m, startPos[0], startPos[1], startPos[2], (float) startPos[3], 8f); wait = 10; }); // level, where you stood
            steps.add(m -> { PathTracer.INSTANCE.fastLeaves = false; timing(m, "overworld Vulkan", true, false, "overworld-vk", true); });
            steps.add(m -> timing(m, "overworld OpenGL", false, false, "overworld-gl", false));
            // how the two tracers hand the picture over: GPU semaphores (normal) against the CPU waiting, to see what
            // the hand-off costs on this PC; and how the Vulkan chunk memory is doing
            steps.add(m -> {
                String info = VkBridge.liveInfo;
                java.util.regex.Matcher sm = java.util.regex.Pattern.compile("sync=([^,}]*)").matcher(info), cm = java.util.regex.Pattern.compile("chunkMemory=([^,}]*)").matcher(info);
                if (sm.find()) report.append("  Vulkan hand-off: ").append(sm.group(1)).append(cm.find() ? "; chunk memory " + cm.group(1) : "").append('\n');
                if (!PathTracer.INSTANCE.vkActive && VkBridge.failed()) return;
                System.setProperty("betapt.vk.cpuSync", "true");
                VkBridge.reopen();
            });
            steps.add(m -> { if (System.getProperty("betapt.vk.cpuSync") != null) timing(m, "overworld Vulkan, CPU hand-off (compare)", true, false, null, false); });
            steps.add(m -> { if (System.clearProperty("betapt.vk.cpuSync") != null) VkBridge.reopen(); });
            steps.add(m -> { PathTracer.INSTANCE.fastLeaves = savedFastLeaves; mark("overworld"); });
        }
        steps.add(m -> clearArea(m, 0));
        if (!part("gallery")) { blocks.clear(); report.append("modtest.only=").append(BetaPTConfig.modtestOnly).append('\n'); }
        if (!part("lights")) lights.clear();
        if ((part("gallery") && !BetaPTConfig.modtestOnly.contains("match=")) || part("parity")) { // match=: just those blocks
        // page 0: Beta's own blocks, as a reference (they should match between the renderers)
        final List<Integer> reference = List.of(1, 2, 3, 4, 5, 12, 13, 17, 18, 20, 24, 35, 41, 42, 45, 47, 48, 49, 57, 79, 80, 82, 87, 89);
        steps.add(m -> placePage(m, reference));
        threeShots("gallery-0-vanilla", reference, false);
        if (part("parity")) steps.add(ModTest::parityStart); // the Path Tracer menu, presets and keys, with the reference blocks in view
        }
        for (int p = 0; p * PER_PAGE_X * PER_PAGE_Z < blocks.size(); p++) {
            List<Integer> page = blocks.subList(p * PER_PAGE_X * PER_PAGE_Z, Math.min(blocks.size(), (p + 1) * PER_PAGE_X * PER_PAGE_Z));
            final int pageNo = p + 1;
            final List<Integer> ids = new ArrayList<>(page);
            steps.add(m -> placePage(m, ids));
            threeShots("gallery-" + pageNo, ids, false);
        }
        if (!blocks.isEmpty()) steps.add(m -> report.append(galleryReport()));
        steps.add(m -> mark("gallery and menus"));
        if (!lights.isEmpty()) {
            final List<Integer> lightIds = lights;
            steps.add(m -> placeLights(m, lightIds));
            threeShots("lights-night", lightIds, true);
            steps.add(m -> report.append(lightsReport()));
            steps.add(m -> mark("lights"));
        }
        if (part("effects")) steps.add(m -> inline(m, ModTest::effectsStart)); // Path Tracer > Effects...
        if (part("effects")) steps.add(m -> mark("effects"));
        if (part("hand")) steps.add(m -> inline(m, ModTest::handStart)); // the traced hand against a wall, collision off and on
        if (part("skin")) steps.add(m -> inline(m, ModTest::skinStart)); // a 64 x 64 player skin, Beta's renderer and traced
        if (part("skin")) steps.add(m -> mark("skin"));
        if (part("hand")) steps.add(m -> mark("hand"));
        if (part("machines")) steps.add(m -> inline(m, ModTest::machinesStart)); // machine light: IC2, BuildCraft engines and lava
        if (part("machines")) steps.add(m -> mark("machine light"));
        if (part("crack")) steps.add(m -> inline(m, ModTest::crackStart)); // the crack on a block being broken (IndustrialCraft's copper ore)
        if (part("crack")) steps.add(m -> mark("crack"));
        if (part("mobs")) steps.add(m -> inline(m, ModTest::mobsStart)); // the mods' creatures, traced
        if (part("mobs")) steps.add(m -> mark("mobs"));
        if (part("interop")) steps.add(m -> report.append(ModInterop.report(m))); // do the mods get in each other's way?
        if (part("interop")) steps.add(m -> mark("mod checks"));
        if (part("interop") && RecipeViewerCheck.present()) steps.add(m -> inline(m, ModTest::recipeViewerStart)); // the recipe viewer's pages
        if (part("interop") && RecipeViewerCheck.present()) steps.add(m -> mark("recipe viewer"));
        if (part("dims")) steps.add(m -> inline(m, ModTest::dimensionsStart));
    }

    /**
     * Runs a part's starter so the steps it adds happen next, before the rest of the queue (otherwise the mobs
     * ran after the dimensions had started, and their time was put down to the first dimension).
     */
    private static void inline(Minecraft mc, Step starter) {
        ArrayDeque<Step> rest = new ArrayDeque<>(steps);
        steps.clear();
        starter.run(mc);
        steps.addAll(rest);
    }

    /** How long each part took, for the end of the report (so a slow part shows). */
    private static long partStart, testStart;
    private static final StringBuilder partTimes = new StringBuilder();
    private static void mark(String what) {
        long now = System.nanoTime();
        partTimes.append(String.format(Locale.ROOT, "  %-28s %5.0f s%n", what, (now - partStart) / 1e9));
        partStart = now;
    }

    /** modtest.only can name dimensions too, e.g. "dims,dim=twilight": only those whose id contains the text. */
    private static boolean dimWanted(String id) {
        boolean any = false;
        for (String s : BetaPTConfig.modtestOnly.split("[,; ]+"))
            if (s.startsWith("dim=")) { any = true; if (id.toLowerCase(Locale.ROOT).contains(s.substring(4))) return true; }
        return !any;
    }

    /** True if this part of the test runs (modtest.only lists the parts; empty = all). */
    private static boolean part(String name) {
        String only = BetaPTConfig.modtestOnly;
        if (only.isEmpty()) return true;
        for (String s : only.split("[,; ]+")) if (s.equals(name)) return true;
        return false;
    }

    /** Beta's renderer, then the OpenGL tracer, then Vulkan: same view, each settled before the shot. */
    private static boolean handOverReported;

    private static void threeShots(String name, List<Integer> ids, boolean lightsTest) {
        steps.add(m -> {
            if (!handOverReported) { // the first time the tracer turns off (like F6) after a stretch of tracing
                handOverReported = true;
                int left = 0, inView = 0, near = 0;
                try {
                    for (Object o : new ArrayList<>(((com.mrmcclean.betapt.mixin.WorldRendererAccessor) m.worldRenderer).betapt$getDirtyChunks())) {
                        left++;
                        if (o instanceof net.minecraft.client.render.chunk.ChunkBuilder c && c.inFrustum) {
                            inView++;
                            double dx = c.x + 8 - m.player.x, dy = c.y + 8 - m.player.y, dz = c.z + 8 - m.player.z;
                            if (dx * dx + dy * dy + dz * dz < 64 * 64) near++;
                        }
                    }
                } catch (Throwable ignored) {}
                // Beta builds about three sections a frame itself, nearest first, and only ones in view (or within 16
                // blocks): after a teleport the far ones take a while either way. What shows at once is the near ones.
                report.append(String.format(Locale.ROOT, "  F6 hand-over: Beta had %d chunk sections in view within 64 blocks left to build when the tracer turned off (%d in view, %d in all; built in spare time while tracing)%n",
                        near, inView, left));
            }
            PathTracer.INSTANCE.enabled = false;
            wait = BetaPTConfig.modtestQuick ? 4 : 30;
        }); // a few ticks: block entities (engines) settle their facing first
        steps.add(new Step() { // and until Beta has rebuilt the changed chunks: in a quick run its shot showed the page before
            int frames;
            @Override public void run(Minecraft m) {
                if (ids.isEmpty()) return; // not a gallery page (dimension and scene shots): nothing was placed
                java.util.List<?> dirty = null;
                try { dirty = ((com.mrmcclean.betapt.mixin.WorldRendererAccessor) m.worldRenderer).betapt$getDirtyChunks(); } catch (Throwable ignored) {}
                int near = 0; // only the sections around the page matter (far ones can take a long time on a slow PC)
                if (dirty != null) for (Object o : new ArrayList<>(dirty))
                    if (o instanceof net.minecraft.client.render.chunk.ChunkBuilder c
                            && c.y <= baseY && baseY < c.y + 16 // the sections holding the page's row (in view, so Beta does rebuild them)
                            && c.x + 16 > baseX - 1 && c.x <= baseX + PER_PAGE_X * SPACING && c.z + 16 > baseZ - 1 && c.z <= baseZ + PER_PAGE_Z * SPACING) near++;
                if (near > 0 && frames++ < 240) { steps.addFirst(this); return; }
                if (near > 0) report.append("  (Beta was still rebuilding ").append(near).append(" chunk sections by the page at the ").append(name).append(" shot)\n");
            }
        });
        steps.add(m -> { gone(m, ids); shot(m, name + "-beta", ids, 0, lightsTest); });
        steps.add(m -> { PathTracer.INSTANCE.enabled = true; PathTracer.INSTANCE.hardwareRt = false; PathTracer.INSTANCE.view = PathTracer.View.PATH; wait = SETTLE; });
        steps.add(m -> { gone(m, ids); shot(m, name + "-gl", ids, 1, lightsTest); });
        steps.add(m -> { PathTracer.INSTANCE.view = PathTracer.View.VULKAN; wait = SETTLE + (BetaPTConfig.modtestQuick ? 0 : 8); });
        steps.add(m -> { gone(m, ids); shot(m, name + (PathTracer.INSTANCE.vkActive ? "-vk" : "-vk-unavailable"), ids, 2, lightsTest); });
        if (lightsTest || !name.startsWith("gallery")) return;
        // the same blocks with a torch beside each: lit by block light, nothing may go dark (a see-through block's
        // surface lit by a torch once turned black)
        final List<long[]> torches = new ArrayList<>();
        steps.add(m -> {
            for (int i = 0; i < ids.size(); i++) {
                int x = baseX + (i % PER_PAGE_X) * SPACING + 1, z = baseZ + (i / PER_PAGE_X) * SPACING;
                if (m.world.getBlockId(x, baseY, z) == 0) { m.world.setBlock(x, baseY, z, 50, 5); layout.put(cell(x, baseY, z), 50); torches.add(new long[]{x, z}); }
            }
            PathTracer.INSTANCE.hardwareRt = false; PathTracer.INSTANCE.view = PathTracer.View.PATH; wait = SETTLE + 4;
        });
        steps.add(m -> { shotKey = "T"; shot(m, name + "-torches-gl", ids, 1, false); shotKey = null; });
        steps.add(m -> { PathTracer.INSTANCE.view = PathTracer.View.VULKAN; wait = SETTLE + (BetaPTConfig.modtestQuick ? 0 : 8); });
        steps.add(m -> {
            if (PathTracer.INSTANCE.vkActive) { shotKey = "T"; shot(m, name + "-torches-vk", ids, 2, false); shotKey = null; }
            for (long[] t : torches) { m.world.setBlock((int) t[0], baseY, (int) t[1], 0); layout.remove(cell((int) t[0], baseY, (int) t[1])); }
            m.particleManager.setWorld(m.world); // the torches' flames and smoke, so they don't drift into the next page's shots
        });
    }

    /** When set, shot() files its measurements under this key prefix ("T": the torch-lit gallery shots). */
    private static String shotKey;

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
        layout.clear();
        for (int x = baseX - 1; x < baseX + PER_PAGE_X * SPACING + 1; x++)
            for (int z = baseZ - 1; z < baseZ + PER_PAGE_Z * SPACING + 1; z++)
                for (int y = baseY; y < baseY + 3; y++) if (mc.world.getBlockId(x, y, z) != 0) mc.world.setBlock(x, y, z, 0);
        for (Object o : new ArrayList<>(mc.world.entities))
            if ((o instanceof net.minecraft.entity.ItemEntity || (o instanceof net.minecraft.entity.LivingEntity && o != mc.player))
                    && Math.abs(((net.minecraft.entity.Entity) o).x - baseX) < 40 && Math.abs(((net.minecraft.entity.Entity) o).z - baseZ) < 40)
                ((net.minecraft.entity.Entity) o).markDead(); // dropped items, and creatures wandering onto the page (an Aether Mimic did)
    }

    private static final List<String> placeProblems = new ArrayList<>();
    /** Blocks that broke on their own during their page's shots (a Reactor Chamber away from a reactor): not compared. */
    private static final java.util.Set<Integer> vanished = new java.util.HashSet<>();

    private static void gone(Minecraft mc, List<Integer> ids) {
        if (layout.isEmpty() || mc.world == null) return;
        for (int i = 0; i < ids.size(); i++) {
            int id = ids.get(i), x = baseX + (i % PER_PAGE_X) * SPACING, z = baseZ + (i / PER_PAGE_X) * SPACING;
            if (layout.get(cell(x, baseY, z)) == null || mc.world.getBlockId(x, baseY, z) == id || !vanished.add(id)) continue;
            placeProblems.add(id + " " + name(id) + ": broke on its own during the shots (it needs something next to it)");
        }
    }

    private static void placePage(Minecraft mc, List<Integer> ids) {
        clearPage(mc);
        for (int i = 0; i < ids.size(); i++) {
            int id = ids.get(i), x = baseX + (i % PER_PAGE_X) * SPACING, z = baseZ + (i / PER_PAGE_X) * SPACING;
            try {
                mc.world.setBlock(x, baseY, z, id, 0);
                layout.put(cell(x, baseY, z), id);
                if (mc.world.getBlockId(x, baseY, z) != id) { placeProblems.add(id + " " + name(id) + ": doesn't stay placed"); vanished.add(id); }
            } catch (Throwable t) {
                placeProblems.add(id + " " + name(id) + ": placing it threw " + t);
            }
        }
        // betapt.modtestTorches: torches between the blocks, to see them lit by block light too
        if (Boolean.getBoolean("betapt.modtestTorches"))
            for (int i = 0; i < ids.size(); i++) {
                int x = baseX + (i % PER_PAGE_X) * SPACING + 1, z = baseZ + (i / PER_PAGE_X) * SPACING;
                if (mc.world.getBlockId(x, baseY, z) == 0) { mc.world.setBlock(x, baseY, z, 50, 5); layout.put(cell(x, baseY, z), 50); }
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
            try { mc.world.setBlock(x, baseY, z, ids.get(i), 0); layout.put(cell(x, baseY, z), ids.get(i)); } catch (Throwable ignored) {}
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

    /** World point to window pixel (x right, y down) for the locked camera, or null when behind it.
     *  Built from the pose the test sets (Beta: 70 degrees vertical field of view, no view bobbing). */
    private static int[] project(Minecraft mc, double wx, double wy, double wz) {
        double yaw = Math.toRadians(lockYaw), pitch = Math.toRadians(lockPitch);
        double fx = -Math.sin(yaw) * Math.cos(pitch), fy = -Math.sin(pitch), fz = Math.cos(yaw) * Math.cos(pitch);
        double rx = -Math.cos(yaw), rz = -Math.sin(yaw);                 // right: forward x up, flattened
        double ux = -rz * fy, uy = rz * fx - rx * fz, uz = rx * fy;      // up = right x forward
        double dx = wx - lockX, dy = wy - lockY, dz = wz - lockZ;
        double depth = dx * fx + dy * fy + dz * fz;
        if (depth < 0.05) return null;
        double t = Math.tan(Math.toRadians(35)), aspect = (double) mc.displayWidth / mc.displayHeight;
        double sx = (dx * rx + dz * rz) / (depth * t * aspect), sy = (dx * ux + dy * uy + dz * uz) / (depth * t);
        return new int[]{(int) ((sx * 0.5 + 0.5) * mc.displayWidth), (int) ((0.5 - sy * 0.5) * mc.displayHeight)};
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
            String key = (shotKey != null ? shotKey : lightsTest ? "L" : "B") + id;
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
        // how far Beta's own blocks differ (lighting tints the colour a little): the bar for the modded ones
        List<Double> ref = new ArrayList<>();
        for (var e : measured.entrySet()) {
            if (!e.getKey().startsWith("B")) continue;
            int id = Integer.parseInt(e.getKey().substring(1));
            if (id < VANILLA_BLOCKS) { double[][] m = e.getValue(); ref.add(Math.max(chromaDistance(m[0], m[1]), chromaDistance(m[0], m[2]))); }
        }
        java.util.Collections.sort(ref);
        double bar = Math.max(0.10, ref.isEmpty() ? 0.10 : ref.get((int) (ref.size() * 0.9) - (ref.size() >= 10 ? 1 : 0)) * 1.5);
        s.append(String.format(Locale.ROOT, "  flagged when the colour differs by more than %.3f (1.5 x what 90%% of Beta's own blocks stay under)%n", bar));
        List<String> flagged = new ArrayList<>();
        List<BufferedImage[]> sheet = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        for (var e : measured.entrySet()) {
            if (!e.getKey().startsWith("B")) continue;
            int id = Integer.parseInt(e.getKey().substring(1));
            if (vanished.contains(id)) continue;
            double[][] m = e.getValue();
            double dGl = chromaDistance(m[0], m[1]), dVk = chromaDistance(m[0], m[2]);
            // colour with brightness divided out means little on a nearly black block (BuildCraft's void pipes and
            // tables): a few levels of grey swing it a lot. Below brightness 60 it counts for less, down to none at 0
            double dark = Math.min(1.0, m[0][4] / 60.0);
            dGl *= dark; dVk *= dark;
            boolean flatGl = m[0][3] > 12 && m[1][3] < m[0][3] * 0.25, flatVk = m[0][3] > 12 && m[2][3] < m[0][3] * 0.25;
            String verdict = id < VANILLA_BLOCKS ? "" : (dGl > bar || flatGl ? "GL looks wrong " : "") + (dVk > bar || flatVk ? "VK looks wrong" : "");
            double[][] lit = measured.get("T" + id); // with a torch beside it: darker than without means a bug
            if (lit != null) {
                boolean darkGl = m[1][4] > 30 && lit[1][4] < m[1][4] * 0.6, darkVk = m[2][4] > 30 && lit[2][4] > 0 && lit[2][4] < m[2][4] * 0.6;
                if (darkGl || darkVk) verdict = (verdict + " goes dark beside a torch (" + (darkGl ? "GL" : "") + (darkGl && darkVk ? ", " : "") + (darkVk ? "VK" : "") + ")").trim();
            }
            // a see-through block that gives off light (a portal, glowing glass) shines with its own light in the
            // tracer and Beta draws it unlit: a different colour is expected there, not a fault
            if (!verdict.isEmpty() && glowsThrough(id)) {
                s.append(String.format(Locale.ROOT, "  %4d %-45s colour diff GL %.3f VK %.3f  detail Beta %.0f GL %.0f VK %.0f  glows in the tracer (expected)%n",
                        id, trim(name(id), 45), dGl, dVk, m[0][3], m[1][3], m[2][3]));
                continue;
            }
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

    /** A light-giving block that isn't opaque (see glowsThrough in galleryReport). */
    private static boolean glowsThrough(int id) {
        try {
            int[] lum = com.mrmcclean.betapt.render.VkBridge.blockLum();
            boolean light = id < lum.length && (lum[id] & 15) > 0;
            boolean opaque = id < Block.BLOCKS_OPAQUE.length && Block.BLOCKS_OPAQUE[id];
            return light && !opaque;
        } catch (Throwable t) {
            return false;
        }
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


    // ------------------------------------------------------------------ the same features as the vanilla mod

    private static String hudShot;

    /** After the HUD and any open screen are drawn: for the menu screenshots. */
    public static void afterHud(Minecraft mc) {
        if (hudShot == null || state != State.RUNNING) return;
        int w = mc.displayWidth, h = mc.displayHeight;
        save(grab(mc), w, h, hudShot);
        report.append("  Screenshot: ").append(hudShot).append(".png\n");
        if (mc.currentScreen != null) listButtons(mc.currentScreen);
        hudShot = null;
    }

    /**
     * The recipe viewer: its pages and counts, then pictures of the inventory with the item list beside it and of
     * the pages the pack adds (IndustrialCraft's and the Aether's machines) plus crafting, to see they draw.
     */
    private static void recipeViewerStart(Minecraft mc) {
        report.append(RecipeViewerCheck.report());
        List<String[]> pages = new ArrayList<>();
        for (String[] p : RecipeViewerCheck.pages)
            if (p[0].startsWith("eebalance.") || !BetaPTConfig.modtestQuick && (p[0].equals("minecraft.crafting") || p[0].startsWith("buildcraft"))) pages.add(p);
        List<Step> s = new ArrayList<>();
        s.add(m -> { m.setScreen(new net.minecraft.client.gui.screen.ingame.InventoryScreen(m.player)); wait = 6; });
        s.add(m -> { hudShot = "recipes-inventory"; wait = 2; });
        for (String[] p : pages) {
            s.add(m -> {
                try { RecipeViewerCheck.show(p[0]); } catch (Throwable t) { report.append("  couldn't open the ").append(p[1]).append(" page: ").append(t).append('\n'); }
                wait = 4;
            });
            s.add(m -> { hudShot = "recipes-" + p[0].replaceAll("[^a-z0-9]+", "-"); wait = 2; });
        }
        s.add(m -> { RecipeViewerCheck.close(); m.setScreen(null); wait = 2; });
        // the "+" button and Ctrl auto-craft: a crafting table from planks in your inventory's 2x2 grid, a stone
        // pickaxe refused there (it's 3x3), then made at a crafting table
        final ItemStack[] saved = new ItemStack[36];
        final int[] macerator = {0, 0};
        final int[] table = new int[3]; // next to you: the crafting table's screen closes when you're more than 8 blocks away
        s.add(m -> {
            report.append("  screens with a + button: ").append(RecipeViewerCheck.transferTable()).append('\n');
            look(m, baseX + 0.5, baseY + 1.62, baseZ + 0.5, 0f, 30f); // on the test platform, by the crafting table to come
            for (int i = 0; i < 36; i++) { saved[i] = m.player.inventory.main[i]; m.player.inventory.main[i] = null; }
            m.player.inventory.main[9] = new ItemStack(5, 4, 0);   // planks
            m.player.inventory.main[10] = new ItemStack(4, 3, 0);  // cobblestone
            m.player.inventory.main[11] = new ItemStack(280, 2, 0); // sticks
            m.setScreen(new net.minecraft.client.gui.screen.ingame.InventoryScreen(m.player));
            wait = 6;
        });
        s.add(m -> {
            String why = RecipeViewerCheck.plus(m, 58, true);
            report.append("  inventory, crafting table (2x2), + with Ctrl: ").append(why == null ? "moved" : why);
            wait = 15;
        });
        s.add(m -> {
            int got = RecipeViewerCheck.count(m, 58), planks = RecipeViewerCheck.count(m, 5);
            report.append(got == 1 && planks == 0 ? ", crafted into the inventory\n" : ", PROBLEM: " + got + " crafting table(s), " + planks + " planks left\n");
            String why = RecipeViewerCheck.plus(m, 274, false);
            report.append("  inventory, stone pickaxe (3x3): ").append(why == null ? "PROBLEM: moved onto the 2x2 grid" : "refused, as it should be").append('\n');
            m.setScreen(null);
            table[0] = baseX; table[1] = baseY; table[2] = baseZ + 2;
            fxSet(m, table[0], table[1], table[2], 58, 0);
            wait = 4;
        });
        s.add(m -> { m.player.openCraftingScreen(table[0], table[1], table[2]); wait = 6; });
        s.add(m -> {
            String why = RecipeViewerCheck.plus(m, 274, true);
            report.append("  crafting table, stone pickaxe, + with Ctrl: ").append(why == null ? "moved" : why);

            wait = 15;
        });
        s.add(m -> {
            int got = RecipeViewerCheck.count(m, 274);
            StringBuilder grid = new StringBuilder();
            if (got != 1 && m.currentScreen instanceof net.minecraft.client.gui.screen.ingame.HandledScreen hs)
                for (int i = 0; i < 10; i++) { ItemStack st = hs.handler.getSlot(i).getStack(); grid.append(st == null ? "-" : st.itemId + "x" + st.count).append(' '); }
            report.append(got == 1 ? ", crafted into the inventory\n" : ", PROBLEM: " + got + " pickaxe(s) in the inventory (screen " + (m.currentScreen == null ? "none" : m.currentScreen.getClass().getSimpleName()) + ", slots 0-9: " + grid + ")\n");
            m.setScreen(null);
            // IndustrialCraft's Macerator: its "+" puts iron ore in the input slot; the Extractor's recipes get none there
            int[] mac = macerator(m, table[0] + 2, table[1], table[2]);
            if (mac != null) {
                m.player.inventory.main[12] = new ItemStack(15, 2, 0);  // iron ore and iron ingots: both macerate into iron dust
                m.player.inventory.main[13] = new ItemStack(265, 2, 0);
                net.minecraft.block.Block.BLOCKS[mac[0]].onUse(m.world, table[0] + 2, table[1], table[2], m.player);
                macerator[0] = mac[2]; macerator[1] = mac[3];
            }
            wait = 6;
        });
        s.add(m -> {
            if (macerator[0] <= 0) { report.append("  Macerator: not in this pack\n"); return; }
            String why = RecipeViewerCheck.plus(m, macerator[0], macerator[1], false, "eebalance.ic2.macerator");
            ItemStack in = m.currentScreen instanceof net.minecraft.client.gui.screen.ingame.HandledScreen hs ? hs.handler.getSlot(0).getStack() : null;
            report.append("  Macerator screen (").append(m.currentScreen == null ? "didn't open" : m.currentScreen.getClass().getSimpleName()).append("), a recipe for iron dust: ")
                    .append(why == null && in != null && (in.itemId == 15 || in.itemId == 265) ? "moved into the input slot" : "PROBLEM: " + (why != null ? why : "input slot holds " + (in == null ? "nothing" : in.itemId + "")));
            String ext = RecipeViewerCheck.plus(m, extractorOutput(), -1, false, "eebalance.ic2.extractor");
            report.append("; an Extractor recipe there: ").append(ext == null ? "PROBLEM: moved (wrong machine)" : ext.startsWith("the + button refused") ? "refused, as it should be" : "PROBLEM: " + ext).append('\n');
            wait = 2;
        });
        // a BuildCraft Quarry from raw materials, at the crafting table: its gears (diamond from gold from iron from
        // stone from wooden), the sticks and the diamond pickaxe are all made first (Ctrl-click with parts missing)
        final int[] quarry = {0, 0};
        s.add(m -> {
            m.setScreen(null);
            for (int i = 0; i < 36; i++) m.player.inventory.main[i] = null;
            for (net.minecraft.item.Item it : net.minecraft.item.Item.ITEMS)
                if (it != null && it.getTranslationKey() != null && it.getTranslationKey().toLowerCase(Locale.ROOT).endsWith("quarry")) quarry[0] = it.id;
            // exactly enough: its 7 gears (3 iron, 2 gold, 2 diamond) are each built up from a stone gear, so 7 wooden
            // gears (28 sticks), 28 cobblestone, 28 iron, 16 gold; 8 + 3 diamonds with the pickaxe and its 2 sticks
            int[][] give = {{17, 4}, {4, 28}, {265, 28}, {266, 16}, {264, 11}, {331, 1}}; // logs, cobblestone, iron, gold, diamonds, redstone
            for (int i = 0; i < give.length; i++) m.player.inventory.main[9 + i] = new ItemStack(give[i][0], give[i][1], 0);
            m.player.openCraftingScreen(table[0], table[1], table[2]);
            wait = 6;
        });
        s.add(m -> {
            if (quarry[0] == 0) { report.append("  Quarry: not in this pack\n"); return; }
            Object w = RecipeViewerCheck.craftingRecipeFor(quarry[0]);
            quarry[1] = w == null ? -2 : RecipeViewerCheck.craftWithParts(m, w, true);
            StringBuilder dbg = new StringBuilder();
            for (net.minecraft.item.Item it : net.minecraft.item.Item.ITEMS) {
                if (it == null || it.getTranslationKey() == null) continue;
                String k = it.getTranslationKey().toLowerCase(Locale.ROOT);
                if (k.endsWith("gear") || it.id == 280 || it.id == 278 || it.id == 5) {
                    Object rw = RecipeViewerCheck.craftingRecipeFor(it.id);
                    dbg.append(k).append('=').append(rw == null ? "norecipe" : RecipeViewerCheck.craftWithParts(m, rw, false) + "/" + rw.getClass().getSimpleName()).append(' ');
                }
            }
            report.append("  [debug plans: ").append(dbg).append("]\n");
            report.append("  crafting table, BuildCraft Quarry from logs, cobblestone, iron, gold, diamonds and redstone: ")
                    .append(quarry[1] > 0 ? quarry[1] + " crafts planned" : quarry[1] == -2 ? "PROBLEM: no recipe found" : "PROBLEM: no plan (" + planFailure() + ")");
            wait = 300; // one craft a tick at best (41 of them); a slow frame rate stretches it (the Vulkan check ran out at 60)
        });
        s.add(m -> {
            if (quarry[0] == 0) return;
            int got = RecipeViewerCheck.count(m, quarry[0]);
            StringBuilder left = new StringBuilder();
            for (ItemStack st : m.player.inventory.main) if (st != null && st.itemId != quarry[0]) left.append(st.itemId).append('x').append(st.count).append(' ');
            report.append(got == 1 ? ", made" : ", PROBLEM: " + got + " quarries").append(" (left over: ").append(left.length() == 0 ? "nothing" : left.toString().trim()).append(")\n");
        });
        s.add(m -> {
            m.setScreen(null);
            for (int i = 0; i < 36; i++) m.player.inventory.main[i] = saved[i];
            for (int i = fxUndo.size() - 1; i >= 0; i--) { int[] u = fxUndo.get(i); m.world.setBlock(u[0], u[1], u[2], u[3], u[4]); }
            fxUndo.clear();
            wait = 2;
        });
        for (int i = s.size() - 1; i >= 0; i--) steps.addFirst(s.get(i));
    }

    /** Places IndustrialCraft's Macerator (found by its block entity): {block id, meta, its iron ore output's item id}, or null. */
    private static int[] macerator(Minecraft mc, int x, int y, int z) {
        try {
            Object recipes = Class.forName("ic2.TileEntityMacerator").getField("recipes").get(null);
            ItemStack dust = (ItemStack) ((java.util.Map<?, ?>) recipes).get(15);
            for (int id = VANILLA_BLOCKS; id < Block.BLOCKS.length; id++) {
                if (Block.BLOCKS[id] == null || !Block.BLOCKS[id].getClass().getName().equals("ic2.BlockMachine")) continue;
                for (int meta = 0; meta < 16; meta++) {
                    fxSet(mc, x, y, z, 0, 0); // a fresh block entity for each kind (one left from the last try would stay)
                    fxSet(mc, x, y, z, id, meta);
                    Object be = mc.world.getBlockEntity(x, y, z);
                    if (be != null && be.getClass().getName().equals("ic2.TileEntityMacerator")) return new int[]{id, meta, dust == null ? 0 : dust.itemId, dust == null ? 0 : dust.getDamage()};
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String planFailure() {
        try { return String.valueOf(Class.forName("com.mrmcclean.eebalance.ami.CraftPlanner").getField("lastFailure").get(null)); } catch (Throwable t) { return "?"; }
    }

    private static int extractorOutput() {
        try {
            for (Object v : ((java.util.Map<?, ?>) Class.forName("ic2.TileEntityExtractor").getField("recipes").get(null)).values())
                if (v instanceof ItemStack s) return s.itemId;
        } catch (Throwable ignored) {}
        return 0;
    }

    private static void listButtons(net.minecraft.client.gui.screen.Screen screen) {
        List<Object> buttons = ((com.mrmcclean.betapt.mixin.ScreenAccessor) screen).betapt$buttons();
        report.append("  ").append(screen.getClass().getSimpleName()).append(" buttons:");
        java.util.Set<String> spots = new java.util.HashSet<>();
        boolean ours = false;
        for (Object o : buttons) {
            net.minecraft.client.gui.widget.ButtonWidget b = (net.minecraft.client.gui.widget.ButtonWidget) o;
            report.append(" [").append(b.text).append(" @").append(b.x).append(',').append(b.y).append(b.visible ? "" : " hidden").append(']');
            if (!spots.add(b.x + "," + b.y)) report.append("<-OVERLAPS");
            if ("Path Tracer...".equals(b.text)) ours = true;
        }
        report.append('\n');
        if (screen instanceof net.minecraft.client.gui.screen.option.VideoOptionsScreen && !ours)
            report.append("  PROBLEM: no Path Tracer... button in Video Settings\n");
    }

    private static float[] savedLook;

    private static void parityStart(Minecraft mc) {
        report.append("\nFeatures (should match the vanilla mod)\n");
        StringBuilder where = new StringBuilder(), clash = new StringBuilder();
        for (net.minecraft.client.option.KeyBinding mine : com.mrmcclean.betapt.config.BetaPTKeys.ALL) {
            where.append(' ').append(mine.translationKey).append('=').append(org.lwjgl.input.Keyboard.getKeyName(mine.code)).append(';');
            for (net.minecraft.client.option.KeyBinding k : mc.options.allKeys)
                if (k != mine && k.code == mine.code) clash.append(' ').append(k.translationKey).append(" shares ").append(org.lwjgl.input.Keyboard.getKeyName(k.code)).append(';');
        }
        report.append("  our keys:").append(where).append('\n');
        report.append("  clashes with other mods:").append(clash.length() == 0 ? " none" : clash + " PROBLEM").append('\n');
        PathTracer pt = PathTracer.INSTANCE;
        savedLook = new float[]{pt.realism, pt.brightness, pt.cloudShadows, pt.entityShadows ? 1 : 0, pt.heldLights, pt.handMode,
                pt.particleLight ? 1 : 0, pt.denoiserMode, pt.reflections, pt.bounces, pt.denoise ? 1 : 0};
        net.minecraft.client.gui.screen.option.VideoOptionsScreen video = new net.minecraft.client.gui.screen.option.VideoOptionsScreen(null, mc.options);
        steps.addFirst(m -> {
            m.setScreen(null);
            List<Step> presetSteps = new ArrayList<>();
            for (PathTracer.Preset p : PathTracer.Preset.values()) {
                presetSteps.add(n -> { PathTracer.INSTANCE.apply(p); PathTracer.INSTANCE.view = PathTracer.View.VULKAN; wait = q(SETTLE + 8); });
                presetSteps.add(n -> {
                    shot(n, "preset-" + p.label.toLowerCase(Locale.ROOT), List.of(), p == PathTracer.Preset.OFF ? 0 : 2, false);
                    report.append("  preset ").append(p.label).append(": applied, the menu reads it back as ")
                            .append(PathTracer.INSTANCE.preset() == p ? p.label : "Custom (PROBLEM)").append('\n');
                });
            }
            presetSteps.add(n -> restoreLook());
            for (int i = presetSteps.size() - 1; i >= 0; i--) steps.addFirst(presetSteps.get(i)); // right now, before the gallery
        });
        steps.addFirst(m -> { hudShot = "menu-path-tracer"; wait = 2; });
        steps.addFirst(m -> { m.setScreen(new com.mrmcclean.betapt.gui.PathTracerOptionsScreen(video)); wait = 4; });
        steps.addFirst(m -> { hudShot = "menu-video-settings"; wait = 2; });
        steps.addFirst(m -> { m.setScreen(video); wait = 4; });
        steps.addFirst(m -> { hudShot = "menu-options"; wait = 2; }); // Options too: the pack's Equivalent Exchange setting lives there
        mc.setScreen(new net.minecraft.client.gui.screen.option.OptionsScreen(null, mc.options));
        wait = 4;
    }

    /**
     * Path Tracer > Effects...: a small stage on the test platform (snow and ice, plants, a pool, a leaf roof on
     * two logs) in the afternoon sun, shot with each effect on its own in both tracers, then in rain, then timed
     * with every effect off and every one on. Everything placed is put back afterwards, and so are the effects.
     */
    private static final List<int[]> fxUndo = new ArrayList<>(); // x, y, z, id, meta as they were
    private static void fxSet(Minecraft mc, int x, int y, int z, int id, int meta) {
        fxUndo.add(new int[]{x, y, z, mc.world.getBlockId(x, y, z), mc.world.getBlockMeta(x, y, z)});
        mc.world.setBlock(x, y, z, id, meta);
    }
    /** How high the sun is (degrees) at this world time, by the dimension's own curve (as PathTracer aims it). */
    private static double sunElevation(Minecraft mc, long time) {
        double a = mc.world.dimension.getTimeOfDay(time, 0f) * 2.0 * Math.PI;
        return Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, Math.cos(a)))));
    }
    /** The afternoon time (sun on the +Z side, going down) closest to this elevation. */
    private static long sunTime(Minecraft mc, long day, double elevation) {
        long best = day + 9000;
        double bestErr = 1e9;
        for (long t = day; t < day + 24000; t += 25) {
            double a = mc.world.dimension.getTimeOfDay(t, 0f) * 2.0 * Math.PI;
            if (Math.sin(a) <= 0) continue; // the +Z half of the sky
            double err = Math.abs(sunElevation(mc, t) - elevation);
            if (err < bestErr) { bestErr = err; best = t; }
        }
        return best;
    }

    private static void effectsStart(Minecraft mc) {
        report.append("\nEffects (Path Tracer > Effects..., afternoon sun ahead, leaf roof over the pool)\n");
        PathTracer pt = PathTracer.INSTANCE;
        final int savedFx = pt.effects(), savedReflect = pt.reflections;
        clearPage(mc);
        fxUndo.clear();
        int x0 = baseX, z0 = baseZ, y = baseY;
        for (int x = 0; x < 3; x++) for (int z = 0; z < 2; z++) fxSet(mc, x0 + x, y - 1, z0 + z, 80, 0); // snow blocks
        for (int x = 3; x < 5; x++) for (int z = 0; z < 2; z++) fxSet(mc, x0 + x, y - 1, z0 + z, 79, 0); // ice
        int[][] plants = {{31, 1}, {37, 0}, {38, 0}, {31, 1}};
        for (int i = 0; i < plants.length; i++) { fxSet(mc, x0 + 6 + i, y - 1, z0, 2, 0); fxSet(mc, x0 + 6 + i, y, z0, plants[i][0], plants[i][1]); }
        for (int i = 0; i < 2; i++) { fxSet(mc, x0 + 6 + i, y - 1, z0 + 1, 60, 7); fxSet(mc, x0 + 6 + i, y, z0 + 1, 59, 7); } // wheat
        for (int x = 1; x < 5; x++) for (int z = 3; z < 6; z++) { fxSet(mc, x0 + x, y - 2, z0 + z, 1, 0); fxSet(mc, x0 + x, y - 1, z0 + z, 9, 0); } // pool
        for (int h = 0; h < 5; h++) { fxSet(mc, x0 + 5, y + h, z0 + 5, 17, 0); fxSet(mc, x0 + 9, y + h, z0 + 4, 17, 0); } // two trunks
        for (int x = 0; x < 12; x++) for (int z = 2; z < 9; z++)
            if ((x * 7 + z * 3) % 5 != 0) fxSet(mc, x0 + x, y + 5, z0 + z, 18, 0); // leaf roof with gaps (sun shafts)
        // a pool in a stone hut, open only at the front: water out of the sky's reach (a cave pool) must stay dark
        for (int x = -4; x <= 0; x++) for (int z = 2; z <= 6; z++) {
            boolean wall = x == -4 || x == 0 || z == 6, front = z == 2;
            fxSet(mc, x0 + x, y - 2, z0 + z, 1, 0);
            fxSet(mc, x0 + x, y - 1, z0 + z, wall || front ? 1 : 9, 0);
            for (int h = 0; h < 2; h++) fxSet(mc, x0 + x, y + h, z0 + z, wall ? 1 : 0, 0);
            fxSet(mc, x0 + x, y + 2, z0 + z, 1, 0); // roof
        }
        // afternoon, the sun ahead (+Z) and 40 degrees up: found from the dimension's own sun curve (a fixed time
        // came out as a sunset in the modpack)
        holdTime = sunTime(mc, holdTime - holdTime % 24000, 40);
        report.append(String.format(Locale.ROOT, "  time %d: the sun %.0f degrees up%n", holdTime % 24000, sunElevation(mc, holdTime)));
        // dropped items from earlier parts (a light test torch) would light the stage
        for (Object o : new ArrayList<Object>(mc.world.entities))
            if (o instanceof net.minecraft.entity.ItemEntity it && Math.abs(it.x - (x0 + 6)) < 16 && Math.abs(it.z - (z0 + 4)) < 16) it.markDead();
        holdRain = 0f;
        pt.reflections = Math.max(pt.reflections, PathTracer.REFLECT_WATER);
        look(mc, x0 + 6.0, y + 3.5, z0 - 4.5, 0f, 12f);
        wait = BetaPTConfig.modtestQuick ? 4 : 30;

        // god rays looking up through the leaf roof toward the sun too (VK and GL), then back to the stage view
        steps.add(m -> { look(m, x0 + 6.0, y + 1.6, z0 + 1.5, 0f, -30f); pt.setEffects(PathTracer.FX_GODRAYS); pt.hardwareRt = true; pt.view = PathTracer.View.VULKAN; wait = SETTLE + 8; });
        steps.add(m -> shot(m, "fx-godrays-up" + (pt.vkActive ? "-vk" : "-vk-unavailable"), List.of(), 2, false));
        steps.add(m -> { pt.setEffects(0); wait = SETTLE + 8; });
        steps.add(m -> shot(m, "fx-off-up" + (pt.vkActive ? "-vk" : "-vk-unavailable"), List.of(), 2, false));
        steps.add(m -> { look(m, x0 + 6.0, y + 3.5, z0 - 4.5, 0f, 12f); wait = 4; });
        // covered against open water, Beta's renderer and traced (brightness ratio of the two water surfaces)
        final double[][] pools = new double[2][];
        steps.add(m -> { look(m, x0 - 1.5, y + 1.6, z0 - 0.5, 0f, 20f); pt.setEffects(0); pt.enabled = false; wait = 10; });
        steps.add(m -> pools[0] = poolRatio(m, "fx-hut-beta", x0, y, z0));
        steps.add(m -> { pt.enabled = true; pt.hardwareRt = false; pt.view = PathTracer.View.PATH; wait = SETTLE + 8; });
        steps.add(m -> {
            pools[1] = poolRatio(m, "fx-hut-gl", x0, y, z0);
            if (pools[0] != null && pools[1] != null) {
                double b = pools[0][0] / Math.max(1, pools[0][1]), t = pools[1][0] / Math.max(1, pools[1][1]);
                report.append(String.format(Locale.ROOT, "  water in a stone hut, against the hut's back wall: Beta %.2f, traced %.2f%s%n", b, t,
                        t > b * 1.6 + 0.1 ? "  the water glows (sky light reaching it under the roof)" : ""));
            }
        });
        steps.add(m -> { look(m, x0 + 6.0, y + 3.5, z0 - 4.5, 0f, 12f); wait = 4; });
        String[] names = {"off", "godrays", "sparkle", "waving-waves"};
        int[] sets = {0, PathTracer.FX_GODRAYS, PathTracer.FX_SPARKLE, PathTracer.FX_WAVING | PathTracer.FX_WAVES};
        for (int i = 0; i < names.length; i++) {
            final int fx = sets[i];
            final String n = names[i];
            steps.add(m -> { pt.setEffects(fx); pt.enabled = true; pt.hardwareRt = true; pt.view = PathTracer.View.VULKAN; wait = SETTLE + 8; });
            steps.add(m -> {
                shot(m, "fx-" + n + (pt.vkActive ? "-vk" : "-vk-unavailable"), List.of(), 2, false);
                if (fx == 0) report.append(String.format(Locale.ROOT, "  the tracer's sun at that shot: %.0f degrees up (world time %d)%n",
                        Math.toDegrees(Math.asin(Math.max(-1f, Math.min(1f, pt.sunDir[1])))), m.world.getTime() % 24000));
            });
            steps.add(m -> { pt.hardwareRt = false; pt.view = PathTracer.View.PATH; wait = SETTLE; });
            steps.add(m -> shot(m, "fx-" + n + "-gl", List.of(), 1, false));
        }
        // rain: off, then wet surfaces and haze
        steps.add(m -> { holdRain = 1f; pt.setEffects(0); pt.hardwareRt = true; pt.view = PathTracer.View.VULKAN; wait = SETTLE + 20; });
        steps.add(m -> shot(m, "fx-rain-off" + (pt.vkActive ? "-vk" : "-vk-unavailable"), List.of(), 2, false));
        steps.add(m -> { pt.setEffects(PathTracer.FX_WET | PathTracer.FX_HAZE); wait = SETTLE + 8; });
        steps.add(m -> {
            shot(m, "fx-rain-wet-haze" + (pt.vkActive ? "-vk" : "-vk-unavailable"), List.of(), 2, false);
            report.append(String.format(Locale.ROOT, "  rain here: %.2f wet (0 = this biome snows or stays dry: no wet surfaces)%n", pt.lastWetness()));
        });
        steps.add(m -> { pt.hardwareRt = false; pt.view = PathTracer.View.PATH; wait = SETTLE; });
        steps.add(m -> shot(m, "fx-rain-wet-haze-gl", List.of(), 1, false));
        // cost: every effect off, then all six on (clear weather, so god rays and sparkle run)
        steps.add(m -> { holdRain = 0f; wait = 4; });
        steps.add(m -> { pt.setEffects(0); timing(m, "effects off, Vulkan", true, false, null, false); });
        steps.add(m -> { pt.setEffects(63); timing(m, "all effects on, Vulkan", true, false, null, false); });
        steps.add(m -> { pt.setEffects(0); timing(m, "effects off, OpenGL", false, false, null, false); });
        steps.add(m -> { pt.setEffects(63); timing(m, "all effects on, OpenGL", false, false, null, false); });
        steps.add(m -> {
            pt.setEffects(savedFx);
            pt.reflections = savedReflect;
            holdRain = -1f;
            for (int i = fxUndo.size() - 1; i >= 0; i--) { int[] u = fxUndo.get(i); m.world.setBlock(u[0], u[1], u[2], u[3], u[4]); }
            fxUndo.clear();
            holdTime = holdTime - holdTime % 24000 + 6000;
            wait = BetaPTConfig.modtestQuick ? 2 : 10;
        });
    }

    /**
     * The traced hand standing against a wall (eye 0.38 blocks from it, so the hand reaches into it): Hand collision
     * OFF (the default) must show it, as Beta draws it on top; ON lets the wall hide what's inside it. Compared on
     * the lower right of the screen, where the hand is.
     */
    private static void handStart(Minecraft mc) {
        report.append("\nTraced hand against a wall (Hand: Traced; collision OFF shows the hand, ON lets the wall hide it)\n");
        PathTracer pt = PathTracer.INSTANCE;
        final int savedHand = pt.handMode;
        final boolean savedCollide = pt.handCollide, savedMobs = pt.entityShadows;
        clearPage(mc);
        fxUndo.clear();
        int x0 = baseX + 2, z0 = baseZ + 2, y = baseY;
        for (int dx = -3; dx <= 3; dx++) for (int h = 0; h < 4; h++) fxSet(mc, x0 + dx, y + h, z0 + 1, 1, 0); // a stone wall ahead (+Z)
        final ItemStack held = mc.player.inventory.main[mc.player.inventory.selectedSlot];
        mc.player.inventory.main[mc.player.inventory.selectedSlot] = null; // the bare arm
        look(mc, x0 + 0.5, y + 1.62, z0 + 0.62, 0f, 0f);
        steps.add(m -> wait = 40); // the traced hand takes a few frames to appear and settle (a quick run's first shot missed it)
        pt.handMode = PathTracer.HAND_TRACED;
        pt.entityShadows = true;
        pt.enabled = true;
        final int[][] px = new int[4][];
        String[] names = {"hand-wall-off-gl", "hand-wall-on-gl", "hand-wall-off-vk", "hand-wall-on-vk"};
        for (int i = 0; i < 4; i++) {
            final int k = i;
            steps.add(m -> { pt.handCollide = (k & 1) == 1; pt.hardwareRt = k >= 2; pt.view = k >= 2 ? PathTracer.View.VULKAN : PathTracer.View.PATH; wait = SETTLE + 8; });
            steps.add(m -> {
                if (k >= 2 && !pt.vkActive) { report.append("  Vulkan: not available\n"); return; }
                px[k] = grab(m);
                save(px[k], m.displayWidth, m.displayHeight, names[k]);
                report.append("  Screenshot: ").append(names[k]).append(".png\n");
            });
        }
        steps.add(m -> {
            int w = m.displayWidth, h = m.displayHeight;
            for (int r = 0; r < 2; r++) {
                int[] off = px[r * 2], on = px[r * 2 + 1];
                if (off == null || on == null) continue;
                // how much of the lower right differs: the hand's pixels with collision off that the wall covers with it on
                int diff = 0, n = 0;
                for (int yy = h / 2; yy < h; yy += 2) for (int xx = w / 2; xx < w; xx += 2) {
                    int a = off[yy * w + xx], b = on[yy * w + xx];
                    int d = Math.abs((a >> 16 & 255) - (b >> 16 & 255)) + Math.abs((a >> 8 & 255) - (b >> 8 & 255)) + Math.abs((a & 255) - (b & 255));
                    if (d > 60) diff++;
                    n++;
                }
                double share = 100.0 * diff / Math.max(1, n);
                report.append(String.format(Locale.ROOT, "  %s: %.1f%% of the lower right changes between collision off and on%s%n", r == 0 ? "OpenGL" : "Vulkan", share,
                        share < 1.0 ? " (PROBLEM: the wall hides the hand either way, or it shows either way)" : " (the wall hides the part of the hand inside it only with collision on)"));
            }
            pt.handMode = savedHand;
            pt.handCollide = savedCollide;
            pt.entityShadows = savedMobs;
            pt.hardwareRt = true; pt.view = PathTracer.View.VULKAN;
            m.player.inventory.main[m.player.inventory.selectedSlot] = held;
            for (int i = fxUndo.size() - 1; i >= 0; i--) { int[] u = fxUndo.get(i); m.world.setBlock(u[0], u[1], u[2], u[3], u[4]); }
            fxUndo.clear();
            wait = BetaPTConfig.modtestQuick ? 2 : 10;
        });
    }

    /**
     * A player in today's 64 x 64 skin (MojangFix loads those, with the left arm and leg in their own place and the
     * hat, jacket and sleeve layers): you in third person, from Beta's renderer and both tracers. The test skin colours
     * each part on its own (head red, body green, right arm blue, left arm yellow, right leg cyan, left leg magenta),
     * so a tracer reading the skin wrong shows the wrong colours, or misses some. betapt/modtest-skin.png in the game
     * folder, if there, is used instead (a real skin to look at).
     */
    private static void skinStart(Minecraft mc) {
        report.append("\nA 64 x 64 player skin, third person\n");
        clearPage(mc);
        java.nio.file.Path f = BetaPTConfig.gameDir().resolve("betapt").resolve("modtest-skin.png");
        boolean real = java.nio.file.Files.exists(f);
        java.awt.image.BufferedImage img;
        try { img = real ? javax.imageio.ImageIO.read(f.toFile()) : testSkin(); }
        catch (Exception e) { report.append("  PROBLEM: couldn't read the skin: ").append(e).append('\n'); return; }
        final boolean savedThird = mc.options.thirdPerson;
        int x0 = baseX + 3, z0 = baseZ + 3;
        look(mc, x0 + 0.5, baseY + 1.62, z0 + 0.5, 0f, 10f);
        mc.options.thirdPerson = true;
        report.append("  skin: ").append(real ? f.getFileName() : "the test colours").append(" ").append(img.getWidth()).append(" x ").append(img.getHeight()).append('\n');
        // loaded straight into the texture the player is drawn with (what a skin arriving from the server does)
        steps.add(m -> { int id = m.textureManager.getTextureId(m.player.getTexture()); m.textureManager.load(img, id); wait = 40; });
        threeShots("skin", List.of(), false);
        steps.add(m -> {
            if (!real) report.append("  colours seen (head, body, right arm, left arm, right leg, left leg):\n")
                    .append("    Beta    ").append(skinColours("skin-beta")).append("\n    OpenGL  ").append(skinColours("skin-gl")).append('\n');
            m.options.thirdPerson = savedThird;
            wait = 4;
        });
    }

    private static final int[] SKIN_PARTS = {0xff3030, 0x30c030, 0x3050ff, 0xf0e020, 0x20e0e0, 0xe030e0};

    /** The test skin: each part's six faces one colour; the outer layers left see-through. */
    private static java.awt.image.BufferedImage testSkin() {
        java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(64, 64, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        // u, v, width, depth, height of each part's box in the 64 x 64 layout (head, body, right arm, left arm, right leg, left leg)
        int[][] box = {{0, 0, 8, 8, 8}, {16, 16, 8, 4, 12}, {40, 16, 4, 4, 12}, {32, 48, 4, 4, 12}, {0, 16, 4, 4, 12}, {16, 48, 4, 4, 12}};
        for (int i = 0; i < box.length; i++) {
            int u = box[i][0], v = box[i][1], w = box[i][2], d = box[i][3], h = box[i][4];
            for (int x = u; x < u + 2 * (w + d); x++) for (int y = v; y < v + d + h; y++)
                if (y >= v + d || (x >= u + d && x < u + d + 2 * w)) img.setRGB(x, y, 0xff000000 | SKIN_PARTS[i]);
        }
        return img;
    }

    /** How many pixels of each test colour (by hue, as lighting changes brightness) a shot has. */
    private static String skinColours(String shot) {
        try {
            java.awt.image.BufferedImage img = javax.imageio.ImageIO.read(dir.resolve(shot + ".png").toFile());
            int[] n = new int[SKIN_PARTS.length];
            float[] want = new float[SKIN_PARTS.length];
            for (int i = 0; i < want.length; i++) want[i] = java.awt.Color.RGBtoHSB(SKIN_PARTS[i] >> 16 & 255, SKIN_PARTS[i] >> 8 & 255, SKIN_PARTS[i] & 255, null)[0];
            float[] hsb = new float[3];
            for (int y = 0; y < img.getHeight(); y++) for (int x = 0; x < img.getWidth(); x++) {
                int c = img.getRGB(x, y);
                java.awt.Color.RGBtoHSB(c >> 16 & 255, c >> 8 & 255, c & 255, hsb);
                if (hsb[1] < 0.55f || hsb[2] < 0.15f) continue;
                int best = -1; float bd = 0.04f;
                for (int i = 0; i < want.length; i++) { float d = Math.abs(hsb[0] - want[i]); d = Math.min(d, 1 - d); if (d < bd) { bd = d; best = i; } }
                if (best >= 0) n[best]++;
            }
            StringBuilder b = new StringBuilder();
            for (int v : n) b.append(String.format(Locale.ROOT, "%6d", v));
            return b.toString();
        } catch (Exception e) {
            return "(no " + shot + ".png)";
        }
    }

    /** Set by the crack check: how far broken Beta draws the block you look at (-1: as Beta has it). */
    public static volatile float forcedMining = -1f;

    /**
     * Breaking a block: the crack Beta draws over it, 70% broken, on stone and (in the modpack) IndustrialCraft's
     * copper ore, whose crack showed coloured garbage. Beta draws the crack even with the tracer on, so each block
     * is shot with the tracer off, on (OpenGL) and on (Vulkan), unbroken and broken. Garbage shows as pixels of
     * the placeholder purple; the crack itself as more dark pixels than the unbroken block.
     */
    /**
     * Machine light (Effects > Machine light): at midnight, a burning IndustrialCraft iron furnace, a BuildCraft redstone
     * engine powered by a redstone torch under it and a BuildCraft tank full of lava. Checks the scan finds each and the
     * scene gets lighter (the tracer's own average before exposure) with the switch on. Skipped without those mods.
     */
    private static void machinesStart(Minecraft mc) {
        report.append("\nMachine light (running IC2 machines, BuildCraft engines, lava in tanks)\n");
        PathTracer pt = PathTracer.INSTANCE;
        clearPage(mc);
        fxUndo.clear();
        final int y = baseY, x0 = baseX + 2, z0 = baseZ + 4;
        // find the blocks by what they make: place each modded block and meta at a spare spot and look at its block entity
        int[] furnace = null, engine = null, tank = null;
        int px = baseX - 4, pz = baseZ - 4;
        java.util.Set<String> ic2 = new java.util.TreeSet<>();
        for (int id = VANILLA_BLOCKS; id < Block.BLOCKS.length && (furnace == null || engine == null || tank == null); id++) {
            if (Block.BLOCKS[id] == null) continue;
            for (int meta = 0; meta < 16; meta++) {
                String cn;
                try {
                    mc.world.setBlock(px, y, pz, id, meta);
                    Object be = mc.world.getBlockEntity(px, y, pz);
                    cn = be == null ? "" : be.getClass().getName();
                } catch (Throwable t) { cn = ""; }
                if (cn.startsWith("ic2.")) ic2.add(cn.substring(4) + "=" + id + ":" + meta);
                // placed directly (not from an item) IC2's machine blocks get its base block entity; its active flag is what lights
                if (furnace == null && (cn.equals("ic2.TileEntityIronFurnace") || cn.equals("ic2.TileEntityBlock"))) furnace = new int[]{id, meta};
                if (engine == null && cn.contains("buildcraft") && cn.contains("RedstoneEngine")) engine = new int[]{id, meta};
                if (tank == null && cn.contains("buildcraft") && cn.contains("TankBlockEntity")) tank = new int[]{id, meta};
                if (cn.isEmpty() && meta == 0) break; // no block entity: the other metas won't have one either
            }
        }
        try { mc.world.setBlock(px, y, pz, 0); } catch (Throwable ignored) {}
        if (furnace == null && engine == null && tank == null) { report.append("  (no IndustrialCraft or BuildCraft here: skipped)\n"); return; }
        report.append("  ").append(furnace != null ? "PASS" : "FAIL").append(" IndustrialCraft machine found (IC2 block entities met: ").append(ic2.size()).append(")\n");
        report.append("  ").append(engine != null ? "PASS" : "FAIL").append(" BuildCraft redstone engine found\n");
        report.append("  ").append(tank != null ? "PASS" : "FAIL").append(" BuildCraft tank found\n");
        final boolean savedOn = com.mrmcclean.betapt.render.ModLights.enabled;
        final long savedHold = holdTime;
        // an empty hand: the held block, drawn big in front of the camera, covered the floor being measured
        final int slot = mc.player.inventory.selectedSlot;
        final ItemStack held = mc.player.inventory.main[slot];
        mc.player.inventory.main[slot] = null;
        final int[] f = furnace, e = engine, t = tank;
        holdTime = holdTime - holdTime % 24000 + 18000; // midnight
        com.mrmcclean.betapt.render.ModLights.enabled = false;
        if (f != null) fxSet(mc, x0 - 2, y, z0, f[0], f[1]);
        if (e != null) { fxSet(mc, x0, y - 2, z0, 1, 0); fxSet(mc, x0, y - 1, z0, 76, 5); fxSet(mc, x0, y, z0, e[0], e[1]); } // stone, lit redstone torch, engine
        if (t != null) fxSet(mc, x0 + 2, y, z0, t[0], t[1]);
        look(mc, x0 + 0.5, y + 1.62, z0 - 4.5, 0f, 15f);
        final double[] off = new double[1];
        steps.add(m -> {
            try { // the machine runs: fuel straight into a furnace, as coal would give; IC2's base machine: its active flag
                Object be = m.world.getBlockEntity(x0 - 2, y, z0);
                if (be != null) {
                    try { be.getClass().getField("fuel").setInt(be, 20000); be.getClass().getField("maxFuel").setInt(be, 20000); } catch (NoSuchFieldException ignored) {}
                    be.getClass().getField("active").setBoolean(be, true);
                }
            } catch (Throwable ex) { report.append("  (couldn't start the IC2 machine: ").append(ex).append(")\n"); }
            try { // the tank: lava, as a bucket would fill it
                Object be = m.world.getBlockEntity(x0 + 2, y, z0);
                Class<?> fl = Class.forName("net.danygames2014.nyalib.fluid.Fluids", true, be.getClass().getClassLoader());
                Object lava = fl.getField("LAVA").get(null);
                Class<?> stack = Class.forName("net.danygames2014.nyalib.fluid.FluidStack", true, be.getClass().getClassLoader());
                Class<?> fluid = Class.forName("net.danygames2014.nyalib.fluid.Fluid", true, be.getClass().getClassLoader());
                be.getClass().getField("fluid").set(be, stack.getConstructor(fluid, int.class).newInstance(lava, 16000));
            } catch (Throwable ex) { report.append("  (couldn't fill the tank: ").append(ex).append(")\n"); }
            wait = 120;
        });
        steps.add(m -> { clearMobsNear(m, x0, y, z0); wait = 20; }); // the night's animals mustn't walk in front of the camera
        steps.add(m -> { int[] shotOff = grab(m); off[0] = floorLight(m, shotOff, x0, y, z0); save(shotOff, m.displayWidth, m.displayHeight, "machine-light-off"); com.mrmcclean.betapt.render.ModLights.enabled = true; wait = 150; });
        steps.add(m -> { clearMobsNear(m, x0, y, z0); wait = 20; });
        steps.add(m -> {
            int[] shot = grab(m);
            double on = floorLight(m, shot, x0, y, z0);
            save(shot, m.displayWidth, m.displayHeight, "machine-light-on");
            int[] c = com.mrmcclean.betapt.render.ModLights.counts;
            StringBuilder dg = new StringBuilder("  Machine light details:");
            for (int[] q : new int[][]{{x0 - 2, y, z0}, {x0, y, z0}, {x0 + 2, y, z0}}) {
                Object be = m.world.getBlockEntity(q[0], q[1], q[2]);
                dg.append(" [").append(be == null ? "none" : be.getClass().getSimpleName());
                if (be != null) {
                    for (String mn : new String[]{"isPumping", "getEnergyStage", "isBurning"}) try { dg.append(' ').append(mn).append('=').append(be.getClass().getMethod(mn).invoke(be)); } catch (Throwable ignored) {}
                    for (String fn : new String[]{"active", "fuel", "isRedstonePowered", "fluid"}) try {
                        Object v = be.getClass().getField(fn).get(be);
                        dg.append(' ').append(fn).append('=').append(v);
                        if (v != null && fn.equals("fluid")) try { Object fl = v.getClass().getField("fluid").get(v); dg.append(" (").append(fl).append(", ").append(fl == null ? "" : fl.getClass().getName()).append(')'); } catch (Throwable ignored) {}
                    } catch (Throwable ignored) {}
                    dg.append(" powered=").append(m.world.isPowered(q[0], q[1], q[2]));
                }
                dg.append(']');
            }
            report.append(dg).append('\n');
            report.append(String.format(Locale.ROOT, "  Machine lights found: %d IC2 running, %d engines, %d holding lava (%d block entities near)%n",
                    c[0], c[1] + c[2] + c[3] + c[4] + c[5], c[6], com.mrmcclean.betapt.render.ModLights.lastSeen));
            if (f != null) report.append("  ").append(c[0] >= 1 ? "PASS" : "FAIL").append(" a running IC2 machine gives light\n");
            if (e != null) report.append("  ").append(c[1] + c[2] + c[3] + c[4] + c[5] >= 1 ? "PASS" : "FAIL").append(" a powered BuildCraft engine gives light\n");
            if (t != null) report.append("  ").append(c[6] >= 1 ? "PASS" : "FAIL").append(" lava in a BuildCraft tank gives light\n");
            report.append("  ").append(on > off[0] * 1.3 && on > 0 ? "PASS" : "FAIL").append(String.format(Locale.ROOT,
                    " machine light lights the floor in front of the machines: brightness off %.1f, on %.1f (machine-light-off/on.png)%n", off[0], on));
            com.mrmcclean.betapt.render.ModLights.enabled = savedOn;
            for (int i = fxUndo.size() - 1; i >= 0; i--) { int[] u = fxUndo.get(i); m.world.setBlock(u[0], u[1], u[2], u[3], u[4]); }
            fxUndo.clear();
            holdTime = savedHold;
            m.player.inventory.main[slot] = held;
        });
    }

    /** Every living thing but the player within 16 blocks of this spot, gone (they walked in front of the camera). */
    private static void clearMobsNear(Minecraft mc, int x, int y, int z) {
        for (Object o : new ArrayList<Object>(mc.world.entities))
            if (o instanceof net.minecraft.entity.LivingEntity && o != mc.player) {
                net.minecraft.entity.Entity e = (net.minecraft.entity.Entity) o;
                if (Math.abs(e.x - x) < 16 && Math.abs(e.y - y) < 16 && Math.abs(e.z - z) < 16) e.markDead();
            }
    }

    /** Mean brightness (0..255) of the floor just in front of the three machine spots in this picture (open night sky around). */
    private static double floorLight(Minecraft mc, int[] px, int x0, int y, int z0) {
        int w = mc.displayWidth, h = mc.displayHeight;
        double sum = 0; int n = 0;
        for (int dx = -2; dx <= 2; dx += 2) {
            int[] c = project(mc, x0 + dx + 0.5, y, z0 - 0.5); // the top of the floor block one step toward the camera
            if (c == null) continue;
            for (int yy = Math.max(0, c[1] - 10); yy <= Math.min(h - 1, c[1] + 10); yy++)
                for (int xx = Math.max(0, c[0] - 10); xx <= Math.min(w - 1, c[0] + 10); xx++) {
                    int v = px[yy * w + xx]; // grab() has already turned the rows top-down
                    sum += 0.2126 * (v >> 16 & 255) + 0.7152 * (v >> 8 & 255) + 0.0722 * (v & 255); n++;
                }
        }
        return n == 0 ? 0 : sum / n;
    }

    private static void crackStart(Minecraft mc) {
        report.append("\nBreaking a block (the crack Beta draws over it, 70% broken)\n");
        PathTracer pt = PathTracer.INSTANCE;
        clearPage(mc);
        fxUndo.clear();
        List<Integer> ids = new ArrayList<>();
        ids.add(1); // stone
        for (int id = VANILLA_BLOCKS; id < Block.BLOCKS.length; id++) {
            Block b = Block.BLOCKS[id];
            if (b == null) continue;
            String n;
            try { n = b.getTranslatedName(); } catch (Throwable t) { continue; }
            if (n != null && (n.equals("Copper Ore") || n.equals("Tin Ore"))) ids.add(id);
        }
        if (ids.size() == 1) ids.add(15); // the vanilla pack: iron ore
        final ItemStack held = mc.player.inventory.main[mc.player.inventory.selectedSlot];
        final boolean savedCollide = pt.handCollide;
        steps.add(m -> { m.player.inventory.main[m.player.inventory.selectedSlot] = null; wait = 1; });
        String[] rn = {"beta", "gl", "vk"};
        for (int i = 0; i < ids.size(); i++) {
            final int id = ids.get(i), bx = baseX + i * 3, bz = baseZ + 2, y = baseY;
            final String label = name(id), file = "crack-" + i + "-" + (id == 1 ? "stone" : label.replaceFirst(" \\(.*", "").toLowerCase(Locale.ROOT).replaceAll("[^a-z]+", "-").replaceAll("^-|-$", ""));
            final double[][][] st = new double[3][2][];
            final int[][][] raw = new int[3][2][];
            final int first = i;
            steps.add(m -> {
                fxSet(m, bx, y, bz, id, 0);
                // eye 2.2 blocks back and 0.7 up, looking at the block's middle: well within reach, so Beta targets it
                look(m, bx + 0.5, y + 1.2, bz + 0.5 - 2.2, 0f, (float) Math.toDegrees(Math.atan2(0.7, 2.2)));
                wait = SETTLE + 8;
            });
            for (int r = 0; r < 3; r++) {
                final int rr = r;
                for (int c = 0; c < 2; c++) {
                    final int cc = c;
                    steps.add(m -> {
                        pt.enabled = rr > 0; pt.hardwareRt = rr == 2; pt.view = rr == 2 ? PathTracer.View.VULKAN : PathTracer.View.PATH;
                        forcedMining = cc == 1 ? 0.7f : -1f;
                        wait = rr == 0 ? 6 : SETTLE;
                    });
                    steps.add(m -> {
                        if (rr == 2 && !pt.vkActive) return;
                        int w = m.displayWidth, h = m.displayHeight;
                        int[] px = grab(m);
                        String name = file + (cc == 1 ? "-broken-" : "-") + rn[rr];
                        save(px, w, h, name);
                        report.append("  Screenshot: ").append(name).append(".png\n");
                        raw[rr][cc] = px;
                        int[] c0 = project(m, bx + 0.5, y + 0.5, bz + 0.0), e0 = project(m, bx + 1.0, y + 0.5, bz + 0.0);
                        if (c0 == null || e0 == null) return;
                        int rad = Math.max(4, Math.abs(e0[0] - c0[0]) * 8 / 10);
                        double[] cs = crackStats(px, w, h, c0[0], c0[1], rad);
                        st[rr][cc] = new double[]{cs[0], cs[1], cs[2], c0[0], c0[1], rad};
                    });
                }
            }
            steps.add(m -> {
                forcedMining = -1f;
                StringBuilder b = new StringBuilder(String.format(Locale.ROOT, "  %-28s", label));
                boolean bad = false;
                for (int r = 0; r < 3; r++) {
                    if (st[r][0] == null || st[r][1] == null) continue;
                    double purple = st[r][1][0] - st[r][0][0], darker = 100.0 * (1.0 - st[r][1][2] / Math.max(1.0, st[r][0][2]));
                    b.append(String.format(Locale.ROOT, "  %s: %.0f%% darker, %+.0f%% purple", rn[r], darker, purple));
                    if (purple > 3) bad = true;
                    if (darker < 3) b.append(" (no crack?)");
                    // the crack multiplies what's under it, so broken / unbroken is the crack's own picture, whatever
                    // the block: it should match stone's (same spot on screen, every block is shot from the same place)
                    double[] map = crackMap(raw[r][1], raw[r][0], m.displayWidth, m.displayHeight, st[r][0][3], st[r][0][4], (int) st[r][0][5]);
                    if (first == 0) crackRef[r] = map;
                    else if (map != null && crackRef[r] != null) {
                        double diff = 0;
                        for (int k = 0; k < map.length; k++) diff += Math.abs(map[k] - crackRef[r][k]);
                        diff /= map.length;
                        b.append(String.format(Locale.ROOT, ", differs from stone's crack by %.2f", diff));
                        if (diff > 0.12) bad = true;
                    }
                }
                report.append(b).append(bad ? "  PROBLEM: this block's crack isn't Beta's crack (garbage from the mod's own texture sheet?)" : "").append('\n');
                m.world.setBlock(bx, y, bz, 0);
            });
        }
        steps.add(m -> {
            forcedMining = -1f;
            pt.enabled = true; pt.hardwareRt = true; pt.view = PathTracer.View.VULKAN;
            pt.handCollide = savedCollide;
            m.player.inventory.main[m.player.inventory.selectedSlot] = held;
            for (int i = fxUndo.size() - 1; i >= 0; i--) { int[] u = fxUndo.get(i); m.world.setBlock(u[0], u[1], u[2], u[3], u[4]); }
            fxUndo.clear();
            wait = BetaPTConfig.modtestQuick ? 2 : 10;
        });
    }

    private static final double[][] crackRef = new double[3][];

    /** broken / unbroken brightness over the square, clamped to 0..2 (the crack's own picture), or null. */
    private static double[] crackMap(int[] broken, int[] whole, int w, int h, double cxd, double cyd, int r) {
        if (broken == null || whole == null) return null;
        int cx = (int) cxd, cy = (int) cyd;
        double[] out = new double[4 * r * r];
        int k = 0;
        for (int y = cy - r; y < cy + r; y++)
            for (int x = cx - r; x < cx + r; x++, k++) {
                if (x < 0 || y < 0 || x >= w || y >= h) { out[k] = 1; continue; }
                int a = broken[y * w + x], b = whole[y * w + x];
                double la = 0.2126 * (a >> 16 & 255) + 0.7152 * (a >> 8 & 255) + 0.0722 * (a & 255);
                double lb = 0.2126 * (b >> 16 & 255) + 0.7152 * (b >> 8 & 255) + 0.0722 * (b & 255);
                out[k] = Math.min(2.0, (la + 4) / (lb + 4));
            }
        return out;
    }

    /** Over a square: {% of pixels in the placeholder purple (red and blue high, green low), % of dark pixels, mean brightness}. */
    private static double[] crackStats(int[] px, int w, int h, int cx, int cy, int r) {
        int purple = 0, dark = 0, n = 0;
        double sum = 0;
        for (int y = Math.max(0, cy - r); y < Math.min(h, cy + r); y++)
            for (int x = Math.max(0, cx - r); x < Math.min(w, cx + r); x++) {
                int p = px[y * w + x], R = p >> 16 & 255, G = p >> 8 & 255, B = p & 255;
                if (R > 120 && B > 120 && G < 0.6 * Math.min(R, B)) purple++;
                double l = 0.2126 * R + 0.7152 * G + 0.0722 * B;
                if (l < 40) dark++;
                sum += l;
                n++;
            }
        return new double[]{100.0 * purple / Math.max(1, n), 100.0 * dark / Math.max(1, n), sum / Math.max(1, n)};
    }

    /** Brightness of the hut's water and of its back wall, from a screenshot (saved under name). */
    private static double[] poolRatio(Minecraft mc, String name, int x0, int y, int z0) {
        int w = mc.displayWidth, h = mc.displayHeight;
        int[] px = grab(mc);
        save(px, w, h, name);
        report.append("Screenshot: ").append(name).append(".png\n");
        int[] hut = project(mc, x0 - 1.5, y - 0.15, z0 + 4.0), open = project(mc, x0 - 1.5, y + 0.6, z0 + 5.98);
        if (hut == null || open == null) return null;
        return new double[]{stats(px, w, h, hut[0], hut[1], 6)[4], stats(px, w, h, open[0], open[1], 6)[4]};
    }

    private static void restoreLook() {
        if (savedLook == null) return;
        PathTracer pt = PathTracer.INSTANCE;
        pt.realism = savedLook[0]; pt.brightness = savedLook[1]; pt.cloudShadows = savedLook[2]; pt.entityShadows = savedLook[3] != 0;
        pt.heldLights = (int) savedLook[4]; pt.handMode = (int) savedLook[5]; pt.particleLight = savedLook[6] != 0;
        pt.denoiserMode = (int) savedLook[7]; pt.reflections = (int) savedLook[8]; pt.bounces = (int) savedLook[9]; pt.denoise = savedLook[10] != 0;
        savedLook = null;
    }

    // ------------------------------------------------------------------ modded mobs

    /** Mobs placed for the shots, held where they were put (they'd walk, fly or fall off the platform). */
    private static final List<Object[]> held = new ArrayList<>(); // {entity, x, y, z}

    private static void holdMobs() {
        for (Object[] h : held) {
            net.minecraft.entity.Entity e = (net.minecraft.entity.Entity) h[0];
            e.setPositionAndAngles((Double) h[1], (Double) h[2], (Double) h[3], 180f, 0f);
            e.velocityX = e.velocityY = e.velocityZ = 0;
            e.fireTicks = 0;
            if (e instanceof net.minecraft.entity.LivingEntity le) le.health = Math.max(le.health, 1);
        }
    }

    /** Every mod's creatures (from Beta's entity list, which StationAPI fills), a page of 12 at a time, three shots each. */
    @SuppressWarnings("unchecked")
    private static void mobsStart(Minecraft mc) {
        layout.clear(); // the block pages are done: nothing more to hold in place
        report.append("\nModded mobs (model boxes traced per mob, at noon; 0 = not traced, Beta draws it)\n");
        List<Class<?>> mobs = new ArrayList<>();
        try {
            java.util.Map<Object, Object> byName = null;
            for (java.lang.reflect.Field f : net.minecraft.entity.EntityRegistry.class.getDeclaredFields())
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers()) && java.util.Map.class.isAssignableFrom(f.getType())) { f.setAccessible(true); byName = (java.util.Map<Object, Object>) f.get(null); break; }
            java.util.TreeMap<String, Class<?>> sorted = new java.util.TreeMap<>();
            for (Object c : byName.values())
                if (c instanceof Class<?> k && net.minecraft.entity.LivingEntity.class.isAssignableFrom(k) && !"Beta".equals(ModInterop.modOf(k))
                        && !java.lang.reflect.Modifier.isAbstract(k.getModifiers())) sorted.put(ModInterop.modOf(k) + " " + k.getSimpleName(), k);
            mobs.addAll(sorted.values());
        } catch (Throwable t) {
            report.append("  couldn't list the mods' entities: ").append(t).append('\n');
        }
        report.append("  found ").append(mobs.size()).append('\n');
        final int per = 12;
        for (int page = 0; page * per < mobs.size(); page++) {
            final List<Class<?>> pg = mobs.subList(page * per, Math.min(mobs.size(), (page + 1) * per));
            final String name = "mobs-" + (page + 1);
            steps.add(m -> spawnMobs(m, pg));
            threeShots(name, List.of(), false);
            steps.add(m -> {
                for (Object[] h : held) {
                    net.minecraft.entity.Entity e = (net.minecraft.entity.Entity) h[0];
                    int boxes = com.mrmcclean.betapt.render.EntityCapture.boxesFor(e);
                    String why = boxes > 0 ? "" : e.dead ? "  (gone before the shot: despawned or died)"
                            : !m.world.entities.contains(e) ? "  (not in the world)" : "  (in the world, not traced: its renderer doesn't use model boxes)";
                    report.append(String.format(Locale.ROOT, "  %-40s %-22s %3d boxes%s%n", e.getClass().getSimpleName(), ModInterop.modOf(e), boxes, why));
                }
                clearMobs(m);
            });
        }
    }

    private static void clearMobs(Minecraft mc) {
        for (Object[] h : held) ((net.minecraft.entity.Entity) h[0]).markDead();
        held.clear();
        mc.world.difficulty = 0;
    }

    private static void spawnMobs(Minecraft mc, List<Class<?>> classes) {
        clearPage(mc);
        clearMobs(mc);
        holdTime = holdTime - holdTime % 24000 + 6000; // noon
        mc.world.difficulty = 1; // peaceful would remove the hostile ones straight away (you're kept unhurt meanwhile)
        for (int i = 0; i < classes.size(); i++) {
            double x = baseX + (i % 4) * 3.5 + 0.5, z = baseZ + (i / 4) * 4.0 + 0.5, y = baseY;
            try {
                net.minecraft.entity.Entity e = (net.minecraft.entity.Entity) classes.get(i).getConstructor(net.minecraft.world.World.class).newInstance(mc.world);
                e.setPositionAndAngles(x, y, z, 180f, 0f);
                mc.world.spawnEntity(e);
                held.add(new Object[]{e, x, (double) y, z});
            } catch (Throwable t) {
                report.append("  ").append(classes.get(i).getSimpleName()).append(": couldn't spawn: ").append(t.getCause() != null ? t.getCause() : t).append('\n');
            }
        }
        look(mc, baseX + 1.5 * 3.5 + 0.5, baseY + 5.5, baseZ - 6.0, 0f, 30f);
        wait = BetaPTConfig.modtestQuick ? 10 : 30;
    }

    // ------------------------------------------------------------------ dimensions (StationAPI)

    private static void dimensionsStart(Minecraft mc) {
        layout.clear(); // the block pages are done: nothing more to hold in place
        report.append("\nDimensions\n");
        List<Object> dims = new ArrayList<>();
        try {
            Class<?> reg = Class.forName("net.modificationstation.stationapi.api.registry.DimensionRegistry");
            Object inst = reg.getField("INSTANCE").get(null);
            for (Object id : (java.util.Set<?>) reg.getMethod("getIds").invoke(inst)) {
                String s = id.toString();
                if (!s.equals("minecraft:overworld") && dimWanted(s)) dims.add(id);
            }
        } catch (ClassNotFoundException e) {
            report.append("  none to visit: switching dimensions needs StationAPI (the modpack has it, the vanilla pack doesn't)\n");
        } catch (Throwable t) {
            report.append("  couldn't list StationAPI's dimensions: ").append(t).append('\n');
        }
        report.append("  found: ").append(dims).append('\n');
        PathTracer.INSTANCE.view = PathTracer.View.VULKAN;
        holdTime = -1;
        // a run that was stopped part way can leave the player in another dimension: start from the overworld,
        // or switching "to" the dimension they're already in goes somewhere else
        if (!dims.isEmpty() && mc.world.dimension.id != 0) steps.add(m -> switchTo(m, overworldId()));
        for (Object dim : dims) {
            String n = dim.toString().replace(':', '-');
            steps.add(m -> switchTo(m, dim));
            steps.add(m -> { if (m.world.dimension.id != lastDimId) arrived(m, dim, 0); else report.append("  ").append(dim).append(": didn't switch\n"); });
            threeShots("dim-" + n, List.of(), false);
            // timed once the world has finished loading in, with leaves Fancy, then Fast where there are leaves to speak of
            steps.add(m -> timing(m, dim + " Vulkan", true, false, null, true));
            steps.add(m -> leafFaces(m));
            steps.add(m -> timing(m, dim + " OpenGL", false, false, null, false));
            steps.add(m -> { if (leafCount >= FEW_LEAVES) timing(m, dim + " Vulkan, Leaves: Fast", true, true, "dim-" + n + "-fastleaves-vk", false); });
            steps.add(m -> { if (leafCount >= FEW_LEAVES) timing(m, dim + " OpenGL, Leaves: Fast", false, true, "dim-" + n + "-fastleaves-gl", false);
                             else report.append("      (Leaves: Fast not timed: hardly any leaves here)\n"); });
            steps.add(m -> PathTracer.INSTANCE.fastLeaves = savedFastLeaves);
            steps.add(m -> mark(dim.toString()));
        }
        if (!dims.isEmpty()) steps.add(m -> switchTo(m, startDimId != null ? startDimId : overworldId())); // home again
    }

    private static int lastDimId;

    /** A step that waits a frame for the dimension switch (and puts itself back until it's done, 10 s at most). */
    private static long switchWaitStart;
    private static Step this_wait() {
        if (switchWaitStart == 0) switchWaitStart = System.nanoTime();
        return m -> {
            if (m.world.dimension.id != 0 && System.nanoTime() - switchWaitStart < 10_000_000_000L) { steps.addFirst(this_wait()); return; }
            switchWaitStart = 0;
            if (m.world.dimension.id != 0) report.append("  couldn't get to the overworld: the test ran where you were\n");
        };
    }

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
        wait = BetaPTConfig.modtestQuick ? 10 : 40; // new world: chunks generate (the timings wait for loading themselves)
    }

    private static void arrived(Minecraft mc, Object dim, int tries) {
        int x = (int) Math.floor(mc.player.x), z = (int) Math.floor(mc.player.z);
        String at = System.getProperty("betapt.modtestAt"); // x,z: look for ground there instead (to repeat someone's view)
        if (at != null) try { String[] xz = at.split(","); x = Integer.parseInt(xz[0].trim()); z = Integer.parseInt(xz[1].trim()); } catch (Exception ignored) {}
        int top = 0, standX = x, standZ = z;
        // somewhere to stand within 64 blocks (the Aether is mostly sky, the Nether has a roof): scanning down from
        // y 120, the first spot with two air blocks over solid ground. Steps of 4, spiralling out.
        // 64 blocks out, then on to 160 through chunks that are already loaded (Skylands islands can be far apart)
        net.minecraft.world.chunk.ChunkSource src = mc.world.getChunkSource();
        search:
        for (int r = 0; r <= 160; r += 4)
            for (int dx = -r; dx <= r; dx += 4)
                for (int dz = -r; dz <= r; dz += 4) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    if (r > 64 && !src.isChunkLoaded((x + dx) >> 4, (z + dz) >> 4)) continue;
                    for (int y = 120; y > 1; y--)
                        if (mc.world.getBlockId(x + dx, y, z + dz) == 0 && mc.world.getBlockId(x + dx, y + 1, z + dz) == 0
                                && mc.world.getBlockId(x + dx, y - 1, z + dz) != 0) { top = y - 1; standX = x + dx; standZ = z + dz; break search; }
                }
        if (top == 0 && tries < 15) {
            // nothing to stand on yet: the dimension may still be generating (Twilight Forest is slow). Wait and look again.
            steps.addFirst(m -> arrived(m, dim, tries + 1));
            wait = 40;
            return;
        }
        if (top == 0) report.append("  ").append(dim).append(": NO GROUND within 64 blocks (160 where loaded) after ").append(tries).append(" tries. ").append(worldDiag(mc)).append('\n');
        else if (tries > 0) report.append("  ").append(dim).append(": ground appeared after ").append(tries).append(" extra waits\n");
        x = standX; z = standZ;
        int y = top > 0 ? top + 1 : 80;
        look(mc, x + 0.5, y + 1.62 + 2, z + 0.5, 30f, 20f); // two blocks up, looking a little down
        report.append(String.format(Locale.ROOT, "  %s: arrived at %d %d %d (ground at %d; %s)%n", dim, x, y, z, top, worldDiag(mc)));
        report.append("      nearby: ").append(nearby(mc, x, y, z)).append('\n');
        wait = BetaPTConfig.modtestQuick ? 3 : 60;
    }

    /** Mobs and other entities within 32 blocks, and blocks within 12 that aren't the usual stone, dirt, netherrack, lava and so on. */
    private static String nearby(Minecraft mc, int x, int y, int z) {
        java.util.Map<String, Integer> ents = new java.util.TreeMap<>(), blocks = new java.util.TreeMap<>();
        for (Object o : mc.world.entities) {
            net.minecraft.entity.Entity e = (net.minecraft.entity.Entity) o;
            if (e == mc.player || Math.abs(e.x - x) > 32 || Math.abs(e.z - z) > 32) continue;
            ents.merge(e.getClass().getSimpleName() + String.format(Locale.ROOT, "@%.0f,%.0f,%.0f", e.x, e.y, e.z), 1, Integer::sum);
        }
        java.util.Set<Integer> usual = java.util.Set.of(0, 1, 2, 3, 4, 7, 8, 9, 10, 11, 12, 13, 17, 18, 31, 32, 37, 38, 39, 40, 78, 79, 81, 82, 83, 86, 87, 88, 89);
        for (int dx = -12; dx <= 12; dx++) for (int dz = -12; dz <= 12; dz++) for (int dy = -12; dy <= 12; dy++) {
            int yy = y + dy;
            if (yy < 0 || yy > 127) continue;
            int id = mc.world.getBlockId(x + dx, yy, z + dz);
            if (usual.contains(id)) continue;
            Block b = id >= 0 && id < Block.BLOCKS.length ? Block.BLOCKS[id] : null;
            blocks.merge(id + (b == null ? "" : " " + b.getClass().getSimpleName() + "/" + b.getTranslationKey()), 1, Integer::sum);
        }
        return "entities " + ents + "; blocks " + blocks;
    }

    /** What the world looks like when there's no ground: which generator, and is the player's chunk loaded and empty. */
    private static String worldDiag(Minecraft mc) {
        StringBuilder b = new StringBuilder();
        try {
            b.append("dimension ").append(mc.world.dimension.getClass().getName());
            for (Class<?> c = mc.world.getClass(); c != null; c = c.getSuperclass())
                for (java.lang.reflect.Field f : c.getDeclaredFields())
                    if (f.getType() == net.minecraft.world.chunk.ChunkSource.class) {
                        f.setAccessible(true);
                        Object src = f.get(mc.world);
                        b.append(", chunks from ").append(src == null ? "null" : src.getClass().getName());
                    }
            int px = (int) Math.floor(mc.player.x), pz = (int) Math.floor(mc.player.z);
            net.minecraft.world.chunk.Chunk ch = mc.world.getChunkFromPos(px, pz);
            int solid = 0;
            for (int i = 0; i < 16; i++) for (int k = 0; k < 16; k++) for (int y = 0; y < 128; y++)
                if (mc.world.getBlockId((px & ~15) + i, y, (pz & ~15) + k) != 0) solid++;
            b.append(", player's chunk ").append(ch == null ? "null" : ch.getClass().getSimpleName()).append(" with ").append(solid).append(" non-air blocks");
        } catch (Throwable t) { b.append(" (diag failed: ").append(t).append(')'); }
        return b.toString();
    }

    private static final List<Double> times = new ArrayList<>();
    private static long lastFrame;

    /**
     * Frame times for one tracer. First waits (up to 20 s) until no chunk has been read or sent for 20 frames
     * in a row: right after arriving, a freshly generated dimension is still loading in, and those frames
     * measure the loading, not the tracer. Then 3 s of frames (4 on quick), with Vulkan's own GPU and CPU
     * times and the OpenGL tracer's stage times beside them.
     */
    /** Leaf faces counted by leafFaces() in the current dimension; below FEW_LEAVES the Fast timings are skipped. */
    private static long leafCount;
    private static final long FEW_LEAVES = 20_000;

    private static void timing(Minecraft mc, String what, boolean vk, boolean fastLeaves, String shotName, boolean firstHere) {
        PathTracer pt = PathTracer.INSTANCE;
        pt.enabled = true;
        pt.hardwareRt = vk;
        pt.view = vk ? PathTracer.View.VULKAN : PathTracer.View.PATH;
        pt.fastLeaves = fastLeaves;
        times.clear();
        lastFrame = 0;
        final long settleStart = System.nanoTime();
        final double[] vkSums = new double[4]; // GPU ms, CPU ms, chunks sent, frames
        final long[] changes0 = new long[4];      // VoxelWorld.CHANGES when the sample started
        Step sample = new Step() {
            long end;
            int quiet, lastSlots = -1;
            double settled = -1;
            boolean loading;
            @Override public void run(Minecraft m) {
                long now = System.nanoTime();
                if (settled < 0) { // still waiting for the world to finish loading in
                    // loaded = no new chunks for a while. Chunks re-read because something in them changed (lava
                    // flowing, fire) don't count: the Nether never stops doing that. For Vulkan, also wait out a
                    // wave of re-sent chunks (switching Leaves re-meshes all of them), not the odd one.
                    int slots = pt.voxels.loadedSlots;
                    boolean busy = slots != lastSlots || (vk && (VkBridge.chunksSent >= 8 || VkBridge.chunksMeshed >= 8));
                    lastSlots = slots;
                    quiet = busy ? 0 : quiet + 1;
                    long most = Long.getLong("betapt.settleSeconds", firstHere ? 8 : 4) * 1_000_000_000L;
                    loading = now - settleStart > most;
                    if (quiet < (firstHere ? 20 : 10) && !loading) { steps.addFirst(this); return; }
                    settled = (now - settleStart) / 1e9;
                    end = now + 2_000_000_000L;
                    System.arraycopy(com.mrmcclean.betapt.render.VoxelWorld.CHANGES, 0, changes0, 0, 4);
                    pt.resetStageWindow();
                    lastFrame = now;
                    steps.addFirst(this);
                    return;
                }
                times.add((now - lastFrame) / 1e6);
                lastFrame = now;
                if (vk) { vkSums[0] += VkBridge.liveGpuMs; vkSums[1] += VkBridge.liveCpuMs; vkSums[2] += VkBridge.chunksSent; vkSums[3]++; }
                if (now < end) { steps.addFirst(this); return; }
                double avg = times.stream().mapToDouble(d -> d).average().orElse(0);
                double worst = times.stream().mapToDouble(d -> d).max().orElse(0);
                report.append(String.format(Locale.ROOT, "  %s: %.2f ms a frame average (%.0f fps), %.1f ms worst, over %d frames; %s%n",
                        what, avg, avg > 0 ? 1000 / avg : 0, worst, times.size(),
                        loading ? String.format(Locale.ROOT, "still loading new chunks after %.0f s", settled) : String.format(Locale.ROOT, "loaded in after %.1f s", settled)));
                if (vk && vkSums[3] > 0)
                    report.append(String.format(Locale.ROOT, "      Vulkan %.2f ms GPU, %.2f ms CPU, %.1f chunks sent a frame%n",
                            vkSums[0] / vkSums[3], vkSums[1] / vkSums[3], vkSums[2] / vkSums[3]));
                else if (!vk) report.append("      GPU: ").append(pt.stageWindowSummary()).append('\n');
                long[] c = com.mrmcclean.betapt.render.VoxelWorld.CHANGES;
                long flagged = c[0] - changes0[0] + c[1] - changes0[1], resent = c[2] - changes0[2], same = c[3] - changes0[3];
                if (flagged + resent + same > 0) // where a stream of re-sent chunks comes from, if there is one
                    report.append(String.format(Locale.ROOT, "      chunks changed in 2 s: %d flagged (%d by block changes, %d by Beta's renderer), %d re-read and sent, %d re-read but the same (skipped)%n",
                            flagged, c[0] - changes0[0], c[1] - changes0[1], resent, same));
                if (shotName != null && (!vk || pt.vkActive)) shot(m, shotName, List.of(), vk ? 2 : 1, false);
            }
        };
        steps.addFirst(sample);
    }

    /**
     * How many leaf faces the Vulkan tracer has to test in the loaded area: Fancy as it used to be (every
     * leaf face not against a solid block), Fancy now (two touching leaf blocks share one two-sided face),
     * and Fast (solid leaves hide each other). Counted from the chunk arrays, using Beta's opaque table for
     * "solid", so it's close to, not exactly, what ChunkMesher makes.
     */
    private static void leafFaces(Minecraft mc) {
        long before = 0, now = 0, fast = 0, other = 0;
        short[] ids = new short[32768];
        byte[] meta = new byte[16384];
        boolean[] opaque = Block.BLOCKS_OPAQUE;
        int[][] dir = {{0, -1, 0}, {0, 1, 0}, {0, 0, -1}, {0, 0, 1}, {-1, 0, 0}, {1, 0, 0}};
        for (int s = 0; s < VoxelSlots.COUNT; s++) {
            net.minecraft.world.chunk.Chunk ch = PathTracer.INSTANCE.voxels.chunkIn(s);
            if (ch == null) continue;
            com.mrmcclean.betapt.render.StationCompat.read(ch, ids, meta);
            for (int i = 0; i < 32768; i++) {
                int id = ids[i] & 0xFFFF;
                if (id != 18 && id != 20) continue;
                int x = i >> 11, z = (i >> 7) & 15, y = i & 127;
                int m = (i & 1) == 0 ? meta[i >> 1] & 15 : meta[i >> 1] >> 4 & 15;
                for (int f = 0; f < 6; f++) {
                    int nx = x + dir[f][0], ny = y + dir[f][1], nz = z + dir[f][2];
                    if (ny < 0) continue;
                    int n = nx < 0 || nz < 0 || nx > 15 || nz > 15 || ny > 127 ? 0 : ids[nx << 11 | nz << 7 | ny] & 0xFFFF;
                    int ni = nx << 11 | nz << 7 | ny;
                    int nm = n == 0 ? -1 : (ni & 1) == 0 ? meta[ni >> 1] & 15 : meta[ni >> 1] >> 4 & 15;
                    boolean solid = n != 0 && n < opaque.length && opaque[n] && n != 18 && n != 20;
                    if (solid) continue;
                    if (id == 20) { other++; continue; }
                    before++;
                    if (!(n == id && nm == m) || (f & 1) == 1) now++;
                    if (n != 18) fast++;
                }
            }
        }
        leafCount = now;
        report.append(String.format(Locale.ROOT, "      leaf faces in the loaded area: Fancy %,d (was %,d before two-sided faces), Fast %,d (solid, no texture test); glass %,d%n",
                now, before, fast, other));
    }
    private static final class VoxelSlots { static final int COUNT = com.mrmcclean.betapt.render.VoxelWorld.SLOTS * com.mrmcclean.betapt.render.VoxelWorld.SLOTS; }

    // ------------------------------------------------------------------ the end

    private static net.minecraft.item.ItemStack savedHand;
    private static boolean savedHideHud, savedBob, savedHardwareRt, savedFastLeaves;
    private static int savedHandMode, savedDifficulty;

    private static double[] startPos;
    private static int startDim;
    private static Object startDimId;
    private static long startTime;

    /** The test moves you around in the air, through dimensions and at night: nothing may hurt you meanwhile. */
    private static void keepAlive(Minecraft mc) {
        if (mc.player == null) return;
        mc.player.health = Math.max(mc.player.health, 20);
        mc.player.fireTicks = 0;
        mc.player.air = 300;
        ((com.mrmcclean.betapt.mixin.EntityAccessor) mc.player).betapt$setFallDistance(0f);
    }

    // ------------------------------------------------------------------ multiplayer (modtest.server)

    private static boolean mp;
    private static int savedSlot;
    private static final List<String> chat = new ArrayList<>();
    private static int chatMark;

    /** Every chat line (ChatCaptureMixin): the server's answers to the test's commands. */
    public static void onChat(String message) {
        if (state != State.RUNNING) return;
        synchronized (chat) {
            // Beta adds a long line, then again in pieces to wrap it: keep the whole line, not the pieces
            if (!chat.isEmpty() && chat.get(chat.size() - 1).startsWith(message)) return;
            chat.add(message);
        }
    }

    private static void command(Minecraft mc, String cmd) {
        synchronized (chat) { chatMark = chat.size(); }
        lastCommand = cmd;
        lastCommandAt = System.nanoTime();
        mc.player.sendChatMessage(cmd);
    }

    private static String lastCommand;
    private static long lastCommandAt;

    /**
     * The server stopped answering and the client gave up (Beta waits 30 s): say so, with the server's words and the
     * last command sent, and end the test. A frozen server usually explains why in its server.log (EE Balance's
     * watchdog writes where its thread was stuck).
     */
    private static void lostConnection(Minecraft mc) {
        StringBuilder why = new StringBuilder();
        if (mc.currentScreen != null)
            for (java.lang.reflect.Field f : mc.currentScreen.getClass().getDeclaredFields())
                if (f.getType() == String.class && !java.lang.reflect.Modifier.isStatic(f.getModifiers()))
                    try {
                        f.setAccessible(true);
                        Object v = f.get(mc.currentScreen);
                        if (v != null && !v.toString().isBlank()) why.append(why.length() > 0 ? ": " : "").append(net.minecraft.client.resource.language.TranslationStorage.getInstance().get(v.toString()));
                    } catch (Throwable ignored) {}
        report.append("\nLOST THE CONNECTION to the server");
        if (why.length() > 0) report.append(" (").append(why).append(')');
        report.append('\n');
        if (lastCommand != null)
            report.append(String.format(Locale.ROOT, "  last command: %s, sent %.0f s before%n", lastCommand, (System.nanoTime() - lastCommandAt) / 1e9));
        report.append("  steps not run: ").append(steps.size()).append('\n');
        report.append("  A server that stops answering for 30 s drops you. Its server.log says why: look for \"[EE Balance] Server tick stuck\".\n");
        steps.clear();
        BetaPT.LOGGER.warn("Modpack test: lost the connection to the server ({}); last command {}", why, lastCommand);
        finish(mc);
    }

    /** Waits (up to seconds) for a chat line containing text since the last command, and reports it after the label. */
    private static void expect(String text, String label, int seconds) {
        final long until = System.nanoTime() + seconds * 1_000_000_000L;
        steps.addFirst(new Step() {
            @Override public void run(Minecraft m) {
                String found = null;
                synchronized (chat) {
                    for (int i = chatMark; i < chat.size(); i++) if (chat.get(i).contains(text)) { found = chat.get(i); break; }
                }
                if (found == null && System.nanoTime() < until) { steps.addFirst(this); return; }
                report.append("  ").append(label).append(found != null ? found.replaceAll("\u00a7.", "") : "NO ANSWER in " + seconds + " s (server busy or frozen, not an op, or no EE Balance on the server?)").append('\n');
            }
        });
    }

    /** Like expect, but reports every line with that text the answer brought (/pt tps answers in several). */
    private static void expectAll(String text, String label, int seconds) {
        final long until = System.nanoTime() + seconds * 1_000_000_000L;
        steps.addFirst(new Step() {
            long settle;
            @Override public void run(Minecraft m) {
                List<String> found = new ArrayList<>();
                synchronized (chat) { for (int i = chatMark; i < chat.size(); i++) if (chat.get(i).contains(text)) found.add(chat.get(i).replaceAll("\u00a7.", "")); }
                if (found.isEmpty() && System.nanoTime() < until) { steps.addFirst(this); return; }
                if (!found.isEmpty() && settle == 0) { settle = System.nanoTime() + 500_000_000L; steps.addFirst(this); return; } // the rest of its lines
                if (!found.isEmpty() && System.nanoTime() < settle) { steps.addFirst(this); return; }
                if (found.isEmpty()) report.append("  ").append(label).append("NO ANSWER in ").append(seconds).append(" s\n");
                for (String f : found) report.append("  ").append(label).append(f).append('\n');
            }
        });
    }

    /** Runs check every frame until it returns a report line (or null on time out after seconds, then timeout is reported). */
    private interface Check { String run(Minecraft m, double secs); }
    private static Step poll(int seconds, String timeout, Check check) {
        return new Step() {
            long t0;
            @Override public void run(Minecraft m) {
                if (t0 == 0) t0 = System.nanoTime();
                double secs = (System.nanoTime() - t0) / 1e9;
                String line = m.world != null && m.player != null ? check.run(m, secs) : null;
                if (line == null && secs < seconds) { steps.addFirst(this); return; }
                report.append("  ").append(line != null ? line : timeout).append('\n');
            }
        };
    }

    /** True if a chat line since the last command contains this text. */
    private static boolean chatHas(String text) {
        synchronized (chat) { for (int i = chatMark; i < chat.size(); i++) if (chat.get(i).contains(text)) return true; }
        return false;
    }

    /**
     * The pack server's optional features (EE Balance: anticheat, factions, Essentials-style commands), each turned on
     * in server.properties, tried by an op with the commands a player types. One player, so what needs two (/tpa, a
     * faction keeping others out) isn't covered.
     */
    /** A player by name in the client's world, or null. */
    private static net.minecraft.entity.player.PlayerEntity playerNamed(Minecraft mc, String name) {
        for (Object o : mc.world.players)
            if (o instanceof net.minecraft.entity.player.PlayerEntity pl && name.equalsIgnoreCase(pl.name)) return pl;
        return null;
    }

    /** Repeats until done() says so or seconds pass; then report(ok). */
    private static void until(int seconds, java.util.function.Predicate<Minecraft> done, java.util.function.BiConsumer<Minecraft, Boolean> then) {
        steps.add(new Step() {
            long end;
            @Override public void run(Minecraft m) {
                if (end == 0) end = System.nanoTime() + seconds * 1_000_000_000L;
                boolean ok = done.test(m);
                if (!ok && System.nanoTime() < end) { steps.addFirst(this); wait = 5; return; }
                then.accept(m, ok);
            }
        });
    }

    /**
     * -Dbetapt.mpSecond: the second player of the two-player test (another client, a non-op). It answers what the
     * first one (-Dbetapt.mpTwo) asks (make it an op too: Beta keeps non-ops from building within 16 blocks of the
 * spawn point, where the test runs, so it doesn't drown somewhere random): accepts teleport requests and faction invites, and on a whispered
     * "[test] dig x y z" or "[test] hit name" breaks that block or hits that player. "[test] quit" ends it.
     */
    private static void mpSecond() {
        report.append("\nSecond player (answers the first)\n");
        steps.add(new Step() {
            long end;
            int seen;
            @Override public void run(Minecraft m) {
                if (end == 0) { end = System.nanoTime() + 900_000_000_000L; synchronized (chat) { seen = chat.size(); } }
                List<String> lines;
                synchronized (chat) { lines = new ArrayList<>(chat.subList(Math.min(seen, chat.size()), chat.size())); seen = chat.size(); }
                for (String raw : lines) {
                    String c = raw.replaceAll("\u00a7.", "");
                    if (c.contains("wants to come to you") || c.contains("asks you to come to them")) {
                        m.player.sendChatMessage("/tpaccept"); report.append("  accepted: ").append(c).append('\n');
                    }
                    int j = c.indexOf("/f join ");
                    if (c.contains("invited you to the faction") && j >= 0) {
                        m.player.sendChatMessage(c.substring(j).trim()); report.append("  joined: ").append(c).append('\n');
                    }
                    int t = c.indexOf("[test] ");
                    if (t < 0) continue;
                    String[] a = c.substring(t + 7).trim().split(" +");
                    try {
                        switch (a[0]) {
                            case "dig" -> {
                                int x = Integer.parseInt(a[1]), y = Integer.parseInt(a[2]), z = Integer.parseInt(a[3]);
                                m.getNetworkHandler().sendPacket(new net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket(0, x, y, z, 1));
                                m.getNetworkHandler().sendPacket(new net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket(2, x, y, z, 1));
                                report.append("  dug at ").append(x).append(' ').append(y).append(' ').append(z).append('\n');
                            }
                            case "hit" -> {
                                net.minecraft.entity.player.PlayerEntity target = playerNamed(m, a[1]);
                                if (target != null) m.interactionManager.attackEntity(m.player, target);
                                report.append("  hit ").append(a[1]).append(target == null ? " (not in sight)" : "").append('\n');
                            }
                            case "cmd" -> { // a chat command the first player wants typed here
                                String cmd = c.substring(c.indexOf("[test] cmd ") + 11).trim();
                                m.player.sendChatMessage(cmd); report.append("  typed ").append(cmd).append('\n');
                            }
                            case "quit" -> { report.append("  told to stop\n"); return; }
                            default -> {}
                        }
                    } catch (Throwable e) { report.append("  couldn't do ").append(c).append(": ").append(e).append('\n'); }
                }
                if (System.nanoTime() < end) { steps.addFirst(this); wait = 2; }
            }
        });
    }

    /**
     * -Dbetapt.mpTwo (with mpFeatures, as an op): the server features that need two players, with a second client
     * (-Dbetapt.mpSecond) on the server as "Second". Away from spawn protection: /tpahere brings the other player,
     * a stranger can't break blocks on your faction's land but a member can, members can't hurt each other
     * (factions-friendly-fire=false) and a stranger can (pvp=true).
     */
    private static void mpTwoPlayers() {
        String other = System.getProperty("betapt.mpOther", "Second");
        report.append("\nTwo players (with ").append(other).append(")\n");
        final int[] pos = new int[3];
        final int[] hp = new int[1];
        until(180, m -> playerNamed(m, other) != null, (m, ok) -> { report.append(ok ? "  PASS " : "  PROBLEM ").append(other).append(ok ? " is on the server\n" : " never came online (3 min)\n"); if (!ok) steps.clear(); });
        steps.add(m -> command(m, "/tpahere " + other));
        until(30, m -> { var o = playerNamed(m, other); return o != null && Math.abs(o.x - m.player.x) + Math.abs(o.z - m.player.z) < 5; },
                (m, ok) -> report.append(ok ? "  PASS /tpahere: " + other + " accepted and arrived beside you\n" : "  PROBLEM /tpahere: " + other + " didn't arrive (30 s)\n"));
        steps.add(m -> { command(m, "/f create TwoFac"); wait = 20; });
        steps.add(m -> { command(m, "/f claim"); expect("Claimed this chunk", "claim for the two-player test: ", 6); });
        steps.add(m -> {
            pos[0] = (int) Math.floor(m.player.x) + 1; pos[1] = (int) Math.floor(m.player.boundingBox.minY); pos[2] = (int) Math.floor(m.player.z);
            command(m, "/pt setblock " + pos[0] + " " + (pos[1] - 1) + " " + pos[2] + " 1"); wait = 10; // stone under the torch
        });
        steps.add(m -> { command(m, "/pt setblock " + pos[0] + " " + pos[1] + " " + pos[2] + " 50"); wait = 40; });

        steps.add(m -> { command(m, "/msg " + other + " [test] dig " + pos[0] + " " + pos[1] + " " + pos[2]); wait = 80; });
        steps.add(m -> report.append(m.world.getBlockId(pos[0], pos[1], pos[2]) == 50 ? "  PASS a stranger can't break a block on your faction's land (the torch is still there)\n"
                : "  PROBLEM a stranger broke a block on your faction's land (block " + m.world.getBlockId(pos[0], pos[1], pos[2]) + ")\n"));
        steps.add(m -> { command(m, "/f invite " + other); wait = 80; });
        steps.add(m -> { command(m, "/f info"); expect(other.toLowerCase(Locale.ROOT), "members after the invite: ", 6); });
        steps.add(m -> { command(m, "/msg " + other + " [test] dig " + pos[0] + " " + pos[1] + " " + pos[2]); wait = 80; });
        steps.add(m -> report.append(m.world.getBlockId(pos[0], pos[1], pos[2]) != 50 ? "  PASS a member can break blocks on the faction's land\n"
                : "  PROBLEM a member couldn't break the torch (or the dig didn't reach the server)\n"));
        steps.add(m -> { hp[0] = m.player.health; command(m, "/msg " + other + " [test] hit " + m.player.name); wait = 60; });
        steps.add(m -> report.append(m.player.health >= hp[0] ? "  PASS faction members can't hurt each other (health " + hp[0] + " to " + m.player.health + ")\n"
                : "  PROBLEM a faction member hurt you (health " + hp[0] + " to " + m.player.health + ")\n"));
        steps.add(m -> { command(m, "/f kick " + other); wait = 40; });
        steps.add(m -> { command(m, "/tpahere " + other); wait = 120; }); // beside you again, in plain sight (a hit needs line of sight)
        // watched as it lands: with spawn-monsters=false the server is on Peaceful, which heals a heart a second
        steps.add(m -> { hp[0] = m.player.health; command(m, "/msg " + other + " [test] hit " + m.player.name); });
        until(8, m -> m.player.health < hp[0], (m, ok) -> report.append(ok ? "  PASS a player outside your faction can hurt you (pvp on; health " + hp[0] + " to " + m.player.health + ")\n"
                : "  PROBLEM a stranger's hit did nothing (health " + hp[0] + ", armour " + armour(m) + "; pvp off, or the hit didn't reach?)\n"));
        // faction wars (faction-wars=true): the other player's faction at war with yours may break blocks in your land
        steps.add(m -> { command(m, "/msg " + other + " [test] cmd /f create SecondFac"); wait = 60; });
        steps.add(m -> { command(m, "/f war SecondFac"); expect("at war with", "f war: ", 6); });
        steps.add(m -> { command(m, "/pt setblock " + pos[0] + " " + pos[1] + " " + pos[2] + " 50"); wait = 40; });
        steps.add(m -> { command(m, "/msg " + other + " [test] dig " + pos[0] + " " + pos[1] + " " + pos[2]); wait = 80; });
        steps.add(m -> report.append(m.world.getBlockId(pos[0], pos[1], pos[2]) != 50 ? "  PASS faction wars: a faction at war with yours can break blocks in your land\n"
                : "  PROBLEM faction wars: the other faction couldn't break the torch in your land (faction-wars off?)\n"));
        steps.add(m -> { command(m, "/f peace SecondFac"); wait = 20; });
        steps.add(m -> { command(m, "/msg " + other + " [test] cmd /f peace TwoFac"); wait = 60; });
        steps.add(m -> { command(m, "/pt setblock " + pos[0] + " " + pos[1] + " " + pos[2] + " 50"); wait = 40; });
        steps.add(m -> { command(m, "/msg " + other + " [test] dig " + pos[0] + " " + pos[1] + " " + pos[2]); wait = 80; });
        steps.add(m -> report.append(m.world.getBlockId(pos[0], pos[1], pos[2]) == 50 ? "  PASS faction wars: after peace your land is protected again\n"
                : "  PROBLEM faction wars: after peace the other faction still broke the torch\n"));
        steps.add(m -> { command(m, "/msg " + other + " [test] cmd /f disband"); wait = 20; });
        steps.add(m -> { command(m, "/f disband"); wait = 20; });
        steps.add(m -> { command(m, "/msg " + other + " [test] quit"); wait = 20; });
    }

    private static void mpFeatures() {
        if (Boolean.getBoolean("betapt.mpSecond")) { mpSecond(); return; }
        report.append("\nServer features\n");
        String[][] tries = {
                {"/endgame reload", "End game:", "endgame reload: "}, {"/goals", "Your goals", "goals: "}, {"/goals top", "Goals reached", "goals top: "},
                {"/worldamounts", "This world's amounts", "worldamounts: "}, {"/timber sneak", "only while you sneak", "timber sneak: "}, {"/timber always", "Timber: always", "timber always: "},
                {"/motd", "Welcome", "motd: "}, {"/sethome h1", "Home h1 set", "sethome: "}, {"/homes", "Homes (1/", "homes: "},
                {"/setwarp w1", "Warp w1 set", "setwarp: "}, {"/warps", "Warps:", "warps: "},
                {"/msg Tester hello", "[you -> Tester] ", "msg: "}, {"/back", "Nowhere to go back", "back with nowhere to go: "},
                {"/f create TestFac", "Made the faction TestFac", "f create: "}, {"/f claim", "Claimed this chunk", "f claim: "},
                {"/f claim", "yours already", "f claim again: "}, {"/f info", "leader tester", "f info: "},
                {"/f map", "Map (north up)", "f map: "}, {"/f sethome", "set TestFac's home", "f sethome: "},
                {"/f unclaim", "free land again", "f unclaim: "}, {"/f disband", "was disbanded", "f disband: "},
                {"/anticheat status", "[Anticheat] ", "anticheat status: "}, {"/delhome h1", "Home h1 deleted", "delhome: "},
                {"/delwarp w1", "Warp w1 deleted", "delwarp: "},
        };
        if (Boolean.getBoolean("betapt.mpAnticheat")) { // a hacked client's digging out of reach: kicked, then banned for a while
            steps.add(m -> {
                for (int i = 0; i < 6; i++)
                    m.getNetworkHandler().sendPacket(new net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket(0, (int) m.player.x + 60, 64, (int) m.player.z, 1));
                wait = 60;
            });
            steps.add(m -> report.append("  PROBLEM: six digs 60 blocks away and the server didn't kick\n"));
            return;
        }
        for (String[] t : tries) steps.add(m -> { command(m, t[0]); expect(t[1], t[2], 6); wait = 6; });
        steps.add(m -> { command(m, "/sethome back1"); expect("Home back1 set", "sethome: ", 6); wait = 6; });
        steps.add(m -> { command(m, "/pt go 3 3"); expect("pt go", "moved away: ", 30); wait = 60; });
        for (String[] t : new String[][]{{"/home back1", "home"}, {"/spawn", "spawn"}, {"/back", "back"}}) {
            steps.add(m -> { command(m, t[0]); wait = 140; }); // 3 s delay, and the server's chat comes back
            steps.add(m -> {
                StringBuilder b = new StringBuilder();
                synchronized (chat) { for (int i = chatMark; i < chat.size(); i++) b.append(" | ").append(chat.get(i).replaceAll("\u00a7.", "")); }
                report.append("  ").append(t[1]).append(": ").append(b.length() == 0 ? "NO ANSWER" : b.toString()).append('\n');
            });
        }
        steps.add(m -> { command(m, "/delhome back1"); wait = 6; });
        if (Boolean.getBoolean("betapt.mpTwo")) mpTwoPlayers();
    }

    private static void serverHealth(String label) {
        steps.add(m -> { if (packServer()) { command(m, "/pt tps"); expectAll("pt tps", label, 10); } });
    }

    /** True once the server answered /pt heldlight: it runs the modpack's EE Balance (a plain Beta server doesn't). */
    private static boolean packServer() {
        synchronized (chat) { for (String c : chat) if (c.contains("pt heldlight:")) return true; }
        return false;
    }

    /**
     * Modded blocks over multiplayer: ops place a row of the pack's solid modded blocks (two from each mod, eight
     * at most; nothing explosive) four blocks ahead with /pt setblock, the test checks the client got every one,
     * shoots them in both tracers, then puts back what was there.
     */
    private static final List<int[]> mpRow = new ArrayList<>(); // x, y, z, id, old id, old meta
    /** Entity-list id to the class the client should get: the Aether's bosses and mini cloud (never tracked before
     *  the pack's fix) and both fireballs (they crashed servers). */
    private static final java.util.Map<String, String> MP_ENTITIES = new java.util.LinkedHashMap<>();
    static {
        MP_ENTITIES.put("aether:FireMonster", "EntityFireMonster");
        MP_ENTITIES.put("aether:Slider", "EntitySlider");
        MP_ENTITIES.put("aether:Minicloud", "EntityMiniCloud");
        MP_ENTITIES.put("aether:FiroBall", "EntityFiroBall");
        MP_ENTITIES.put("aetherex:FiroBallEx", "EntityFiroBallEx");
    }
    private static final java.util.Set<String> mpSeen = new java.util.TreeSet<>();
    private static void mpModdedRow(Minecraft mc, boolean cmdOnly) {
        mpRow.clear();
        java.util.Map<String, Integer> perMod = new java.util.HashMap<>();
        java.util.regex.Pattern unsafe = java.util.regex.Pattern.compile("(?i)explos|nuke|tnt|reactor|portal|fluid|liquid|oil|fire|bomb|mine");
        int fx = (int) Math.floor(mc.player.x), fy = (int) Math.floor(mc.player.boundingBox.minY), fz = (int) Math.floor(mc.player.z);
        for (int id = VANILLA_BLOCKS; id < Block.BLOCKS.length && mpRow.size() < 8; id++) {
            Block b = Block.BLOCKS[id];
            // plain cubes only: a block with its own renderer can need a particular meta (RedPower's crash on 0)
            if (b == null) continue;
            int rt;
            try { rt = b.getRenderType(); } catch (Throwable t) { continue; }
            if (rt != 0 || b == null || id >= Block.BLOCKS_OPAQUE.length || !Block.BLOCKS_OPAQUE[id] || unsafe.matcher(b.getClass().getName()).find()) continue;
            String mod = ModInterop.modOf(b);
            if (perMod.merge(mod, 1, Integer::sum) > 2) continue;
            int x = fx - 3 + mpRow.size(), y = Math.min(fy + 1, 126), z = fz + 4;
            mpRow.add(new int[]{x, y, z, id, mc.world.getBlockId(x, y, z), mc.world.getBlockMeta(x, y, z)});
        }
        if (mpRow.isEmpty()) { report.append("  no modded solid blocks to place\n"); return; }
        lockYaw = 0f; lockPitch = 12f;
        int mark;
        synchronized (chat) { mark = chat.size(); }
        for (int[] r : mpRow) command(mc, "/pt setblock " + r[0] + " " + r[1] + " " + r[2] + " " + r[3]);
        synchronized (chat) { chatMark = mark; } // every answer counts, not just the last one's
        steps.addFirst(poll(15, "modded blocks: NOT ALL ARRIVED in 15 s", (m, secs) -> {
            // done when every block is here, or the server said it hasn't got it (a client-only block)
            int ok = 0, missing = 0;
            StringBuilder names = new StringBuilder(), notOnServer = new StringBuilder(), wrong = new StringBuilder();
            for (int[] r : mpRow) {
                boolean none = chatHas("no block " + r[3] + " ");
                int got = m.world.getBlockId(r[0], r[1], r[2]);
                if (got == r[3]) { ok++; names.append(names.length() > 0 ? ", " : "").append(name(r[3])); }
                else if (none) { missing++; notOnServer.append(' ').append(r[3]).append(' ').append(name(r[3])).append(';'); }
                else wrong.append(' ').append(r[3]).append(' ').append(name(r[3])).append(" (client sees ").append(got).append(");");
            }
            if (ok + missing < mpRow.size() && secs < 15) return null;
            String line = String.format(Locale.ROOT, "modded blocks: %d of %d arrived after %.1f s (%s)", ok, mpRow.size(), secs, trim(names.toString(), 140));
            if (missing > 0) line += "\n  not on this server (the client has them, the server doesn't):" + notOnServer;
            if (wrong.length() > 0) line += "\n  DIDN'T ARRIVE:" + wrong;
            return line;
        }));
        if (!cmdOnly) {
            List<Step> shots = new ArrayList<>();
            shots.add(m -> { PathTracer.INSTANCE.enabled = true; PathTracer.INSTANCE.hardwareRt = true; PathTracer.INSTANCE.view = PathTracer.View.VULKAN; wait = q(SETTLE + 8); });
            shots.add(m -> shot(m, PathTracer.INSTANCE.vkActive ? "mp-modded-vk" : "mp-modded-vk-unavailable", List.of(), 2, false));
            shots.add(m -> { PathTracer.INSTANCE.hardwareRt = false; PathTracer.INSTANCE.view = PathTracer.View.PATH; wait = q(SETTLE); });
            shots.add(m -> shot(m, "mp-modded-gl", List.of(), 1, false));
            shots.add(m -> { PathTracer.INSTANCE.hardwareRt = true; PathTracer.INSTANCE.view = PathTracer.View.VULKAN; });
            // after the arrival check (which is first in the queue now)
            Step arrival = steps.pollFirst();
            for (int i = shots.size() - 1; i >= 0; i--) steps.addFirst(shots.get(i));
            steps.addFirst(arrival);
        }
    }
    private static void mpModdedRowBack(Minecraft mc) {
        for (int[] r : mpRow) command(mc, "/pt setblock " + r[0] + " " + r[1] + " " + r[2] + " " + r[4] + " " + r[5]);
        steps.addFirst(poll(15, "put back: NOT ALL in 15 s", (m, secs) -> {
            for (int[] r : mpRow) if (m.world.getBlockId(r[0], r[1], r[2]) != r[4]) return null;
            return String.format(Locale.ROOT, "put back what was there after %.1f s", secs);
        }));
    }

    /** Light and weather sync: a torch placed and taken away by the server, then rain started and stopped. */
    private static int[] mpTorch; // x, y, z
    private static boolean isOpaque(int id) { return id > 0 && id < Block.BLOCKS_OPAQUE.length && Block.BLOCKS_OPAQUE[id]; }
    private static int lightsBefore;
    private static void mpTorchPlace(Minecraft mc) {
        int fx = (int) Math.floor(mc.player.x), fy = (int) Math.floor(mc.player.boundingBox.minY), fz = (int) Math.floor(mc.player.z);
        mpTorch = null;
        for (int[] r : mpRow) // on a block of the modded row that arrived
            if (mpTorch == null && mc.world.getBlockId(r[0], r[1], r[2]) == r[3] && r[1] < 126 && mc.world.getBlockId(r[0], r[1] + 1, r[2]) == 0
                    && mc.world.getBlockId(r[0] + 1, r[1] + 1, r[2]) == 0)
                mpTorch = new int[]{r[0], r[1] + 1, r[2]};
        if (mpTorch == null)
        search:
        for (int r = 2; r <= 6; r++) for (int dx = -r; dx <= r; dx++) for (int dz = -r; dz <= r; dz++) for (int dy = -2; dy <= 2; dy++) {
            if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
            int x = fx + dx, y = fy + dy, z = fz + dz;
            if (mc.world.getBlockId(x, y, z) == 0 && mc.world.getBlockId(x + 1, y, z) == 0 && isOpaque(mc.world.getBlockId(x, y - 1, z))) { mpTorch = new int[]{x, y, z}; break search; }
        }
        if (mpTorch == null) { report.append("  torch: no open spot on solid ground ahead to put one\n"); return; }
        int before = mc.world.getBrightness(net.minecraft.world.LightType.BLOCK, mpTorch[0] + 1, mpTorch[1], mpTorch[2]);
        lightsBefore = PathTracer.INSTANCE.voxels.lightCount;
        command(mc, "/pt setblock " + mpTorch[0] + " " + mpTorch[1] + " " + mpTorch[2] + " 50 5");
        steps.addFirst(poll(10, "torch: NOT on the client after 10 s", (m, secs) -> {
            int l = m.world.getBrightness(net.minecraft.world.LightType.BLOCK, mpTorch[0] + 1, mpTorch[1], mpTorch[2]);
            if (m.world.getBlockId(mpTorch[0], mpTorch[1], mpTorch[2]) != 50 || l < 12) return null;
            return String.format(Locale.ROOT, "torch placed by the server: on the client after %.1f s, block light beside it %d (was %d)", secs, l, before);
        }));
    }
    private static void mpTorchRemove(Minecraft mc) {
        if (mpTorch == null) return;
        report.append(String.format(Locale.ROOT, "  path tracer light list: %d with the torch (%d before)%n", PathTracer.INSTANCE.voxels.lightCount, lightsBefore));
        command(mc, "/pt setblock " + mpTorch[0] + " " + mpTorch[1] + " " + mpTorch[2] + " 0");
        steps.addFirst(poll(10, "torch removed: light NOT back down after 10 s", (m, secs) -> {
            int l = m.world.getBrightness(net.minecraft.world.LightType.BLOCK, mpTorch[0] + 1, mpTorch[1], mpTorch[2]);
            if (m.world.getBlockId(mpTorch[0], mpTorch[1], mpTorch[2]) != 0 || l >= 12) return null;
            return String.format(Locale.ROOT, "torch removed: gone after %.1f s, block light beside it back to %d", secs, l);
        }));
    }

    /** Travel: the server moves you somewhere new; how long until the ground, then the whole view, arrives. */
    private static double[] travelFrom;
    private static String travelGo;
    private static void mpTravel(Minecraft mc, boolean cmdOnly) {
        travelFrom = new double[]{mc.player.x, mc.player.z};
        int dz = (int) ((System.currentTimeMillis() / 60000L) % 21L) * 64 - 640; // somewhere new most runs
        travelGo = "300 " + dz;
        command(mc, "/pt go " + travelGo);
        expect("pt go", "/pt go " + travelGo + ": ", 30);
        steps.add(poll(40, "new ground: NOT LOADED in 40 s", new Check() {
            double ground = -1;
            @Override public String run(Minecraft m, double secs) {
                if (Math.abs(m.player.x - travelFrom[0]) < 200) return null; // not moved yet
                if (ground < 0 && blocksAround(m) > 0) ground = secs;
                if (ground < 0) return null;
                int cx = (int) Math.floor(m.player.x) >> 4, cz = (int) Math.floor(m.player.z) >> 4, in = 0;
                for (int i = -4; i <= 4; i++) for (int j = -4; j <= 4; j++) if (m.world.getChunkSource().isChunkLoaded(cx + i, cz + j)) in++;
                if (in < 73) return null; // 90% of the 9 x 9 chunks around
                return String.format(Locale.ROOT, "new ground: under you after %.1f s, 9 x 9 chunks around after %.1f s", ground, secs);
            }
        }));
        if (!cmdOnly) steps.add(m -> timing(m, "new ground Vulkan", true, false, null, true));
        serverHealth("server after new ground: ");
        steps.add(m -> { command(m, "/pt go -300 " + (-Integer.parseInt(travelGo.split(" ")[1]))); expect("pt go", "back: ", 30); });
        steps.add(poll(40, "back: ground NOT LOADED in 40 s", (m, secs) ->
                Math.abs(m.player.x - travelFrom[0]) > 20 || blocksAround(m) == 0 ? null : String.format(Locale.ROOT, "back: ground under you after %.1f s", secs)));
    }

    /** Around the player, how many blocks aren't air (the server has sent the world here). */
    private static int blocksAround(Minecraft mc) {
        int x = (int) Math.floor(mc.player.x), y = (int) Math.floor(mc.player.y), z = (int) Math.floor(mc.player.z), n = 0;
        for (int dx = -8; dx < 8; dx++) for (int dz = -8; dz < 8; dz++) for (int dy = -8; dy < 8; dy++)
            if (y + dy >= 0 && y + dy < 128 && mc.world.getBlockId(x + dx, y + dy, z + dz) != 0) n++;
        return n;
    }

    /** Waits for the world around the player (up to 30 s); with a dimension name, first for the switch to happen. */
    private static void arrive(String dim, int fromDim) {
        final long t0 = System.nanoTime();
        steps.addFirst(new Step() {
            @Override public void run(Minecraft m) {
                boolean already;
                synchronized (chat) { already = chat.subList(Math.min(chatMark, chat.size()), chat.size()).stream().anyMatch(c -> c.contains("already in")); }
                boolean switched = dim == null || already || (m.world != null && m.world.dimension.id != fromDim);
                boolean world = m.world != null && m.player != null && m.currentScreen == null && blocksAround(m) > 0;
                if (!(switched && world) && System.nanoTime() - t0 < 30_000_000_000L) { steps.addFirst(this); return; }
                double secs = (System.nanoTime() - t0) / 1e9;
                if (m.player == null || m.world == null) { report.append("  ").append(dim).append(": no world after 30 s\n"); return; }
                report.append(String.format(Locale.ROOT, "  %s: %s after %.1f s at %d %d %d, dimension %d, %d of 4096 blocks around not air, %d entities%n",
                        dim == null ? "spawn" : dim, switched ? "arrived" : "DIDN'T SWITCH", secs, (int) m.player.x, (int) m.player.y, (int) m.player.z,
                        m.world.dimension.id, blocksAround(m), m.world.entities.size()));
                look(m, m.player.x, m.player.y, m.player.z, m.player.yaw, 20f);
                wait = q(20);
            }
        });
    }

    /** Modded blocks and block entities the server sent near the player, and what the tracer made of them. */
    private static void mpBlocks(Minecraft mc) {
        int x = (int) Math.floor(mc.player.x), z = (int) Math.floor(mc.player.z);
        java.util.Map<String, Integer> byMod = new java.util.TreeMap<>(), bes = new java.util.TreeMap<>();
        for (int dx = -48; dx <= 48; dx++) for (int dz = -48; dz <= 48; dz++) {
            if (!mc.world.getChunkSource().isChunkLoaded((x + dx) >> 4, (z + dz) >> 4)) continue;
            for (int y = 0; y < 128; y++) {
                int id = mc.world.getBlockId(x + dx, y, z + dz);
                if (id >= VANILLA_BLOCKS && id < Block.BLOCKS.length && Block.BLOCKS[id] != null) byMod.merge(ModInterop.modOf(Block.BLOCKS[id]), 1, Integer::sum);
            }
        }
        for (Object o : mc.world.blockEntities) bes.merge(o.getClass().getSimpleName(), 1, Integer::sum);
        int players = 0, mobs = 0;
        for (Object o : mc.world.entities) { if (o instanceof net.minecraft.entity.player.PlayerEntity) players++; else if (o instanceof net.minecraft.entity.LivingEntity) mobs++; }
        report.append("  modded blocks within 48 blocks: ").append(byMod.isEmpty() ? "none (build some near spawn to test them)" : byMod.toString()).append('\n');
        report.append("  block entities: ").append(bes).append('\n');
        report.append("  players ").append(players).append(", mobs ").append(mobs).append("; traced boxes ").append(com.mrmcclean.betapt.render.EntityCapture.lastUploadedCount())
                .append(" (block entity renderers traced: ").append(com.mrmcclean.betapt.render.BlockTable.BER_IDS.size()).append(" kinds)\n");
    }

    /** Selects the hotbar slot holding this item (or an empty one for 0); false if there's none. */
    private static boolean select(Minecraft mc, int itemId) {
        for (int i = 0; i < 9; i++) {
            net.minecraft.item.ItemStack s = mc.player.inventory.main[i];
            if (itemId == 0 ? s == null : s != null && s.itemId == itemId) { mc.player.inventory.selectedSlot = i; return true; }
        }
        return false;
    }

    /** The multiplayer test: on the server in modtest.server, as an op. */
    /** A wait in frames, short on a quick run (a slow machine: a frame can take a second). */
    private static int q(int frames) { return BetaPTConfig.modtestQuick ? Math.min(frames, 3) : frames; }

    private static void mpStart(Minecraft mc) {
        // -Dbetapt.mpCommandsOnly: just the server side (commands, held light, dimensions), Beta's renderer, no shots or
        // timings (for a machine too slow to keep a connection alive while path tracing)
        boolean cmdOnly = Boolean.getBoolean("betapt.mpCommandsOnly");
        if (cmdOnly) PathTracer.INSTANCE.enabled = false;
        report.append("Multiplayer test on ").append(BetaPTConfig.modtestServer).append(" as ").append(mc.player.name).append('\n');
        if (Boolean.getBoolean("betapt.mpFeatures")) { mpFeatures(); return; } // just the pack server's optional features
        partStart = System.nanoTime();
        String me = mc.player.name;
        long day = startTime - startTime % 24000;
        report.append("\nServer\n");
        arrive(null, 0);
        steps.add(m -> { command(m, "/pt heldlight"); expect("pt heldlight", "pack commands (/pt, needs EE Balance on the server): ", 10); });
        steps.add(m -> { command(m, "/time set " + (day + 6000)); expect("time", "op commands (/time set): ", 10); });
        steps.add(m -> wait = q(40));
        if (!cmdOnly) threeShots("mp-spawn", List.of(), false);
        if (!cmdOnly) steps.add(m -> timing(m, "spawn Vulkan", true, false, null, true));
        if (!cmdOnly) steps.add(m -> timing(m, "spawn OpenGL", false, false, null, false));
        steps.add(ModTest::mpBlocks);
        serverHealth("");
        steps.add(m -> mark("server and spawn"));
        // a plain Beta server (the vanilla pack's, or any without EE Balance): the rest needs the /pt commands
        steps.add(m -> {
            if (packServer()) return;
            steps.clear();
            report.append("\nThis server has no EE Balance (a plain Beta server, fine for the vanilla pack): the held torch, modded block,\n"
                    + "sync, travel and dimension parts need its /pt commands, so they were skipped. Joining, the time of day and the\n"
                    + "tracer timings above are what a plain server can show.\n");
        });

        steps.add(m -> report.append("\nHeld torch\n"));
        steps.add(m -> { if (!select(m, 50)) { command(m, "/pt give 50"); expect("pt give", "", 10); } });
        steps.add(new Step() { // the torch arrives from the server: wait up to 15 s for it (from when this step starts)
            long until;
            @Override public void run(Minecraft m) {
                if (until == 0) until = System.nanoTime() + 15_000_000_000L;
                if (select(m, 50)) return;
                if (System.nanoTime() < until) { steps.addFirst(this); return; }
                report.append("  no torch in the hotbar 15 s after /pt give (hotbar full, or the server is slow?)\n");
            }
        });
        steps.add(m -> { command(m, "/time set " + (day + 18000)); wait = q(80); }); // midnight
        steps.add(m -> { command(m, "/pt heldlight"); expect("pt heldlight", "torch in hand: ", 10); });
        steps.add(m -> report.append("  path tracer: ").append(PathTracer.INSTANCE.lastHeldLights).append(" held light(s) in its light list\n"));
        if (!cmdOnly) steps.add(m -> { PathTracer.INSTANCE.enabled = true; PathTracer.INSTANCE.view = PathTracer.View.VULKAN; wait = q(SETTLE + 8); });
        if (!cmdOnly) steps.add(m -> shot(m, PathTracer.INSTANCE.vkActive ? "mp-night-torch-vk" : "mp-night-torch-gl", List.of(), 2, false));
        steps.add(m -> { if (!select(m, 0)) report.append("  no empty hotbar slot to compare with\n"); wait = q(20); });
        steps.add(m -> { command(m, "/pt heldlight"); expect("pt heldlight", "empty hand: ", 10); });
        steps.add(m -> report.append("  path tracer: ").append(PathTracer.INSTANCE.lastHeldLights).append(" held light(s) in its light list\n"));
        steps.add(m -> { command(m, "/pt take 50"); expect("pt take", "", 10); }); // the torch goes back
        steps.add(m -> { command(m, "/time set " + (day + 6000)); wait = q(40); });
        steps.add(m -> mark("held torch"));

        // the rest of the tour starts in the overworld (a run that began in the Nether goes there first)
        steps.add(m -> {
            if (m.world.dimension.id == 0) { lastDimId = 0; return; }
            lastDimId = m.world.dimension.id;
            command(m, "/pt dim overworld");
            expect("pt dim", "to the overworld first: ", 30);
        });
        steps.add(m -> { if (lastDimId != 0) arrive("overworld", lastDimId); });
        steps.add(m -> report.append("\nModded blocks over multiplayer\n"));
        steps.add(m -> mpModdedRow(m, cmdOnly));
        steps.add(m -> mark("modded blocks"));

        // entities the pack's server fixes had to make visible, or that crashed servers: the server summons one of
        // each 10 blocks ahead (/pt summon), the client must get each at least once (a fireball may not last)
        steps.add(m -> report.append("\nModded entities over multiplayer\n"));
        steps.add(m -> { mpSeen.clear(); command(m, "/pt summon " + String.join(" ", MP_ENTITIES.keySet())); expect("pt summon", "", 15); });
        steps.add(poll(15, "modded entities: NOT all on the client after 15 s", (m, secs) -> {
            for (Object o : m.world.entities) {
                String n = o.getClass().getSimpleName();
                if (MP_ENTITIES.containsValue(n)) mpSeen.add(n);
            }
            return mpSeen.size() < MP_ENTITIES.size() ? null
                    : String.format(Locale.ROOT, "modded entities: all %d on the client after %.1f s", MP_ENTITIES.size(), secs);
        }));
        steps.add(m -> {
            List<String> missing = new ArrayList<>();
            for (String n : MP_ENTITIES.values()) if (!mpSeen.contains(n)) missing.add(n);
            report.append("  seen: ").append(mpSeen).append(missing.isEmpty() ? "" : "; NOT seen: " + missing).append('\n');
        });
        steps.add(m -> { command(m, "/pt summon clear"); expect("pt summon", "", 10); });
        steps.add(m -> mark("modded entities"));

        steps.add(m -> report.append("\nLight and weather sync\n"));
        steps.add(ModTest::mpTorchPlace);   // on top of the modded row when there is one
        steps.add(ModTest::mpTorchRemove);
        steps.add(ModTest::mpModdedRowBack);
        steps.add(m -> { command(m, "/pt weather rain"); expect("pt weather", "", 10); });
        steps.add(poll(25, "rain: NOT on the client after 25 s", (m, secs) -> m.world.getRainGradient(1f) < 0.95f ? null
                : String.format(Locale.ROOT, "rain: falling fully on the client after %.1f s%s", secs,
                        cmdOnly ? "" : String.format(Locale.ROOT, " (tracer wetness here %.2f)", PathTracer.INSTANCE.lastWetness()))));
        if (!cmdOnly) steps.add(m -> { PathTracer.INSTANCE.enabled = true; PathTracer.INSTANCE.hardwareRt = true; PathTracer.INSTANCE.view = PathTracer.View.VULKAN; wait = q(SETTLE + 8); });
        if (!cmdOnly) steps.add(m -> shot(m, PathTracer.INSTANCE.vkActive ? "mp-rain-vk" : "mp-rain-gl", List.of(), 2, false));
        steps.add(m -> { command(m, "/pt weather clear"); expect("pt weather", "", 10); });
        steps.add(poll(25, "clear: rain NOT stopped on the client after 25 s", (m, secs) -> m.world.getRainGradient(1f) > 0.05f ? null
                : String.format(Locale.ROOT, "clear: rain stopped on the client after %.1f s", secs)));
        steps.add(m -> mark("light and weather"));

        steps.add(m -> report.append("\nTravel\n"));
        steps.add(m -> inline(m, mm -> mpTravel(mm, cmdOnly))); // its steps next, before the dimensions
        steps.add(m -> mark("travel"));

        steps.add(m -> report.append("\nDimensions\n"));
        steps.add(m -> { lastDimId = m.world.dimension.id; command(m, "/pt dim overworld"); expect("pt dim", "start from the overworld: ", 30); });
        steps.add(m -> arrive("overworld", lastDimId));
        // not the Skylands: nothing in the pack goes there, and its lighting swamps a Raspberry Pi server for minutes
        // (300,000+ queued updates in the Pi's server.log); -Dbetapt.mpSkylands=true adds it
        List<String> dims = BetaPTConfig.modtestQuick ? List.of("nether") : Boolean.getBoolean("betapt.mpSkylands") ? List.of("nether", "aether", "skylands") : List.of("nether", "aether");
        for (String d : dims) {
            steps.add(m -> { lastDimId = m.world.dimension.id; command(m, "/pt dim " + d); expect("pt dim", "/pt dim " + d + ": ", 30); }); // a new dimension can take a while to generate
            steps.add(m -> arrive(d, lastDimId));
            if (!cmdOnly) threeShots("mp-dim-" + d, List.of(), false);
            if (!cmdOnly) steps.add(m -> timing(m, d + " Vulkan", true, false, null, true));
            if (!cmdOnly) steps.add(m -> timing(m, d + " OpenGL", false, false, null, false));
            steps.add(m -> mark(d));
        }
        Object home = startDimId;
        steps.add(m -> { lastDimId = m.world.dimension.id; command(m, "/pt dim " + (home != null ? home.toString() : "overworld")); expect("pt dim", "home: ", 30); });
        steps.add(m -> arrive("home", lastDimId));
        steps.add(m -> report.append("\nServer at the end\n"));
        serverHealth("");
    }

    /** StationAPI's identifier for the dimension you're in (for the trip home), or null. */
    private static Object currentDimId(Minecraft mc) {
        try {
            Class<?> reg = Class.forName("net.modificationstation.stationapi.api.registry.DimensionRegistry");
            Object inst = reg.getField("INSTANCE").get(null);
            // the dimension's container by its number, then the registry's id for that container
            Object c = reg.getMethod("getByLegacyId", int.class).invoke(inst, mc.world.dimension.id);
            if (c instanceof java.util.Optional<?> o) c = o.orElse(null);
            if (c == null) return null;
            for (java.lang.reflect.Method m : reg.getMethods())
                if (m.getName().equals("getId") && m.getParameterCount() == 1 && !m.getParameterTypes()[0].isPrimitive()) {
                    Object r = m.invoke(inst, c);
                    return r instanceof java.util.Optional<?> o2 ? o2.orElse(null) : r;
                }
        } catch (Throwable ignored) {}
        return null;
    }

    /** Ready to run again at the next title screen (the menu's test switch). */
    public static void rearm() {
        if (state == State.LOADING || state == State.RUNNING) return;
        state = State.WAIT_TITLE;
        steps.clear(); report.setLength(0); partTimes.setLength(0); measured.clear(); crops.clear(); placeProblems.clear(); vanished.clear();
        synchronized (chat) { chat.clear(); }
        chatMark = 0; written = 0; wait = 0; holdTime = -1; holdRain = -1f; mp = false; lastCommand = null;
        mpRow.clear(); fxUndo.clear(); layout.clear();
    }

    private static void finish(Minecraft mc) {
        layout.clear();
        state = State.DONE;
        com.mrmcclean.betapt.bots.TestQuiet.restore();
        if (BetaPTConfig.modtestOnce) BetaPTConfig.setTestMode(BetaPTConfig.TestMode.OFF); // a menu-started test runs once
        restoreLook();
        if (mc.currentScreen != null) mc.setScreen(null);
        holdTime = -1;
        PathTracer.INSTANCE.snapExposure = false;
        PathTracer.INSTANCE.enabled = true;
        PathTracer.INSTANCE.hardwareRt = savedHardwareRt;
        PathTracer.INSTANCE.fastLeaves = savedFastLeaves;
        PathTracer.INSTANCE.view = PathTracer.View.PATH;
        PathTracer.INSTANCE.handMode = savedHandMode;
        mc.options.hideHud = savedHideHud;
        mc.options.bobView = savedBob;
        mc.options.difficulty = savedDifficulty;
        if (mp && mc.player != null) {
            mc.player.inventory.selectedSlot = savedSlot;
            mc.player.sendChatMessage("/time set " + startTime); // the time it was when the test started
        } else if (mc.player != null) {
            mc.player.inventory.main[mc.player.inventory.selectedSlot] = savedHand;
            // back where you were when the test started, unhurt
            if (startPos != null && mc.world.dimension.id == startDim)
                mc.player.setPositionAndAngles(startPos[0], startPos[1], startPos[2], (float) startPos[3], (float) startPos[4]);
            else if (mc.world.dimension.id == 0) mc.player.setPositionAndAngles(baseX + 0.5, baseY + 1.62, baseZ - 3.5, 0f, 20f); // on the platform
            mc.player.velocityX = mc.player.velocityY = mc.player.velocityZ = 0;
            keepAlive(mc);
            mc.world.setTime(startTime); // the time of day you started at (the test holds noon and midnight)
        }
        if (partTimes.length() > 0) {
            report.append("\nTime taken\n").append(partTimes);
            if (testStart > 0) report.append(String.format(Locale.ROOT, "  %-28s %5.0f s%n", "whole test", (System.nanoTime() - testStart) / 1e9));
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
    private static int armour(net.minecraft.client.Minecraft m) {
        int n = 0;
        for (net.minecraft.item.ItemStack st : m.player.inventory.armor) if (st != null) n++;
        return n;
    }
}
