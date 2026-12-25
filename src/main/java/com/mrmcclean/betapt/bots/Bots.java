package com.mrmcclean.betapt.bots;

import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.block.Block;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.world.World;

import java.util.*;
import java.util.function.Function;

/**
 * The bots' glue: chat in (orders and /bot commands), chat out, spawning, and shared per-tick work. Single player and
 * server alike; the client-only and server-only halves live in BotsClient and the server mixin.
 */
public final class Bots {
    private Bots() {}

    public static final org.apache.logging.log4j.Logger LOG = org.apache.logging.log4j.LogManager.getLogger("ClassicBots");
    /** Makes bot entities; the modpack swaps in one that also syncs to multiplayer clients. */
    public static Function<World, BotEntity> factory = BotEntity::new;
    /** Sends a line to everyone on a server (set by the server side); null in single player. */
    public static java.util.function.Consumer<String> serverChat;
    private static boolean loaded;
    private static long lastTick = -1;
    private static final java.util.Map<String, double[]> SPECTATE_RETURN = new java.util.HashMap<>();
    private static final java.util.Map<String, Boolean> SPECTATE_PREV_INVULN = new java.util.HashMap<>();

    public static void init() {
        if (loaded) return;
        loaded = true;
        BotConfig.load(new java.io.File(FabricLoader.getInstance().getConfigDir().toFile(), ""));
        Guide.load(new java.io.File(FabricLoader.getInstance().getConfigDir().toFile(), ""));
        LOG.info("Classic Bots {} (say /bot help in chat)", BotConfig.enabled ? "on" : "off; /bot on or enabled=true in config/classicbots.properties");
    }

    /** Called once from the mod's initializer: the bot's entity class (saved as "ClassicBot") and how to make one. */
    public static void setup(Class<? extends BotEntity> cls, Function<World, BotEntity> make) {
        factory = make;
        com.mrmcclean.betapt.bots.mixin.EntityRegistryInvoker.classicbots$register(cls, "ClassicBot", 120);
        init();
    }

    public static void log(String s) { LOG.info(s); }

    /** The block for an id, or null (StationAPI worlds can hold ids past the table). */
    public static Block block(int id) { return id > 0 && id < Block.BLOCKS.length ? Block.BLOCKS[id] : null; }

    static void tickShared(World w) {
        long t = w.getTime();
        if (t == lastTick) return;
        lastTick = t;
        Model.poll();
        BotState.tick(w);
        if (BotConfig.showOnMap && client() && t % 40 == 0) try { BotsClient.markers(w); } catch (Throwable ignored) {}
    }

    static boolean client() { return FabricLoader.getInstance().getEnvironmentType() == EnvType.CLIENT; }

    public static void broadcast(World w, String msg) {
        if (serverChat != null && !client()) serverChat.accept(msg);
        else if (client()) BotsClient.show(msg);
        LOG.info(msg);
    }

    /** To one player (a command's answer). */
    static void tell(PlayerEntity p, String msg) {
        if (p == null) { LOG.info(msg); return; }
        Names.tell(p, msg);
    }

    public static PlayerEntity player(World w, String name) {
        if (name == null || name.isEmpty()) return null;
        for (Object o : w.players) if (name.equals(((PlayerEntity) o).name)) return (PlayerEntity) o;
        return null;
    }

    public static List<BotEntity> bots(World w) {
        List<BotEntity> l = new ArrayList<>();
        for (Object o : w.entities) if (o instanceof BotEntity && !((BotEntity) o).dead) l.add((BotEntity) o);
        return l;
    }

    // ------------------------------------------------------------------ names

    /** A block's or item's name key, lowercase (see Names). */
    public static String key(int id) { return Names.key(id); }

    /** What players call it. */
    public static String name(int id) { return Names.name(id); }

    // ------------------------------------------------------------------ chat in

    /** A player said something. True if it was a /bot command (and shouldn't go further). */
    /** The last line a player typed, whole (the bot test checks a long one arrives in one piece). */
    public static String lastTyped = "";

    public static boolean chat(PlayerEntity p, String msg) {
        if (msg != null) lastTyped = msg;
        init();
        String m = msg.trim();
        if (m.toLowerCase(Locale.ROOT).startsWith("/bot")) { command(p, m.substring(4).trim()); return true; }
        if (!BotConfig.enabled || p == null) return false;
        List<BotEntity> mine = bots(p.world);
        if (mine.isEmpty()) return false;
        Map<String, BotEntity> byName = new LinkedHashMap<>();
        for (BotEntity b : mine) byName.put(b.botName(), b);
        String to = Orders.addressee(m, byName.keySet());
        if (to == null) return false;
        String text = Orders.strip(m, to.equals("all") ? m.toLowerCase(Locale.ROOT).startsWith("bots") ? "bots" : m.toLowerCase(Locale.ROOT).startsWith("all bots") ? "all bots" : "everyone" : to);
        Orders.Order o = Orders.parse(text);
        for (BotEntity b : mine) {
            if (!to.equals("all") && !b.botName().equals(to)) continue;
            if (to.equals("all") && !b.owner.equals(p.name) && !BotConfig.anyoneCommands) continue;
            boolean mayOrder = b.owner.equals(p.name) || BotConfig.anyoneCommands;
            if (BotConfig.machineDoctor && MachineDoctor.asked(text)) { if (!to.equals("all")) b.brain.say(MachineDoctor.answer(p)); continue; }
            if (o.kind != Orders.Kind.NONE) {
                if (mayOrder) b.brain.order(p, o, text);
                else b.brain.say("Sorry, I only take orders from " + b.owner + ".");
            } else if (!to.equals("all")) b.brain.chat(p, text);
        }
        return false;
    }

    private static Object autoSpawnedIn;
    private static int autoSpawnWait;

    /**
     * Bots join you by themselves (autoSpawn, 3 by default, as Tekkit): a few seconds after you enter a world where
     * you have no bots yet, once per world. Not during the bot test (it makes its own).
     */
    public static void autoSpawn(PlayerEntity p, Object world) {
        if (p == null || world == null || !BotConfig.enabled || BotTest.ON || otherTest()) return;
        World w = p.world;
        if (w != null && w.isRemote) return; // joined a server: bots there are the server's (asking here only said "this server doesn't have them")
        if (w != null) BotState.tick(w);
        if (BotConfig.autoSpawn > 0 && autoSpawnedIn != world) {
            if (++autoSpawnWait < 100) return; // let the world settle first
            autoSpawnWait = 0;
            autoSpawnedIn = world;
            if (w != null && !w.isRemote && BotState.reconcile(w, p)) return;
            spawnUpTo(p);
            if (w != null && !w.isRemote) BotState.save(w);
            return;
        }
        if (++autoTownWait >= 600) { autoTownWait = 0; autoTown(p); } // every half a minute
    }

    private static int autoTownWait;
    private static java.lang.reflect.Method tracerTest;

    /** A test of the game itself (the path tracer's) is running: no bots join or found towns then (they'd walk into its pictures). */
    static boolean otherTest() {
        if (TestQuiet.on()) return true;
        try {
            if (tracerTest == null) { tracerTest = Class.forName("com.mrmcclean.betapt.test.ModTest", false, Bots.class.getClassLoader()).getDeclaredMethod("running"); tracerTest.setAccessible(true); }
            return (Boolean) tracerTest.invoke(null);
        } catch (Throwable t) { return false; }
    }

    /**
     * Towns found themselves (towns on, the default): three or more of your bots on their own, none of them in a town
     * or called off one (/bot town stop), found one where the first of them stands. What it said, or null.
     */
    static String autoTown(PlayerEntity p) {
        if (!BotConfig.towns || p == null) return null;
        List<BotEntity> free = new ArrayList<>();
        for (BotEntity b : bots(p.world)) {
            if (!b.owner.equals(p.name)) continue;
            if (b.brain.town != null || b.brain.townLeft) return null;
            if (b.brain.mode == Brain.Mode.AUTO) free.add(b);
        }
        if (free.size() < 3) return null;
        BotEntity c = free.get(0);
        for (BotEntity b : free) if (b.hasHome) { c = b; break; } // centred on a home one of them has, or where the first stands
        String s = Town.found(p.world, c.hasHome ? c.homeX : (int) Math.floor(c.x), c.hasHome ? c.homeY : (int) Math.floor(c.boundingBox.minY + 0.01), c.hasHome ? c.homeZ : (int) Math.floor(c.z), free);
        tell(p, s + ". They did it on their own: /bot town stop calls it off.");
        return s;
    }

    private static double[] safeSpot;

    /**
     * Player invulnerability (invulnerable=false by default): every hurt is turned away (BotTestPlayerMixin); here, each
     * client tick, health back to full, no burning or drowning, and out of the void: back up where it last stood.
     */
    public static void keepSafe(PlayerEntity p) {
        if (p == null || !BotConfig.invulnerable) return;
        if (p.health > 0 && p.health < 20) p.health = 20;
        p.fireTicks = 0; p.air = 300;
        if (p.onGround && p.y > 0) safeSpot = new double[]{p.x, p.y, p.z};
        else if (p.y < -32 && safeSpot != null) { p.setPosition(safeSpot[0], safeSpot[1] + 1, safeSpot[2]); p.velocityY = 0; }
    }

    /** Your bots made up to autoSpawn (the bot test checks it); how many it made. */
    static int spawnUpTo(PlayerEntity p) {
        int mine = 0, made = 0;
        for (BotEntity b : bots(p.world)) if (b.owner.equals(p.name)) mine++;
        for (int i = mine; i < Math.min(BotConfig.autoSpawn, BotConfig.maxBotsPerPlayer); i++) { command(p, "spawn"); made++; }
        return made;
    }

    private static void command(PlayerEntity p, String args) {
        String[] a = args.isEmpty() ? new String[]{"help"} : args.split("\\s+");
        String c = a[0].toLowerCase(Locale.ROOT);
        World w = p != null ? p.world : null;
        switch (c) {
            case "on": case "off":
                BotConfig.enabled = c.equals("on"); BotConfig.save();
                tell(p, "Bots are " + c + "." + (BotConfig.enabled ? " /bot spawn [name] to make one." : ""));
                return;
            case "spawn": case "new": case "add": {
                if (!BotConfig.enabled) { tell(p, "Bots are off. /bot on first."); return; }
                if (p == null) return;
                int mineCount = 0;
                Set<String> used = new HashSet<>();
                for (BotEntity b : bots(w)) { used.add(b.botName().toLowerCase(Locale.ROOT)); if (b.owner.equals(p.name)) mineCount++; }
                if (mineCount >= BotConfig.maxBotsPerPlayer) { tell(p, "You have " + mineCount + " bots already (maxBotsPerPlayer)."); return; }
                String name = a.length > 1 ? a[1].replaceAll("[^A-Za-z0-9_]", "") : null;
                if (name == null || name.isEmpty()) for (String n : BotConfig.botNames) if (!used.contains(n.toLowerCase(Locale.ROOT))) { name = n; break; }
                if (name == null || used.contains(name.toLowerCase(Locale.ROOT))) { tell(p, "That name is taken."); return; }
                BotEntity b = factory.apply(w);
                b.setBotName(name);
                b.owner = p.name;
                double ang = Math.toRadians(p.yaw);
                b.setPositionAndAngles(p.x - Math.sin(ang) * 2, p.y - p.standingEyeHeight + 0.1, p.z + Math.cos(ang) * 2, p.yaw + 180, 0);
                if (w.isRemote) { tell(p, "Bots run on the server; this server doesn't have them."); return; }
                w.spawnEntity(b);
                BotState.save(w);
                b.brain.say("Hi " + p.name + "! I'll get on with things myself. Tell me what to do any time, like \"" + name + " follow me\" or \"" + name + " bring me 16 wood\", and \"" + name + " do your own thing\" sends me back to it.");
                return;
            }
            case "save": {
                int saved = BotState.save(w);
                tell(p, "Saved bot state (" + saved + " bots).");
                return;
            }
            case "next": { // the progression guide's next step for you
                if (p != null) tell(p, Guide.nextLine(p));
                return;
            }
            case "chat": { // what bots say: /bot chat all|replies|off
                String t = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "";
                if (t.equals("all") || t.equals("replies") || t.equals("off")) { BotConfig.botChat = t; BotConfig.save(); }
                tell(p, "Bots' chat: " + BotConfig.botChat + (BotConfig.botChat.equals("all") ? " (answers and updates)" : BotConfig.botChat.equals("replies") ? " (only when you speak to them)" : " (silent)") + ". /bot chat all|replies|off");
                return;
            }
            case "invulnerable": { // the player takes no harm: /bot invulnerable on|off (off by default)
                String t = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "";
                if (t.equals("on") || t.equals("off")) { BotConfig.invulnerable = t.equals("on"); BotConfig.save(); }
                tell(p, "Player invulnerable: " + (BotConfig.invulnerable ? "on (nothing hurts you)" : "off") + ".");
                return;
            }
            case "nametags": { // names over the bots: /bot nametags on|off (on by default)
                String t = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "";
                if (t.equals("on") || t.equals("off")) { BotConfig.nametags = t.equals("on"); BotConfig.save(); }
                tell(p, "Names over the bots: " + (BotConfig.nametags ? "on" : "off") + ".");
                return;
            }
            case "guide": { // /bot guide on|off
                String t = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "";
                if (t.equals("on") || t.equals("off")) { BotConfig.progressionGuide = t.equals("on"); BotConfig.save(); }
                tell(p, "Progression guide: " + (BotConfig.progressionGuide ? "on (" + Guide.steps().size() + " steps here). Ask a bot \"what next?\" or /bot next." : "off (/bot guide on)."));
                return;
            }
            case "voice": { // optional voice chat: /bot voice on|off
                String t = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "";
                if (t.equals("on") || t.equals("off")) { BotConfig.voiceChat = t.equals("on"); BotConfig.save(); }
                tell(p, BotConfig.voiceChat ? Voice.describe(VoiceChat.gameDir) : "Voice chat is off (/bot voice on).");
                return;
            }
            case "doctor": { // optional machine help: /bot doctor on|off
                String t = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "";
                if (t.equals("on") || t.equals("off")) { BotConfig.machineDoctor = t.equals("on"); BotConfig.save(); }
                tell(p, "Machine help is " + (BotConfig.machineDoctor ? "on: look at a furnace and ask a bot \"why isn't this working?\"" : "off (/bot doctor on)") + ".");
                return;
            }
            case "town": { // optional bot towns: /bot town on|off|start|stop, or the status
                String t = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "";
                if (t.equals("on") || t.equals("off")) { BotConfig.towns = t.equals("on"); BotConfig.save(); tell(p, "Bot towns " + t + "."); return; }
                if (!BotConfig.towns) { tell(p, "Bot towns are off. /bot town on first."); return; }
                List<BotEntity> mine = new ArrayList<>();
                for (BotEntity b : bots(w)) if (p != null && (b.owner.equals(p.name) || BotConfig.anyoneCommands)) mine.add(b);
                if (t.equals("start") && p != null) { if (mine.isEmpty()) tell(p, "No bots of yours here."); else { tell(p, Town.found(p, mine)); BotState.save(w); } return; }
                if (t.equals("stop")) { for (BotEntity b : mine) { Town.leave(b); b.brain.townLeft = true; } BotState.save(w); tell(p, "The bots stop working on the town (its buildings stay)."); return; }
                tell(p, Town.status(w, bots(w)));
                return;
            }
            case "list": {
                List<BotEntity> l = bots(w);
                List<String> pend = BotState.pendingSummary();
                if (l.isEmpty() && pend.isEmpty()) { tell(p, "No bots nearby."); return; }
                for (BotEntity b : l) tell(p, b.botName() + " (" + b.owner + ") at " + (int) b.x + ", " + (int) b.y + ", " + (int) b.z + ": " + b.brain.statusLine());
                for (String s : pend) tell(p, s);
                return;
            }
            case "remove": case "dismiss": case "kill": {
                for (BotEntity b : bots(w)) if (a.length > 1 && b.botName().equalsIgnoreCase(a[1])) {
                    if (p != null && !b.owner.equals(p.name) && !BotConfig.anyoneCommands) { tell(p, "That's " + b.owner + "'s bot."); return; }
                    b.dropAll(); b.markDead(); BotState.removePending(w, b.botName()); tell(p, b.botName() + " left (dropped what it carried)."); return;
                }
                if (a.length > 1 && BotState.removePending(w, a[1])) { tell(p, a[1] + " dismissed from saved state."); return; }
                tell(p, "No bot called that nearby.");
                return;
            }
            case "f5": case "camera": {
                String t = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "";
                if (t.equals("behind") || t.equals("center")) com.mrmcclean.betapt.render.Camera.setThirdPersonStyle(0);
                else if (t.equals("shoulder") || t.equals("right") || t.equals("1.0.16")) com.mrmcclean.betapt.render.Camera.setThirdPersonStyle(1);
                else if (t.equals("left")) com.mrmcclean.betapt.render.Camera.setThirdPersonStyle(2);
                else com.mrmcclean.betapt.render.Camera.cycleThirdPersonStyle();
                int st = com.mrmcclean.betapt.render.Camera.thirdPersonStyle;
                tell(p, "[F5 Camera] " + (st == 1 ? "Shoulder Right (Aligned)" : (st == 2 ? "Shoulder Left (Aligned)" : "Centered (Aligned)")) + ".");
                return;
            }
            case "spectate": case "watch": case "return": {
                if (p == null) return;
                if (w != null && w.isRemote) { tell(p, "[Spectate] Local bot spectate is Singleplayer-only; on BetaPT-Modpack SMP servers the server handles /bot spectate."); return; }
                String t = a[0].equalsIgnoreCase("return") ? "return" : (a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "next");
                if (t.equals("return") || t.equals("stop") || t.equals("off")) {
                    double[] ret = SPECTATE_RETURN.remove(p.name);
                    if (ret == null) { tell(p, "[Spectate] Not currently spectating."); return; }
                    p.setPositionAndAngles(ret[0], ret[1], ret[2], (float) ret[3], (float) ret[4]);
                    BotConfig.invulnerable = SPECTATE_PREV_INVULN.remove(p.name) == Boolean.TRUE;
                    tell(p, "[Spectate] Restored your saved position.");
                    return;
                }
                if (!SPECTATE_RETURN.containsKey(p.name)) {
                    SPECTATE_RETURN.put(p.name, new double[]{p.x, p.y, p.z, p.yaw, p.pitch});
                    SPECTATE_PREV_INVULN.put(p.name, BotConfig.invulnerable);
                    BotConfig.invulnerable = true;
                }
                if (t.equals("world") || t.equals("free")) {
                    p.setPositionAndAngles(p.x, Math.min(120, p.y + 12), p.z, p.yaw, 25f);
                    tell(p, "[Spectate World] Vantage observer active (invulnerable). Use /bot spectate <name> to jump to a bot, or /bot return to go back.");
                    return;
                }
                List<BotEntity> l = bots(w);
                BotEntity target = null;
                for (BotEntity b : l) if (b.botName().equalsIgnoreCase(t)) { target = b; break; }
                if (target == null && !l.isEmpty()) target = l.get(0);
                if (target == null) { tell(p, "[Spectate] No bots active (/bot return to go back)."); return; }
                double rad = Math.toRadians(target.yaw);
                double rightX = -Math.cos(rad), rightZ = -Math.sin(rad);
                p.setPositionAndAngles(target.x + Math.sin(rad) * 3.0 + rightX * 0.85, target.y + 2.0, target.z - Math.cos(rad) * 3.0 + rightZ * 0.85, target.yaw, 18f);
                tell(p, "[Spectate] Watching " + target.botName() + " (" + target.brain.statusLine() + "). Use /bot return to restore your position.");
                return;
            }
            case "tp": case "bring": {
                for (BotEntity b : bots(w)) if (p != null && a.length > 1 && b.botName().equalsIgnoreCase(a[1])) { b.setPositionAndAngles(p.x, p.y - p.standingEyeHeight + 0.1, p.z, p.yaw, 0); BotState.save(w); return; }
                if (p != null && a.length > 1 && BotState.tpPending(w, p, a[1])) { tell(p, "Brought " + a[1] + " from saved state."); return; }
                tell(p, "No bot called that in this world.");
                return;
            }
            case "export": {
                tell(p, BotRoster.exportBots(w, p, a.length > 1 ? a[1] : null));
                return;
            }
            case "import": {
                tell(p, BotRoster.importBots(w, p, a.length > 1 ? a[1] : null));
                return;
            }
            case "pureai": {
                if (a.length > 1 && (a[1].equalsIgnoreCase("on") || a[1].equalsIgnoreCase("off") || a[1].equalsIgnoreCase("true") || a[1].equalsIgnoreCase("false"))) {
                    BotConfig.pureAiMode = a[1].equalsIgnoreCase("on") || a[1].equalsIgnoreCase("true");
                    BotConfig.save();
                }
                tell(p, "[PureAI] 2-tier raw motor mode is " + (BotConfig.pureAiMode ? "ON (" + BotConfig.pureAiModel + ")" : "OFF (scripted)") + ".");
                return;
            }
            case "model": {
                // "model off" frees the model's graphics memory for the path tracer; "model on" brings it back (the name stays)
                if (a.length > 1 && (a[1].equalsIgnoreCase("off") || a[1].equalsIgnoreCase("on"))) {
                    BotConfig.modelOn = a[1].equalsIgnoreCase("on"); BotConfig.save();
                    if (!BotConfig.modelOn) Model.unload();
                } else if (a.length > 1) { BotConfig.model = a[1]; if (a.length > 2) BotConfig.modelUrl = a[2]; BotConfig.modelOn = true; BotConfig.save(); }
                tell(p, "Model: " + (BotConfig.modelOn ? BotConfig.model + " at " + BotConfig.modelUrl + " (" + Model.status + ")" : "off") + ". Without it the bots still work by rules.");
                return;
            }
            case "grief": BotConfig.allowGrief = flag(a, BotConfig.allowGrief); BotConfig.save(); tell(p, "Bots may break built blocks: " + BotConfig.allowGrief); return;
            case "chests": BotConfig.othersChests = flag(a, BotConfig.othersChests); BotConfig.save(); tell(p, "Bots may use chests away from home: " + BotConfig.othersChests); return;
            case "anyone": BotConfig.anyoneCommands = flag(a, BotConfig.anyoneCommands); BotConfig.save(); tell(p, "Anyone may give bots orders: " + BotConfig.anyoneCommands); return;
            case "map": BotConfig.showOnMap = flag(a, BotConfig.showOnMap); BotConfig.save(); tell(p, "Bots on the minimap: " + BotConfig.showOnMap); return;
            case "timber": BotConfig.timber = flag(a, BotConfig.timber); BotConfig.save(); tell(p, "Bot timber (verified trees): " + (BotConfig.timber ? "on" : "off") + "."); return;
            case "pvp": { // optional PvP: /bot pvp off|bots|all (off by default)
                String t = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "";
                if (t.equals("bvb") || t.equals("bot")) t = "bots";
                else if (t.equals("ffa") || t.equals("on") || t.equals("players") || t.equals("player")) t = "all";
                if (t.equals("off") || t.equals("bots") || t.equals("all")) { BotConfig.pvpMode = t; BotConfig.save(); }
                String desc = BotConfig.pvpMode.equals("bots") ? "bots (bot vs bot)" : BotConfig.pvpMode.equals("all") ? "all (bot vs bot vs player)" : "off";
                tell(p, "Bot PvP: " + desc + ". /bot pvp off|bots|all");
                return;
            }
            default:
                tell(p, "/bot on|off, spawn [name], list, remove <name>, tp <name>, export [name], import [name], model [name] [url] | model off|on, grief|chests|anyone|map|timber on|off, pvp [off|bots|all], town [on|off|start|stop], doctor [on|off], voice [on|off], next, guide [on|off], nametags [on|off], chat [all|replies|off], invulnerable [on|off]");
                tell(p, "Talk to a bot by name: \"Ezra follow me\", \"Ezra bring me 16 iron\", \"Ezra set up a base here\",");
                tell(p, "\"Ezra keep me stocked with 32 coal\", \"Ezra put things away\", \"bots guard\". Right-click a bot to give it what you hold.");
        }
    }

    private static boolean flag(String[] a, boolean cur) { return a.length > 1 ? a[1].equalsIgnoreCase("on") || a[1].equalsIgnoreCase("true") : !cur; }
}
