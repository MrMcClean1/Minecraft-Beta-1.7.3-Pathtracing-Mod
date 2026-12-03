package com.mrmcclean.betapt.bots;

import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.*;

/**
 * The progression guide (on by default: progressionGuide=true, /bot guide on|off): the steps of this version from
 * punching a tree on, as a list, one shared by Classic 0.30, Indev, Alpha, Beta and the modpack. A step whose items
 * this version doesn't have is left out (no crafting in Classic 0.30, no beds before Beta, no Nether before Alpha
 * 1.2, the modpack's mods only where their recipes are). A step is done once the player has carried what it asks
 * for; that is remembered per player (config/classicbots-guide.properties). Ask a bot "what next?" (or /bot next),
 * say "help me with that" and it fetches what the step needs; when you finish a step a bot of yours says so and what
 * comes next.
 */
public final class Guide {
    private Guide() {}

    /** A step: what to say, the items that count (any of them), how many, and what a bot fetches for it. */
    static final class Step {
        final String text, fetch; final int[] ids; final int amount; final int dim;
        Step(String text, String fetch, int amount, int dim, int... ids) { this.text = text; this.fetch = fetch; this.amount = amount; this.dim = dim; this.ids = ids; }
    }

    static Step s(String text, String fetch, int count, int... ids) { return new Step(text, fetch, count, 0, ids); }

    /** Items from mods, by the name the game gives them (0 where there's no such recipe). */
    static int named(String n) { try { return Recipes.find(n); } catch (Throwable t) { return 0; } }

    static List<Step> steps;

    /** This version's steps, worked out once. */
    static List<Step> steps() {
        if (steps != null) return steps;
        List<Step> all = new ArrayList<>(Arrays.asList(
                s("get some wood: punch a tree for 4 logs", "wood", 4, 17),
                s("make a crafting table from planks", "crafting table", 1, 58),
                s("make a wooden pickaxe", "wooden pickaxe", 1, 270),
                s("gather cobblestone", "cobblestone", 16, 4),
                s("make a stone pickaxe", "stone pickaxe", 1, 274),
                s("make a furnace from 8 cobblestone", "furnace", 1, 61),
                s("find coal and make torches", "torch", 4, 50),
                s("gather sand for glass, and gravel", "sand", 8, 12, 13),
                s("find coal, iron and gold ore", "ores", 1, 14, 15, 16, 263),
                s("make a bed from wool and planks, and sleep through the night", "bed", 1, 355),
                s("start a farm: a hoe, seeds, then bake bread", "bread", 1, 297),
                s("mine iron ore and smelt it into ingots", "iron", 3, 265),
                s("make an iron pickaxe", "iron pickaxe", 1, 257),
                s("make iron armour", "iron chestplate", 1, 306, 307, 308, 309),
                s("find diamonds (deep down, below y 16)", "diamond", 1, 264),
                s("make a diamond pickaxe", "diamond pickaxe", 1, 278),
                s("mine obsidian (pour water on lava, then a diamond pickaxe)", "obsidian", 10, 49),
                s("make flint and steel to light a Nether portal", "flint and steel", 1, 259),
                new Step("build a Nether portal (obsidian 4 x 5) and go through", null, 1, -1, 90)));
        // the Beta modpack's mods, in the order they build on each other (left out where the mod isn't there)
        String[][] mods = {
                {"IndustrialCraft: make a generator (it burns coal into power)", "generator"},
                {"IndustrialCraft: make a macerator (two dusts from every ore)", "macerator"},
                {"IndustrialCraft: an electric furnace", "electric furnace"},
                {"IndustrialCraft: a BatBox to store power", "batbox"},
                {"BuildCraft: a redstone engine", "redstone engine"},
                {"BuildCraft: a mining well, then a quarry", "quarry"},
                {"RedPower: red alloy wire", "red alloy wire"},
                {"Iron chests: an iron chest", "iron chest"},
                {"Equivalent Exchange: a philosopher's stone", "philosopher's stone"},
                {"Equivalent Exchange: an energy collector", "energy collector"},
                {"Equivalent Exchange: an energy condenser", "energy condenser"},
                {"IndustrialCraft: a mining drill", "mining drill"},
                {"IndustrialCraft: a mass fabricator for UU-matter", "mass fabricator"}};
        for (String[] m : mods) { int id = named(m[1]); if (id > 0) all.add(s(m[0], m[1], 1, id)); }
        List<Step> here = new ArrayList<>();
        for (Step st : all) { boolean any = false; for (int id : st.ids) if (exists(id)) any = true; if (any) here.add(st); }
        return steps = here;
    }

    static boolean exists(int id) {
        if (id <= 0) return false;
        if (id < 256) return Bots.block(id) != null;
        return id < Item.ITEMS.length && Item.ITEMS[id] != null;
    }

    // ------------------------------------------------------------------ the player's progress

    static final Map<String, Set<Integer>> done = new HashMap<>();
    private static File file;

    static void load(File configDir) {
        file = new File(configDir, "classicbots-guide.properties");
        Properties p = new Properties();
        if (file.isFile()) try (FileInputStream in = new FileInputStream(file)) { p.load(in); } catch (Exception ignored) {}
        for (String k : p.stringPropertyNames()) {
            Set<Integer> d = new HashSet<>();
            for (String v : p.getProperty(k).split(",")) try { d.add(Integer.parseInt(v.trim())); } catch (Exception ignored) {}
            done.put(k, d);
        }
    }

    static void save() {
        if (file == null) return;
        Properties p = new Properties();
        for (Map.Entry<String, Set<Integer>> e : done.entrySet()) { StringBuilder s = new StringBuilder(); for (int i : e.getValue()) s.append(s.length() == 0 ? "" : ",").append(i); p.setProperty(e.getKey(), s.toString()); }
        try (FileOutputStream out = new FileOutputStream(file)) { p.store(out, "Classic Bots: the progression guide's steps each player has done"); } catch (Exception ignored) {}
    }

    static int has(PlayerEntity p, int id) {
        int n = 0;
        for (ItemStack s : p.inventory.main) if (s != null && s.itemId == id) n += s.count;
        return n;
    }

    /** Marks what the player has reached now; the steps newly done (by index). */
    static List<Integer> update(PlayerEntity p) {
        List<Step> st = steps();
        Set<Integer> d = done.computeIfAbsent(p.name, k -> new HashSet<>());
        List<Integer> fresh = new ArrayList<>();
        for (int i = 0; i < st.size(); i++) {
            if (d.contains(i)) continue;
            Step s = st.get(i);
            boolean ok;
            if (s.dim != 0) ok = p.world.dimension.id == s.dim;
            else { int n = 0; for (int id : s.ids) n += has(p, id); ok = n >= s.amount; }
            if (ok) { d.add(i); fresh.add(i); }
        }
        if (!fresh.isEmpty()) {
            save();
            BotRoster.recordChapter(BotRoster.CHAPTER_KEY, p.name, d.size(), st.size());
        }
        return fresh;
    }

    /** The player's next step (index), or -1 when every step is done. */
    static int next(PlayerEntity p) {
        update(p);
        Set<Integer> d = done.getOrDefault(p.name, Collections.emptySet());
        for (int i = 0; i < steps().size(); i++) if (!d.contains(i)) return i;
        return -1;
    }

    /** "Next: ..." for the player, in a line. */
    static String nextLine(PlayerEntity p) {
        if (!BotConfig.progressionGuide) return "The progression guide is off (/bot guide on).";
        int i = next(p);
        if (i < 0) return "You've done every step I know for this version. Well played!";
        return "Next: " + steps().get(i).text + " (step " + (i + 1) + " of " + steps().size() + ")." + (steps().get(i).fetch != null ? " Say \"help me with that\" and I'll get it." : "");
    }

    /** What a bot fetches for the player's next step (null: nothing it can fetch). */
    static Want fetchFor(PlayerEntity p) {
        int i = next(p);
        if (i < 0 || steps().get(i).fetch == null) return null;
        return Want.of(steps().get(i).fetch);
    }

    static int need(PlayerEntity p) { int i = next(p); return i < 0 ? 1 : Math.max(1, steps().get(i).amount); }

    // ------------------------------------------------------------------ a bot's own progress (when you've given it nothing to do)

    /**
     * A bot with no objective from you (keeping house, or you're not around) works through the guide itself: the
     * first step it hasn't done, fetched or made and kept (not handed over). Steps it has done are kept in its save.
     * True if it started on one.
     */
    static boolean work(Brain br) {
        if (!BotConfig.progressionGuide || br.job != Brain.Job.NONE) return false;
        BotEntity b = br.b;
        if (br.guideRest > 0) { br.guideRest--; return false; }
        PlayerEntity o = Bots.player(b.world, b.owner);
        boolean free = br.mode == Brain.Mode.HOME || br.mode == Brain.Mode.AUTO || o == null || b.getDistance(o) > 48;
        if (!free) return false;
        boolean solo = br.mode == Brain.Mode.AUTO && (br.town == null || !BotConfig.towns);
        // Independent player waits to spread out and claim a base spot first
        if (solo && !b.hasHome) return false;
        List<Step> st = steps();
        // Early survival foundation for independent bots: home chest, starter hut, and personal farm
        if (solo && b.hasHome) {
            if (br.guideDone.contains(0) && Bots.block(54) != null && br.homeChest() == null) {
                br.guideRest = 200;
                if (br.ensureHomeChest()) return true;
            }
            if (br.routineHouses == 0 && br.guideDone.size() >= Math.min(3, st.size())) {
                br.guideRest = 300;
                if (br.startBaseBuild(Blueprint.of("hut", 0), true)) {
                    if (b.age % 3 == 0) br.say("Building my starter shelter.");
                    return true;
                }
            }
            if (br.routineHouses >= 1 && !br.hasFarm && Bots.block(59) != null && Bots.block(60) != null) {
                br.guideRest = 300;
                if (br.startPersonalFarm()) {
                    if (b.age % 3 == 0) br.say("Starting a farm by my base.");
                    return true;
                }
            }
        }
        // Check LLM cognitive planner (non-blocking; falls back smoothly when Ollama is off or busy)
        if (solo && b.hasHome && br.routineHouses >= 1) {
            ModelPlanner.Plan llmPlan = ModelPlanner.pollOrAsk(b.botName(), br.personality(), br.stateForPlanner(), br.routineHouses < 10);
            if (llmPlan != null && br.executeLlmPlan(llmPlan)) {
                br.guideRest = 300;
                return true;
            }
        }
        for (int i = 0; i < st.size(); i++) {
            Step s = st.get(i);
            if (br.guideDone.contains(i) || s.fetch == null || s.dim != 0) continue;
            int n = 0; for (int id : s.ids) n += b.count(id);
            if (n >= s.amount) { br.guideDone.add(i); br.guideTries = 0; continue; }
            Want w = Want.of(s.fetch);
            if (w == null) { br.guideDone.add(i); continue; } // nothing it can fetch here: on to the next
            if (br.guideTries > 2) { br.noteFailure("guide:" + s.fetch, "couldn't finish " + s.text); br.guideDone.add(i); br.guideTries = 0; continue; }
            // GOAP prerequisite check: make sure required pickaxe tier / raw material is gathered first
            Want pre = MachineRunner.prerequisiteFor(br, w);
            if (pre != null) {
                br.want = pre; br.wantCount = b.count(pre.items) + 4; br.deliverToHome = false; br.after = Brain.Job.GO_HOME;
                br.startJob(Brain.Job.GATHER);
                br.guideRest = 160;
                return true;
            }
            br.guideTries++;
            br.want = w; br.wantCount = s.amount; br.deliverToHome = false; br.after = Brain.Job.GO_HOME; // kept, placed at base if machine/utility
            if (s.ids.length == 1 && s.ids[0] > 4 && s.ids[0] < 256) br.pendingPlaceId = s.ids[0];
            br.startJob(w.food() ? Brain.Job.HUNT : Brain.Job.GATHER);
            br.guideRest = 200;
            if (br.b.age % 3 == 0) br.say("Nothing to do, so I'm working on the guide: " + s.text + ".");
            return true;
        }
        return routine(br);
    }

    /**
     * Infinite independent-player progression: personality-weighted rotation across all survival jobs
     * (deep branch mining, woodcutting, farming/hunting, expanding the base with varied blueprints,
     * servicing real furnaces/modded machines, crafting modded gear, trading with other bots,
     * organizing storage, and exploring).
     */
    static boolean routine(Brain br) {
        BotEntity b = br.b;
        br.guideRest = 360;
        boolean night = Town.night(b.world);
        int r = br.personality().pickRoutineSlot(br.routineStep++);
        if (r == 2 && !br.hasFarm && !Guide.exists(319)) r = 1;
        if (r == 3 && (!b.hasHome || br.routineHouses >= 10)) r = 0;
        int mod = r == 4 ? modItem(br) : 0;
        if (r == 4 && mod == 0 && !MachineRunner.hasWork(br)) r = 0;
        if (r == 5 && (!b.hasHome || br.homeChest() == null)) r = 1;
        if (r == 6 && night && b.hasHome && br.routineHouses >= 1) r = 5;
        // Periodically try a friendly social trade/visit with another independent bot (when PvP is off)
        if ("off".equals(BotConfig.pvpMode) && !night && br.tradeCooldown <= 0 && r == 6 && br.trySocialTrade()) return true;
        String what;
        switch (r) {
            case 0: case 1: {
                Want w = Want.of(r == 0 ? "ores" : "wood");
                if (w == null) return false;
                br.want = w; br.wantCount = b.count(w.items) + (r == 0 ? 8 : 16); br.deliverToHome = b.hasHome && br.homeChest() != null; br.after = Brain.Job.GO_HOME;
                br.startJob(Brain.Job.GATHER);
                what = r == 0 ? "mining for ores" : "chopping wood";
                break;
            }
            case 2: {
                if (br.hasFarm) {
                    br.harvested = br.planted = 0;
                    br.startJob(Brain.Job.FARM);
                    what = "tending my farm";
                    break;
                }
                Want fw = Want.of("food");
                if (fw == null) return false;
                br.want = fw; br.wantCount = b.count(fw.items) + 4; br.deliverToHome = false; br.after = Brain.Job.GO_HOME;
                br.startJob(Brain.Job.HUNT);
                what = "hunting for food";
                break;
            }
            case 3: {
                String kind = br.personality().nextBuildKind(br.routineHouses);
                Blueprint p = Blueprint.of(kind, kind.equals("wall") ? 11 : 0);
                if (!br.startBaseBuild(p, br.routineHouses == 0)) return false;
                what = "expanding my base with a " + p.name;
                break;
            }
            case 4: {
                if (MachineRunner.hasWork(br)) {
                    br.startJob(Brain.Job.GO_HOME);
                    what = "running my base furnaces and machines";
                    break;
                }
                br.routineMade.add(mod);
                br.want = Want.forItem(mod); br.wantCount = b.count(mod) + 1;
                boolean placeable = mod > 96 && mod < 256 && Bots.block(mod) != null;
                br.deliverToHome = b.hasHome && !placeable && br.homeChest() != null;
                br.after = Brain.Job.GO_HOME;
                if (placeable) br.pendingPlaceId = mod;
                br.startJob(Brain.Job.GATHER);
                what = "making a " + Bots.name(mod) + " for my base";
                break;
            }
            case 5: {
                if (b.hasHome && br.homeChest() != null) {
                    br.startJob(Brain.Job.DEPOSIT);
                    what = "putting supplies away at home";
                    break;
                }
                // fall through to explore if no chest
            }
            default: {
                double a = Math.random() * Math.PI * 2;
                br.tx = (int) Math.floor(b.x + Math.cos(a) * 64); br.tz = (int) Math.floor(b.z + Math.sin(a) * 64); br.ty = b.world.getTopY(br.tx, br.tz);
                br.startJob(Brain.Job.EXPLORE);
                what = "exploring";
            }
        }
        if (b.age % 4 == 0) br.say("All caught up on the guide, so I'm " + what + ".");
        return true;
    }

    /** The next modded item this bot hasn't made whose parts are all plain things it can gather (0: none). */
    static int modItem(Brain br) {
        try {
            int best = 0, bestParts = Integer.MAX_VALUE;
            for (int id : Recipes.moddedOutputs()) {
                if (br.routineMade.contains(id) || Want.forItem(id) == null) continue;
                int[][] parts = Recipes.vanillaParts(id);
                if (parts == null) continue;
                int n = 0; for (int[] pt : parts) n += pt[2];
                if (n < bestParts) { bestParts = n; best = id; }
            }
            return best;
        } catch (Throwable t) { return 0; }
    }

    /** Now and then, for each bot: if its owner just finished a step, the first of the owner's bots says so. */
    static void watch(Brain br) {
        if (!BotConfig.progressionGuide || br.b.age % 100 != 0) return;
        PlayerEntity o = Bots.player(br.b.world, br.b.owner);
        if (o == null) return;
        for (BotEntity x : Bots.bots(br.b.world)) if (x.owner.equals(br.b.owner)) { if (x != br.b) return; break; } // one bot per owner speaks
        List<Integer> fresh = update(o);
        if (fresh.isEmpty()) return;
        String doneText = steps().get(fresh.get(fresh.size() - 1)).text;
        int n = next(o);
        br.say("Nice, " + o.name + ": done \"" + doneText + "\"." + (n < 0 ? " That's every step!" : " Next: " + steps().get(n).text + "."));
    }
}
