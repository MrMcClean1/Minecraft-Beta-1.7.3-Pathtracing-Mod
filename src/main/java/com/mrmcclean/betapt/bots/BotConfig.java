package com.mrmcclean.betapt.bots;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.Properties;

/**
 * Settings for the bots, in config/classicbots.properties. Bots are on by default (MrMcClean, 2026-11-22); enabled=false
 * (or "/bot off" in chat, or the Bots screen) switches the whole bot system off: towns, the guide and names with it.
 * The same file works in single player and on a server; the server's copy decides there.
 */
public final class BotConfig {
    private BotConfig() {}

    public static boolean enabled = true;
    /** The chunks around bots stay loaded, so they go on wherever they are (BotKeep). */
    public static boolean keepLoaded = true;
    /** Bots make a player's sounds: footsteps, placing and digging blocks, getting hurt (sounds=false: silent). */
    public static boolean sounds = true;
    /** Bots more than 96 blocks from every player think every other tick (half the work, same walking). */
    public static boolean slowFarBots = true;
    /** Anyone may give orders to any bot (false: only the player who made it). */
    public static boolean anyoneCommands = false;
    /** Bots may take from and put into chests away from their home (their owner's base). */
    public static boolean othersChests = false;
    /** Bots may break built blocks (planks, cobblestone, glass, wool...), not just natural ones. */
    public static boolean allowGrief = false;
    /** Show bots on the minimap (Rei's Minimap waypoints, where the pack has it). */
    public static boolean showOnMap = true;
    /** Holding Tab in single player shows the bots (name, health, what each is doing): Options > Video Settings > Bots.... */
    public static boolean tabList = true;
    /** What a bot puts into a hut or house it has just built (Options > Video Settings > Bots...). */
    public static boolean houseDoor = true, houseTorches = true, houseBed = true, houseChest = true, houseFurnace = true;
    public static int maxBotsPerPlayer = 4;
    /** Bots that join you by themselves when you enter a world with none of yours yet (as Tekkit's autoSpawn; 0: none). */
    public static int autoSpawn = 3;
    /** Bot towns: on by default (MrMcClean, 2026-11-22), but nothing happens until /bot town start; a new plot every townDaysPerHouse days. */
    /** Progression guide (on by default): bots say what to do next ("what next?", /bot next) and fetch it ("help me with that"). */
    public static boolean progressionGuide = true;
    /** Names over the bots (on by default; /bot nametags off). */
    public static boolean nametags = true;
    /** The player takes no harm of any kind (off by default; for testing: /bot invulnerable on, or the Bots menu). */
    public static boolean invulnerable = false;
    /** What bots say in chat: all (answers and updates), replies (only when you speak to them), off (nothing). /bot chat. */
    public static String botChat = "replies"; // quiet unless spoken to (or working on your order); all: updates and small talk too
    /** Bot towns: off by default so each bot acts as an independent player (/bot town on or /bot town start to form a town). */
    public static boolean towns = false;
    public static int townDaysPerHouse = 1;
    /** Optional PvP mode (off by default): "off", "bots" (bot vs bot), or "all" (bot vs bot vs player). /bot pvp. */
    public static String pvpMode = "off";
    /** Bots fell whole verified trees when Timber is enabled (off via /bot timber off, Bots menu, or classicbots.properties). */
    public static boolean timber = true;
    /** Optional: "why isn't my furnace working?" answered by the bot (/bot doctor on). */
    public static boolean machineDoctor = false;
    /** Optional: voice chat (hold the voice key to talk to the bot you look at; bots' lines are spoken). Files in .minecraft/classicbots-voice. */
    public static boolean voiceChat = false;
    public static String voiceKey = "V", voiceStt = "auto", voiceTts = "auto";
    public static String voiceWhisper = "whisper-cli.exe", voiceWhisperModel = "ggml-base.en.bin", voicePiper = "piper.exe", voiceTtsModel = "en_US-libritts_r-medium.onnx";
    public static int voicePiperSpeakers = 1;
    /** Language model: an Ollama (or OpenAI-style) server. Empty url = no model; the bots still work by rules. */
    public static String modelUrl = envUrl("BOT_MODEL_URL", envUrl("OLLAMA_HOST", "http://127.0.0.1:11434"));
    public static String model = envStr("BOT_MODEL", "qwen3.5:4b");
    public static String modelApi = envStr("BOT_MODEL_API", "ollama");
    public static int modelTimeoutMs = 20000;
    public static int modelPerMinute = 12;
    public static boolean modelOn = true;
    /** Optional Pure-AI raw motor control (0.8b motor; default false so Hybrid Brain + Nav stay primary; toggle via /bot pureai on|off). */
    public static boolean pureAiMode = false;
    public static int microAiCombatRange = 8;
    public static int microAiRangedRange = 16;
    public static int microAiLongRange = 64;
    public static boolean allowNonOpSpectate = false;
    public static String pureAiModel = envStr("BOT_PURE_AI_MODEL", "minecraft-qwen:0.8b");
    public static int pureAiIntervalTicks = 12;
    /** Configurable bot name roster (comma-separated in classicbots.properties). */
    public static String[] botNames = Orders.NAMES;
    /** Optional path override for the cross-version bot roster (/bot export, /bot import); empty = ~/.minecraft-through-the-ages/bot-roster.properties. */
    public static String rosterFile = "";

    private static File file;

    public static void load(File configDir) {
        file = new File(configDir, "classicbots.properties");
        Properties p = new Properties();
        if (file.isFile()) try (FileInputStream in = new FileInputStream(file)) { p.load(in); } catch (Exception ignored) {}
        enabled = b(p, "enabled", enabled);
        keepLoaded = b(p, "keepLoaded", keepLoaded);
        sounds = b(p, "sounds", sounds);
        slowFarBots = b(p, "slowFarBots", slowFarBots);
        anyoneCommands = b(p, "anyoneCommands", anyoneCommands);
        othersChests = b(p, "othersChests", othersChests);
        allowGrief = b(p, "allowGrief", allowGrief);
        showOnMap = b(p, "showOnMap", showOnMap);
        tabList = b(p, "tabList", tabList);
        houseDoor = b(p, "house.door", houseDoor); houseTorches = b(p, "house.torches", houseTorches); houseBed = b(p, "house.bed", houseBed);
        houseChest = b(p, "house.chest", houseChest); houseFurnace = b(p, "house.furnace", houseFurnace);
        maxBotsPerPlayer = i(p, "maxBotsPerPlayer", maxBotsPerPlayer);
        autoSpawn = i(p, "autoSpawn", autoSpawn);
        progressionGuide = b(p, "progressionGuide", progressionGuide);
        nametags = b(p, "nametags", nametags);
        invulnerable = b(p, "invulnerable", invulnerable);
        botChat = p.getProperty("botChat", botChat).trim().toLowerCase(java.util.Locale.ROOT);
        if (!botChat.equals("all") && !botChat.equals("replies") && !botChat.equals("off")) botChat = "replies";
        towns = b(p, "towns", towns);
        townDaysPerHouse = i(p, "townDaysPerHouse", townDaysPerHouse);
        pvpMode = p.getProperty("pvp", pvpMode).trim().toLowerCase(java.util.Locale.ROOT);
        if (!pvpMode.equals("off") && !pvpMode.equals("bots") && !pvpMode.equals("all")) pvpMode = "off";
        timber = b(p, "timber", timber);
        machineDoctor = b(p, "machineDoctor", machineDoctor);
        voiceChat = b(p, "voiceChat", voiceChat);
        voiceKey = p.getProperty("voice.key", voiceKey).trim(); voiceStt = p.getProperty("voice.stt", voiceStt).trim(); voiceTts = p.getProperty("voice.tts", voiceTts).trim();
        voiceWhisper = p.getProperty("voice.whisper", voiceWhisper).trim(); voiceWhisperModel = p.getProperty("voice.whisperModel", voiceWhisperModel).trim();
        voicePiper = p.getProperty("voice.piper", voicePiper).trim(); voiceTtsModel = p.getProperty("voice.ttsModel", voiceTtsModel).trim();
        modelOn = b(p, "model.enabled", modelOn);
        modelUrl = p.getProperty("model.url", modelUrl).trim();
        model = p.getProperty("model.name", model).trim();
        modelApi = p.getProperty("model.api", modelApi).trim();
        modelTimeoutMs = i(p, "model.timeoutMs", modelTimeoutMs);
        modelPerMinute = i(p, "model.perMinute", modelPerMinute);
        pureAiMode = b(p, "pureAiMode", pureAiMode);
        microAiCombatRange = i(p, "microAiCombatRange", microAiCombatRange);
        microAiRangedRange = i(p, "microAiRangedRange", microAiRangedRange);
        microAiLongRange = i(p, "microAiLongRange", microAiLongRange);
        allowNonOpSpectate = b(p, "allowNonOpSpectate", allowNonOpSpectate);
        pureAiModel = p.getProperty("pureAiModel", pureAiModel).trim();
        pureAiIntervalTicks = i(p, "pureAiIntervalTicks", pureAiIntervalTicks);
        botNames = parseNames(p.getProperty("botNames", ""), Orders.NAMES);
        rosterFile = p.getProperty("rosterFile", rosterFile).trim();
        save();
    }

    public static void save() {
        if (file == null) return;
        Properties p = new Properties();
        p.setProperty("enabled", "" + enabled);
        p.setProperty("keepLoaded", "" + keepLoaded);
        p.setProperty("sounds", "" + sounds);
        p.setProperty("slowFarBots", "" + slowFarBots);
        p.setProperty("anyoneCommands", "" + anyoneCommands);
        p.setProperty("othersChests", "" + othersChests);
        p.setProperty("allowGrief", "" + allowGrief);
        p.setProperty("showOnMap", "" + showOnMap);
        p.setProperty("tabList", "" + tabList);
        p.setProperty("house.door", "" + houseDoor); p.setProperty("house.torches", "" + houseTorches); p.setProperty("house.bed", "" + houseBed);
        p.setProperty("house.chest", "" + houseChest); p.setProperty("house.furnace", "" + houseFurnace);
        p.setProperty("maxBotsPerPlayer", "" + maxBotsPerPlayer);
        p.setProperty("autoSpawn", "" + autoSpawn);
        p.setProperty("progressionGuide", "" + progressionGuide);
        p.setProperty("nametags", "" + nametags);
        p.setProperty("invulnerable", "" + invulnerable);
        p.setProperty("botChat", botChat);
        p.setProperty("towns", "" + towns);
        p.setProperty("townDaysPerHouse", "" + townDaysPerHouse);
        p.setProperty("pvp", pvpMode);
        p.setProperty("timber", "" + timber);
        p.setProperty("machineDoctor", "" + machineDoctor);
        p.setProperty("voiceChat", "" + voiceChat);
        p.setProperty("voice.key", voiceKey); p.setProperty("voice.stt", voiceStt); p.setProperty("voice.tts", voiceTts);
        p.setProperty("voice.whisper", voiceWhisper); p.setProperty("voice.whisperModel", voiceWhisperModel);
        p.setProperty("voice.piper", voicePiper); p.setProperty("voice.ttsModel", voiceTtsModel);
        p.setProperty("model.enabled", "" + modelOn);
        p.setProperty("model.url", modelUrl);
        p.setProperty("model.name", model);
        p.setProperty("model.api", modelApi);
        p.setProperty("model.timeoutMs", "" + modelTimeoutMs);
        p.setProperty("model.perMinute", "" + modelPerMinute);
        p.setProperty("pureAiMode", "" + pureAiMode);
        p.setProperty("microAiCombatRange", "" + microAiCombatRange);
        p.setProperty("microAiRangedRange", "" + microAiRangedRange);
        p.setProperty("microAiLongRange", "" + microAiLongRange);
        p.setProperty("allowNonOpSpectate", "" + allowNonOpSpectate);
        p.setProperty("pureAiModel", pureAiModel);
        p.setProperty("pureAiIntervalTicks", "" + pureAiIntervalTicks);
        p.setProperty("botNames", String.join(",", botNames));
        if (!rosterFile.isEmpty()) p.setProperty("rosterFile", rosterFile);
        file.getParentFile().mkdirs();
        try (FileOutputStream out = new FileOutputStream(file)) {
            p.store(out, "Classic Bots: AI helpers. enabled=true (or say /bot on) to use them; /bot help in chat");
        } catch (Exception ignored) {}
    }

    private static String envStr(String key, String def) {
        String v = System.getProperty(key);
        if (v == null || v.trim().isEmpty()) v = System.getenv(key);
        return (v != null && !v.trim().isEmpty()) ? v.trim() : def;
    }

    private static String envUrl(String key, String def) {
        String v = envStr(key, "");
        if (v.isEmpty()) return def;
        return (v.startsWith("http://") || v.startsWith("https://")) ? v : ("http://" + v);
    }

    private static String[] parseNames(String raw, String[] def) {
        if (raw == null || raw.trim().isEmpty()) return def;
        java.util.List<String> out = new java.util.ArrayList<>();
        for (String s : raw.split(",")) {
            String t = s.trim();
            if (!t.isEmpty()) out.add(t);
        }
        return out.isEmpty() ? def : out.toArray(new String[0]);
    }

    private static boolean b(Properties p, String k, boolean d) { return Boolean.parseBoolean(p.getProperty(k, "" + d).trim()); }
    private static int i(Properties p, String k, int d) { try { return Integer.parseInt(p.getProperty(k, "" + d).trim()); } catch (Exception e) { return d; } }
}
