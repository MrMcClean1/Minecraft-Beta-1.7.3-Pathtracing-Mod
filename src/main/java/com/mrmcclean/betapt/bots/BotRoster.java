package com.mrmcclean.betapt.bots;

import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.world.World;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.*;

/**
 * Cross-version Bot Roster export and import (/bot export [name], /bot import [name]) and Through the Ages
 * chapter progress writer (~/.minecraft-through-the-ages/bot-roster.properties and chapters.properties).
 */
public final class BotRoster {
    private BotRoster() {}

    public static final String ERA_NAME = "Beta 1.7.3";
    public static final String CHAPTER_KEY = "beta";

    private static final String[][] KEEPSAKES = {
            {"diamond_pickaxe", "278"}, {"diamond_sword", "276"}, {"diamond", "264"},
            {"golden_apple", "322"}, {"gold_ingot", "266"}, {"iron_pickaxe", "257"},
            {"iron_sword", "267"}, {"iron_ingot", "265"}, {"compass", "345"},
            {"clock", "347"}, {"bow", "261"}, {"bread", "297"},
            {"stone_pickaxe", "274"}, {"torch", "50"}, {"wooden_pickaxe", "270"}
    };

    public static File ttaDir() {
        return new File(System.getProperty("user.home"), ".minecraft-through-the-ages");
    }

    public static File rosterFile() {
        if (BotConfig.rosterFile != null && !BotConfig.rosterFile.isEmpty()) return new File(BotConfig.rosterFile);
        return new File(ttaDir(), "bot-roster.properties");
    }

    public static void recordChapter(String key, String player, int done, int total) {
        try {
            File dir = ttaDir();
            dir.mkdirs();
            File f = new File(dir, "chapters.properties");
            Properties p = loadProps(f);
            int prev = 0;
            try { prev = Integer.parseInt(p.getProperty(key + ".done", "0").trim()); } catch (Exception ignored) {}
            if (done >= prev) {
                p.setProperty(key + ".done", String.valueOf(done));
                p.setProperty(key + ".total", String.valueOf(total));
                if (player != null && !player.isEmpty()) p.setProperty(key + ".player", player);
                if (total > 0 && done >= total) p.setProperty(key + ".completed", "true");
                try (FileOutputStream out = new FileOutputStream(f)) {
                    p.store(out, "Through the Ages: cross-version chapter progression");
                }
            }
        } catch (Throwable ignored) {}
    }

    public static String exportBots(World w, PlayerEntity p, String filterName) {
        if (w == null || w.isRemote) return "Export runs on the world host (single player or server).";
        List<BotEntity> picked = new ArrayList<>();
        for (BotEntity b : Bots.bots(w)) {
            if (p != null && !b.owner.equalsIgnoreCase(p.name) && !BotConfig.anyoneCommands) continue;
            if (filterName != null && !b.botName().equalsIgnoreCase(filterName)) continue;
            picked.add(b);
        }
        if (picked.isEmpty()) return filterName == null ? "No bots of yours to export." : "No bot named " + filterName + " found.";

        File f = rosterFile();
        Map<String, Map<String, String>> entries = readEntries(loadProps(f));
        for (BotEntity b : picked) {
            String key = b.botName().toLowerCase(Locale.ROOT);
            Map<String, String> row = entries.computeIfAbsent(key, k -> new LinkedHashMap<>());
            row.put("name", b.botName());
            row.put("owner", b.owner == null ? "" : b.owner);
            row.put("archetype", b.brain.personality().archetype.label);
            row.put("origin", ERA_NAME);
            String keepsake = pickKeepsake(b);
            if (!keepsake.isEmpty()) row.put("keepsake", keepsake);
            String diary = recentDiary(b);
            if (!diary.isEmpty()) row.put("diary", diary);
            row.put("chapters", mergeChapter(row.getOrDefault("chapters", ""), ERA_NAME));
            long worldDays = Math.max(1L, (w.getTime() / 24000L) + 1L);
            row.put("stats", "days=" + worldDays + ",entries=" + b.brain.diary.size());
        }
        if (!writeEntries(f, entries)) return "Could not write roster file: " + f.getAbsolutePath();
        return "Exported " + picked.size() + " bot" + (picked.size() == 1 ? "" : "s") + " to " + f.getName() + " (Through the Ages roster).";
    }

    public static String importBots(World w, PlayerEntity p, String filterName) {
        if (w == null || p == null || w.isRemote) return "Import runs on the world host (single player or server).";
        File f = rosterFile();
        if (!f.isFile()) return "No bot roster found yet (" + f.getAbsolutePath() + "). Use /bot export in another version first.";
        Map<String, Map<String, String>> entries = readEntries(loadProps(f));
        if (entries.isEmpty()) return "The bot roster file is empty.";

        Set<String> existing = new HashSet<>();
        int mineCount = 0;
        for (BotEntity b : Bots.bots(w)) {
            existing.add(b.botName().toLowerCase(Locale.ROOT));
            if (b.owner.equalsIgnoreCase(p.name)) mineCount++;
        }

        int imported = 0;
        StringBuilder names = new StringBuilder();
        for (Map<String, String> row : entries.values()) {
            String name = row.getOrDefault("name", "").trim();
            if (name.isEmpty()) continue;
            if (filterName != null && !name.equalsIgnoreCase(filterName)) continue;
            if (existing.contains(name.toLowerCase(Locale.ROOT))) continue;
            if (mineCount >= BotConfig.maxBotsPerPlayer) break;

            BotEntity b = Bots.factory.apply(w);
            b.setBotName(name);
            b.owner = p.name;
            double ang = Math.toRadians(p.yaw) + imported * 0.6;
            b.setPositionAndAngles(p.x - Math.sin(ang) * 2.2, p.y - p.standingEyeHeight + 0.1, p.z + Math.cos(ang) * 2.2, p.yaw + 180, 0);
            String origin = row.getOrDefault("origin", "another age");
            String keepsake = row.getOrDefault("keepsake", "");
            ItemStack ks = resolveKeepsake(keepsake);
            if (ks != null) { b.inv[0] = ks; b.hold(ks); }
            String diary = row.getOrDefault("diary", "");
            if (!diary.isEmpty()) {
                for (String note : diary.split("\\|")) {
                    String trimmed = note.trim();
                    if (!trimmed.isEmpty()) b.brain.remember(trimmed);
                }
            }
            b.brain.remember("Arrived from " + origin);
            w.spawnEntity(b);
            existing.add(name.toLowerCase(Locale.ROOT));
            mineCount++;
            imported++;
            if (names.length() > 0) names.append(", ");
            names.append(name);
            String ksText = ks == null ? "" : " Still got my " + keepsake.replace('_', ' ') + ".";
            String chaptersVisited = row.getOrDefault("chapters", "");
            String chText = chaptersVisited.contains(",") ? " Been through: " + chaptersVisited + "." : "";
            b.brain.say("Made it here from " + origin + ", " + p.name + "!" + ksText + chText);
        }
        if (imported == 0) {
            return filterName != null ? "Could not import " + filterName + " (already here, not in roster, or maxBotsPerPlayer reached)."
                    : "No new bots to import (already here or maxBotsPerPlayer reached).";
        }
        BotState.save(w);
        return "Imported " + imported + " bot" + (imported == 1 ? "" : "s") + ": " + names + ".";
    }

    private static String pickKeepsake(BotEntity b) {
        for (String[] pair : KEEPSAKES) {
            int id = Integer.parseInt(pair[1]);
            for (ItemStack s : b.inv) if (s != null && s.itemId == id) return pair[0];
        }
        return "wooden_pickaxe";
    }

    private static ItemStack resolveKeepsake(String keepsake) {
        if (keepsake == null || keepsake.isEmpty()) return null;
        for (String[] pair : KEEPSAKES) {
            if (pair[0].equalsIgnoreCase(keepsake)) {
                int id = Integer.parseInt(pair[1]);
                if (id > 0 && id < Item.ITEMS.length && Item.ITEMS[id] != null) return new ItemStack(id, 1, 0);
            }
        }
        return new ItemStack(270, 1, 0);
    }

    private static String recentDiary(BotEntity b) {
        List<String> list = new ArrayList<>(b.brain.diary);
        int from = Math.max(0, list.size() - 3);
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < list.size(); i++) {
            if (sb.length() > 0) sb.append(" | ");
            sb.append(list.get(i).replace('\n', ' '));
        }
        return sb.toString();
    }

    private static String mergeChapter(String prev, String era) {
        Set<String> set = new LinkedHashSet<>();
        for (String s : prev.split(",")) if (!s.trim().isEmpty()) set.add(s.trim());
        set.add(era);
        return String.join(", ", set);
    }

    private static Properties loadProps(File f) {
        Properties pr = new Properties();
        if (f.isFile()) try (FileInputStream in = new FileInputStream(f)) { pr.load(in); } catch (Exception ignored) {}
        return pr;
    }

    private static Map<String, Map<String, String>> readEntries(Properties pr) {
        Map<String, Map<String, String>> out = new LinkedHashMap<>();
        int count = 0;
        try { count = Integer.parseInt(pr.getProperty("count", "0").trim()); } catch (Exception ignored) {}
        for (int i = 0; i < count; i++) {
            String pre = "bot." + i + ".";
            String name = pr.getProperty(pre + "name", "").trim();
            if (name.isEmpty()) continue;
            Map<String, String> row = new LinkedHashMap<>();
            for (String k : new String[]{"name", "owner", "archetype", "origin", "keepsake", "diary", "chapters", "stats"}) {
                String v = pr.getProperty(pre + k);
                if (v != null) row.put(k, v);
            }
            out.put(name.toLowerCase(Locale.ROOT), row);
        }
        return out;
    }

    private static boolean writeEntries(File f, Map<String, Map<String, String>> entries) {
        Properties pr = new Properties();
        pr.setProperty("count", String.valueOf(entries.size()));
        int i = 0;
        for (Map<String, String> row : entries.values()) {
            String pre = "bot." + i + ".";
            for (Map.Entry<String, String> e : row.entrySet()) pr.setProperty(pre + e.getKey(), e.getValue());
            i++;
        }
        File parent = f.getParentFile();
        if (parent != null) parent.mkdirs();
        try (FileOutputStream out = new FileOutputStream(f)) {
            pr.store(out, "Through the Ages: portable cross-version bot roster (/bot export, /bot import)");
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
