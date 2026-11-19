package com.mrmcclean.betapt.bots;

import net.minecraft.block.entity.BlockEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.mob.ZombieEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.inventory.Inventory;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtCompound;

/**
 * The bots' own test (-Dclassicbots.test=true): makes a fresh single player world, turns bots on, and checks each
 * thing a bot does through real chat orders. Lines go to the log as "BOTTEST PASS/FAIL ...", then "BOTTEST Done".
 */
public final class BotTest {
    private BotTest() {}

    /** On with -Dclassicbots.test=true, or when the file .minecraft/classicbots-test/run exists (used up when read). */
    public static final boolean ON = Boolean.getBoolean("classicbots.test") || trigger();

    private static boolean trigger() {
        try {
            java.io.File f = net.fabricmc.loader.api.FabricLoader.getInstance().getGameDir().resolve("classicbots-test").resolve("run").toFile();
            if (!f.isFile()) return false;
            try { ONLY_CRAFT = new String(java.nio.file.Files.readAllBytes(f.toPath())).contains("craft"); } catch (Throwable ignored) {}
            return f.delete();
        } catch (Throwable t) { return false; }
    }
    /** "craft" in the run file: spawn, then straight to the crafting steps (a quick check of those). */
    private static boolean ONLY_CRAFT;
    private static int step, wait, passed, failed;
    private static BotEntity bot;
    private static long t0;

    private static void pass(String s) { passed++; Bots.log("BOTTEST PASS " + s); next(); }
    private static void fail(String s) { failed++; Bots.log("BOTTEST FAIL " + s); next(); }
    private static void next() { step++; wait = 0; }

    private static void say(PlayerEntity p, String msg) { ((net.minecraft.entity.player.ClientPlayerEntity) p).sendChatMessage(msg); }

    private static int has(PlayerEntity p, int id) {
        int n = 0;
        for (ItemStack s : p.inventory.main) if (s != null && s.itemId == id) n += s.count;
        return n;
    }

    public static void tick(Minecraft mc) {
        if (!ON) return;
        wait++;
        if (step == 0) {
            // the title screen, or a mod's own one (the modpack's isn't vanilla's class), or the world list: no world yet
            if (mc.world != null || mc.currentScreen == null) return;
            String sc = mc.currentScreen.getClass().getName().toLowerCase(java.util.Locale.ROOT);
            if (!(mc.currentScreen instanceof net.minecraft.client.gui.screen.TitleScreen) && !sc.contains("title") && !sc.contains("mainmenu") && !sc.contains("selectworld")) return;
            if (wait < 40) return;
            TestQuiet.mute(mc.options);
            mc.options.difficulty = 0;
            mc.interactionManager = new net.minecraft.client.SingleplayerInteractionManager(mc);
            mc.startGame("BotTest" + (System.currentTimeMillis() / 1000 % 100000), "BotTest", 4242L);
            t0 = System.currentTimeMillis();
            next();
            return;
        }
        PlayerEntity p = mc.player;
        if (p == null || mc.world == null) return;
        if (step == 1 && wait == 1 && Boolean.getBoolean("classicbots.test.notracer")) {
            // a software-rendered test machine: the path tracer would hold the game to a tick or two a second
            try { Object pt = Class.forName("com.mrmcclean.betapt.render.PathTracer").getField("INSTANCE").get(null); pt.getClass().getField("enabled").setBoolean(pt, false); } catch (Throwable ignored) {}
        }
        // no window focus under a test display: Beta pauses single player behind the game menu, and nothing would move
        // any screen but chat (the modpack's own pause menu isn't vanilla's class; behind other windows it opens and pauses everything)
        if (mc.currentScreen != null && !(mc.currentScreen instanceof net.minecraft.client.gui.screen.ChatScreen)) mc.setScreen(null);
        if (wait % 600 == 0) Bots.log("BOTTEST status: player@" + System.identityHashCode(p) + " step " + step + ", " + wait + " ticks in, player health " + p.health + ", screen " + (mc.currentScreen == null ? "none" : mc.currentScreen.getClass().getName()) + ", player has " + has(p, 17) + " logs " + has(p, 4) + " cobblestone");
        try { run(mc, p); } catch (Throwable t) { fail("step " + step + " threw " + t); }
    }

    private static void run(Minecraft mc, PlayerEntity p) {
        switch (step) {
            case 1: if (wait > 100) { mc.world.setTime(1000); say(p, "/bot on"); say(p, "/bot spawn Tess"); next(); } return;
            case 2:
                for (BotEntity b : Bots.bots(mc.world)) if (b.botName().equals("Tess")) bot = b;
                if (bot != null && bot.owner.equals(p.name) && bot.getDistance(p) < 5) { pass("spawn: Tess is next to " + p.name); if (ONLY_CRAFT) step = 28; }
                else if (wait > 40) fail("spawn: no bot (" + Bots.bots(mc.world).size() + " bots)");
                return;
            case 3: {
                say(p, "Tess follow me");
                // 10 blocks off, on dry ground (a lake there would drown them both)
                int[][] offs = {{10, 0}, {0, 10}, {-10, 0}, {0, -10}, {10, 10}, {-10, -10}, {10, -10}, {-10, 10}};
                for (int[] o : offs) {
                    int x = (int) Math.floor(p.x) + o[0], z = (int) Math.floor(p.z) + o[1], y = mc.world.getTopY(x, z);
                    int below = mc.world.getBlockId(x, y - 1, z);
                    if (below >= 8 && below <= 11 || below == 0) continue;
                    p.setPosition(x + 0.5, y + p.standingEyeHeight + 0.1, z + 0.5);
                    break;
                }
                next();
                return;
            }
            case 4:
                if (bot.getDistance(p) < 5) pass("follow: caught up in " + wait + " ticks");
                else if (wait > 400) fail("follow: still " + (int) bot.getDistance(p) + " blocks away");
                return;
            case 5: say(p, "Tess bring me 4 wood"); next(); return;
            case 6:
                if (has(p, 17) >= 4) pass("gather wood: got " + has(p, 17) + " logs in " + wait / 20 + " s");
                else if (wait > 20 * 240) fail("gather wood: " + has(p, 17) + " logs; bot: " + bot.brain.statusLine() + " carrying " + bot.brain.inventoryLine());
                return;
            case 7: say(p, "Tess bring me 3 cobblestone"); next(); return;
            case 8:
                if (has(p, 4) >= 3) pass("gather cobblestone (made its own pickaxe): " + has(p, 4) + " in " + wait / 20 + " s, tools: " + bot.brain.inventoryLine());
                else if (wait > 20 * 360) fail("gather cobblestone: " + has(p, 4) + "; bot: " + bot.brain.statusLine() + " carrying " + bot.brain.inventoryLine());
                return;
            case 9: bot.add(new ItemStack(5, 8, 0)); say(p, "Tess set up a base here"); next(); return;
            case 10: {
                int[] c = bot.brain.findNear(new int[]{54}, bot.homeX, bot.homeY, bot.homeZ, 6, false);
                if (bot.hasHome && c != null) pass("base: home set, chest at " + c[0] + " " + c[1] + " " + c[2]);
                else if (wait > 60) fail("base: home " + bot.hasHome + ", chest " + (c != null));
                return;
            }
            case 11: say(p, "Tess keep me stocked with 4 dirt"); next(); return;
            case 12: {
                int[] c = bot.brain.findNear(new int[]{54}, bot.homeX, bot.homeY, bot.homeZ, 6, false);
                int n = 0;
                if (c != null) { BlockEntity be = mc.world.getBlockEntity(c[0], c[1], c[2]); if (be instanceof Inventory) for (int i = 0; i < ((Inventory) be).size(); i++) { ItemStack s = ((Inventory) be).getStack(i); if (s != null && s.itemId == 3) n += s.count; } }
                if (n >= 4) pass("chore: chest stocked with " + n + " dirt in " + wait / 20 + " s");
                else if (wait > 20 * 240) fail("chore: chest has " + n + " dirt; bot: " + bot.brain.statusLine());
                return;
            }
            case 13: say(p, "Tess stop chores"); say(p, "Tess guard"); mc.options.difficulty = 1; mc.world.difficulty = 1; next(); return;
            case 14: {
                ZombieEntity z = new ZombieEntity(mc.world);
                z.setPositionAndAngles(bot.x + 5, bot.y, bot.z, 0, 0);
                mc.world.spawnEntity(z);
                zombie = z;
                next();
                return;
            }
            case 15:
                if (zombie.dead || zombie.health <= 0) pass("guard: zombie killed in " + wait / 20 + " s, bot health " + bot.health);
                else if (wait > 20 * 40) fail("guard: zombie still alive, health " + zombie.health);
                return;
            case 16: { mc.options.difficulty = 0; mc.world.difficulty = 0; String before = bot.brain.lastReport; say(p, "Tess what do you have"); if (!bot.brain.lastReport.equals(before)) pass("inventory talk: " + bot.brain.lastReport); else fail("inventory talk: no answer"); return; }
            case 17: {
                bot.add(new ItemStack(263, 5, 0));
                int before = has(p, 263);
                p.setPosition(bot.x + 1, bot.y + 0.5, bot.z);
                say(p, "Tess give me 5 coal");
                if (has(p, 263) - before >= 5 || wait > 0) { next(); }
                return;
            }
            case 18:
                if (has(p, 263) >= 5) pass("give: got 5 coal");
                else if (wait > 100) fail("give: player has " + has(p, 263) + " coal");
                return;
            case 19: {
                bot.add(new ItemStack(3, 10, 0));
                bot.damage(null, 100);
                if (bot.health == 20 && bot.brain.job == Brain.Job.RECOVER) pass("knocked out: woke up, going back for its things");
                else if (bot.health == 20 && bot.brain.lastReport.contains("not going back")) pass("knocked out: woke up; its things went into water, so it stays out (as meant)");
                else fail("knocked out: health " + bot.health + ", job " + bot.brain.job);
                return;
            }
            case 20: {
                NbtCompound n = new NbtCompound();
                bot.add(new ItemStack(264, 2, 0));
                bot.writeNbt(n);
                BotEntity c = Bots.factory.apply(mc.world);
                c.readNbt(n);
                if (c.botName().equals("Tess") && c.owner.equals(p.name) && c.count(264) == 2 && c.hasHome == bot.hasHome) pass("save and load: name, owner, home, inventory kept");
                else fail("save and load: " + c.botName() + " " + c.owner + " " + c.count(264));
                return;
            }
            case 21: {
                Orders.Order o = Orders.parse("could you bring me a stack of iron please");
                Want w = Want.of(o.what);
                if (o.kind == Orders.Kind.GATHER && o.count == 64 && w != null && w.smeltTo == 265) pass("orders: \"bring me a stack of iron\" -> 64 iron ingots (smelted)");
                else fail("orders: " + o + " want " + (w == null ? null : w.label));
                return;
            }
            case 22: {
                bot.brain.mode = Brain.Mode.STAY;
                // on the surface: an earlier step may have left you next to the bot down a cave or its mine
                { int sx = (int) Math.floor(p.x), sz = (int) Math.floor(p.z); p.setPosition(sx + 0.5, mc.world.getTopY(sx, sz) + p.standingEyeHeight + 0.1, sz + 0.5); }
                // each part on its own: the bot starts next to you
                bot.setPositionAndAngles(p.x + 1, p.y - p.standingEyeHeight + 0.1, p.z, 0, 0);
                bot.add(new ItemStack(4, 64, 0)); bot.add(new ItemStack(5, 32, 0));
                say(p, "Tess build a hut here");
                testPlan = bot.brain.plan; tpx = bot.brain.planX; tpy = bot.brain.planY; tpz = bot.brain.planZ; tpf = bot.brain.planF;
                next();
                return;
            }
            case 23: {
                if (testPlan == null) { fail("build: no plan made"); return; }
                int ok = 0, total = 0;
                for (int[] pb : testPlan.blocks) { if (pb[3] == 0) continue; total++; int[] w = Blueprint.place(pb, tpx, tpy, tpz, tpf); if (mc.world.getBlockId(w[0], w[1], w[2]) == pb[3]) ok++; }
                if (bot.brain.plan == null && ok * 10 >= total * 9) pass("build: hut finished, " + ok + " of " + total + " blocks in place in " + wait / 20 + " s");
                else if (wait > 20 * 150) fail("build: " + ok + " of " + total + " blocks; bot: " + bot.brain.statusLine() + " carrying " + bot.brain.inventoryLine());
                return;
            }
            case 24: {
                bot.add(new ItemStack(290, 1, 0)); bot.add(new ItemStack(295, 12, 0));
                // the field: beside the hut, where the bot stands
                // open grass nearby (not a tree top, not the hut)
                // out in 8 directions in turn, nearest first (one line out could miss every field in a sandy or wet world)
                for (int r8 = 0; r8 < 8 * 38; r8++) {
                    int r = 8 + (r8 / 8) * 3, dir = r8 % 8;
                    int fx = (int) Math.floor(bot.x) + r * new int[]{1, 1, 0, -1, -1, -1, 0, 1}[dir], fz = (int) Math.floor(bot.z) + r * new int[]{0, 1, 1, 1, 0, -1, -1, -1}[dir], top = mc.world.getTopY(fx, fz);
                    if (mc.world.getBlockId(fx, top - 1, fz) != 2 || Math.abs(top - Math.floor(bot.y)) > 2) continue;
                    int grass = 0; // a field's worth of open grass around it, not a beach or a forest
                    for (int gx = -4; gx <= 4; gx++) for (int gz = -4; gz <= 4; gz++) { int t2 = mc.world.getTopY(fx + gx, fz + gz); if (Math.abs(t2 - top) <= 1 && mc.world.getBlockId(fx + gx, t2 - 1, fz + gz) == 2) grass++; }
                    if (grass < 40) continue;
                    p.setPosition(fx + 0.5, top + p.standingEyeHeight + 0.1, fz + 0.5);
                    bot.setPositionAndAngles(fx + 2.5, top + 0.1, fz + 0.5, 0, 0);
                    break;
                }
                say(p, "Tess farm here");
                next();
                return;
            }
            case 25: {
                int land = bot.brain.countFarmland(), crops = bot.brain.countCrops();
                if (land >= 20 && crops >= 8) pass("farm: " + land + " farmland, " + crops + " planted in " + wait / 20 + " s");
                else if (wait > 20 * 150) fail("farm: " + land + " farmland, " + crops + " planted; bot: " + bot.brain.statusLine() + " carrying " + bot.brain.inventoryLine());
                return;
            }
            case 26: {
                bot.brain.hasFarm = false;
                bot.add(new ItemStack(274, 1, 0)); bot.add(new ItemStack(50, 16, 0));
                mineY = (int) Math.floor(bot.y);
                oresBefore = bot.count(Want.of("ores").items);
                say(p, "Tess go mining");
                next();
                return;
            }
            case 27: {
                int down = mineY - (int) Math.floor(bot.y);
                int ores = bot.count(Want.of("ores").items) - oresBefore;
                if (down >= 6 || ores >= 2) pass("mining: dug down " + down + " blocks and mined " + ores + " ore in " + wait / 20 + " s, carrying " + bot.brain.inventoryLine());
                else if (wait > 20 * 150) fail("mining: only " + down + " blocks down; bot: " + bot.brain.statusLine());
                return;
            }
            case 28: {
                // crafting from the game's own recipes, parts first: 2 logs -> 8 planks -> a chest
                bot.brain.mode = Brain.Mode.STAY; bot.brain.job = Brain.Job.NONE;
                bot.setPositionAndAngles(p.x + 1, p.y - p.standingEyeHeight + 0.1, p.z, 0, 0);
                for (int i = 0; i < bot.inv.length; i++) if (bot.inv[i] != null && (bot.inv[i].itemId == 17 || bot.inv[i].itemId == 5 || bot.inv[i].itemId == 54 || bot.inv[i].itemId == 3 || bot.inv[i].itemId == 4)) bot.inv[i] = null; // room to work, nothing to make it from
                bot.add(new ItemStack(17, 2, 0));
                chestsBefore = has(p, 54);
                say(p, "Tess craft me a chest");
                next();
                return;
            }
            case 29:
                if (has(p, 54) > chestsBefore || bot.count(54) > 0) pass("craft: a chest from 2 logs (planks first), " + Recipes.count() + " recipes known");
                else if (wait > 20 * 60) fail("craft: no chest; bot: " + bot.brain.statusLine() + " carrying " + bot.brain.inventoryLine());
                return;
            case 30: {
                // a modded recipe, if this pack has one made from plain vanilla things: hand it the parts, ask by name
                modItem = 0;
                for (int id : Recipes.moddedOutputs()) {
                    int[][] parts = Recipes.vanillaParts(id);
                    if (parts == null || Recipes.find(Bots.name(id)) != id) continue;
                    modItem = id;
                    for (int[] pt : parts) bot.add(new ItemStack(pt[0], pt[2], Math.max(0, pt[1])));
                    break;
                }
                if (modItem == 0) { pass("craft a modded item: none to try in this pack (" + Recipes.moddedCount() + " modded recipes)"); step++; say(p, "Tess follow me"); say(p, "/bot list"); return; }
                say(p, "Tess craft me a " + Bots.name(modItem));
                next();
                return;
            }
            case 31:
                if (has(p, modItem) > 0 || bot.count(modItem) > 0) { pass("craft a modded item: \"" + Bots.name(modItem) + "\" by name, " + Recipes.moddedCount() + " modded recipes known"); say(p, "Tess follow me"); say(p, "/bot list"); }
                else if (wait > 20 * 60) { fail("craft a modded item: no " + Bots.name(modItem) + "; bot: " + bot.brain.statusLine() + " carrying " + bot.brain.inventoryLine()); say(p, "Tess follow me"); say(p, "/bot list"); }
                return;
            case 32: case 33: {
                // a pose for a picture of the skins (taken from outside the game): Tess 3 blocks in front, facing you,
                // then the same from behind you in third person
                bot.brain.mode = Brain.Mode.STAY;
                bot.brain.job = Brain.Job.NONE;
                double bx = Math.floor(p.x) + 0.5, bz = Math.floor(p.z) + 3.5, by = mc.world.getTopY((int) Math.floor(bx), (int) Math.floor(bz));
                bot.setPositionAndAngles(bx, by + 0.1, bz, 180, 0);
                bot.velocityX = bot.velocityZ = 0; bot.bodyYaw = 180;
                p.yaw = 0; p.pitch = 10;
                mc.options.thirdPerson = step == 33;
                if (wait == 1) Bots.log("BOTTEST POSE " + (step == 32 ? "front" : "third person") + " (20 s)");
                if (wait > 400) { mc.options.thirdPerson = false; next(); }
                return;
            }
            case 34:
                Bots.log("BOTTEST Done: " + passed + " passed, " + failed + " failed in " + (System.currentTimeMillis() - t0) / 1000 + " s (model " + Model.status + ")");
                next();
                TestQuiet.restore();
                if (!Boolean.getBoolean("classicbots.test.stay")) mc.scheduleStop();
        }
    }

    private static ZombieEntity zombie;
    private static Blueprint testPlan;
    private static int tpx, tpy, tpz, tpf, mineY, oresBefore, chestsBefore, modItem;
}
