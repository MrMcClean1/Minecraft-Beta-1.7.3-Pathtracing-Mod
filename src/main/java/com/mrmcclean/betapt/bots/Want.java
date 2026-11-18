package com.mrmcclean.betapt.bots;

import net.minecraft.block.Block;

import java.util.*;

/**
 * What a word like "iron" means to a bot: which blocks to mine, which items count toward the goal, and whether it has
 * to smelt (iron ore into ingots) or hunt (pork, wool, leather). Unknown words are matched against block names, so
 * modded ores (IndustrialCraft copper, tin, uranium...) work too.
 */
public final class Want {
    public final String label;
    public final Set<Integer> mine = new HashSet<>(), items = new HashSet<>();
    public int smeltFrom, smeltTo;
    public String[] prey;
    /** Ores: dig a staircase down to where they are when none are in sight. */
    public boolean underground;
    /** Made at a crafting grid (any recipe in the game, modded too): the item id; parts are gathered as needed. */
    public int craft;

    private Want(String label) { this.label = label; }

    public boolean food() { return prey != null; }

    public boolean prey(String cls) {
        if (prey == null) return false;
        for (String p : prey) if (cls.contains(p)) return true;
        return false;
    }

    private static Want w(String label, int[] mine, int... items) {
        Want w = new Want(label);
        for (int m : mine) w.mine.add(m);
        for (int i : items) w.items.add(i);
        return w;
    }

    private static Want hunt(String label, String[] prey, int... items) {
        Want w = new Want(label);
        w.prey = prey;
        for (int i : items) w.items.add(i);
        return w;
    }

    public static Want of(String word) {
        if (word == null) return null;
        String t = word.toLowerCase(Locale.ROOT).trim().replaceAll("s$", "").replace("blocks", "").replace("block", "").trim();
        switch (t) {
            case "wood": case "log": case "lumber": case "timber": case "tree": case "oak": return w("wood", new int[]{17}, 17);
            case "plank": case "wooden plank": case "wood plank": { Want w = w("wood", new int[]{17}, 17); return w; }
            case "stone": case "cobble": case "cobblestone": case "rock": { Want w = w("cobblestone", new int[]{1, 4}, 4); w.underground = true; return w; } // under the dirt: dig down to it
            case "dirt": case "soil": return w("dirt", new int[]{2, 3}, 3);
            case "sand": return w("sand", new int[]{12}, 12);
            case "gravel": return w("gravel", new int[]{13}, 13);
            case "flint": return w("flint", new int[]{13}, 318);
            case "clay": return w("clay", new int[]{82}, 337);
            case "coal": case "coal ore": { Want w = w("coal", new int[]{16}, 263); w.underground = true; return w; }
            case "iron ore": { Want w = w("iron ore", new int[]{15}, 15); w.underground = true; return w; }
            case "iron": case "iron ingot": { Want w = w("iron", new int[]{15}, 265); w.smeltFrom = 15; w.smeltTo = 265; w.underground = true; return w; }
            case "gold ore": { Want w = w("gold ore", new int[]{14}, 14); w.underground = true; return w; }
            case "gold": case "gold ingot": { Want w = w("gold", new int[]{14}, 266); w.smeltFrom = 14; w.smeltTo = 266; w.underground = true; return w; }
            case "glass": { Want w = w("glass", new int[]{12}, 20); w.smeltFrom = 12; w.smeltTo = 20; return w; }
            case "diamond": case "diamond ore": { Want w = w("diamonds", new int[]{56}, 264); w.underground = true; return w; }
            case "redstone": case "redstone ore": { Want w = w("redstone", new int[]{73, 74}, 331); w.underground = true; return w; }
            case "lapi": case "lapis": case "lapis lazuli": { Want w = w("lapis", new int[]{21}, 351); w.underground = true; return w; }
            case "obsidian": return w("obsidian", new int[]{49}, 49);
            case "sugar cane": case "sugarcane": case "reed": case "cane": return w("sugar cane", new int[]{83}, 338);
            case "cactu": case "cactus": return w("cactus", new int[]{81}, 81);
            case "snow": case "snowball": return w("snowballs", new int[]{78, 80}, 332);
            case "glowstone": case "glowstone dust": return w("glowstone", new int[]{89}, 348);
            case "netherrack": return w("netherrack", new int[]{87}, 87);
            case "soul sand": return w("soul sand", new int[]{88}, 88);
            case "pumpkin": return w("pumpkins", new int[]{86}, 86);
            case "mushroom": return w("mushrooms", new int[]{39, 40}, 39, 40);
            case "flower": case "rose": case "dandelion": return w("flowers", new int[]{37, 38}, 37, 38);
            case "sapling": return w("saplings", new int[]{18}, 6);
            case "apple": return w("apples", new int[]{18}, 260);
            case "ore": case "ores": case "mining": { Want w = w("ores", new int[]{16, 15, 14, 21, 56, 73, 74}, 263, 15, 14, 264, 331, 351); w.underground = true; return w; }
            case "seed": case "wheat seed": return w("seeds", new int[]{31}, 295);
            case "food": case "meat": case "pork": case "porkchop": case "pork chop": return hunt("pork", new String[]{"pig"}, 319, 320);
            case "wool": return hunt("wool", new String[]{"sheep"}, 35);
            case "leather": return hunt("leather", new String[]{"cow"}, 334);
            case "feather": return hunt("feathers", new String[]{"chicken"}, 288);
            case "egg": return hunt("eggs", new String[]{"chicken"}, 344);
            case "string": return hunt("string", new String[]{"spider"}, 287);
            case "bone": return hunt("bones", new String[]{"skeleton"}, 352);
            case "gunpowder": case "sulphur": case "sulfur": return hunt("gunpowder", new String[]{"creeper"}, 289);
            case "slime": case "slimeball": case "slime ball": return hunt("slime balls", new String[]{"slime"}, 341);
        }
        // an item made by a recipe (a bucket, copper cable, a BuildCraft gear): crafted, its parts gathered as needed
        int made = inForItem ? 0 : Recipes.find(t);
        if (made > 0 && (Recipes.isItem(made) || Recipes.craftable(made) && !Bots.key(made).contains("ore"))) { Want f = forItem(made); if (f != null) return f; }
        // anything else: blocks whose name has the word (modded ores included)
        String key = t.replace(" ", "");
        Want w = new Want(word);
        Random r = new Random(1);
        for (int id = 1; id < Block.BLOCKS.length; id++) {
            Block b = Bots.block(id);
            if (b == null) continue;
            String k = Bots.key(id).replace(" ", "");
            if (!k.contains(key)) continue;
            if (key.length() < 3 && !k.equals(key)) continue;
            w.mine.add(id);
            int drop = b.getDroppedItemId(0, r);
            w.items.add(drop > 0 ? drop : id);
        }
        if (w.mine.isEmpty()) { if (made > 0) return forItem(made); return null; }
        // prefer ores when the word names a material ("copper" -> copper ore, not copper blocks someone built)
        Set<Integer> ores = new HashSet<>();
        for (int id : w.mine) if (Bots.key(id).contains("ore")) ores.add(id);
        if (!ores.isEmpty()) { w.mine.retainAll(ores); w.underground = true; }
        return w;
    }

    private static final String[] WORDS = {"wood", "cobblestone", "dirt", "sand", "gravel", "flint", "clay", "coal", "iron", "gold", "diamond",
            "redstone", "lapis", "obsidian", "sugar cane", "cactus", "snowball", "glowstone", "netherrack", "soul sand", "pumpkin", "mushroom",
            "flower", "sapling", "apple", "seed", "pork", "wool", "leather", "feather", "egg", "string", "bone", "gunpowder", "slime"};

    /** How to get one item by id: a word it already knows, a block that drops it, the furnace, or a recipe. Null if no way. */
    private static boolean inForItem;
    static Want forItem(int id) {
        if (id == 20) { Want g = w("glass", new int[]{12}, 20); g.smeltFrom = 12; g.smeltTo = 20; return g; }
        inForItem = true;
        try { for (String word : WORDS) { Want w = of(word); if (w != null && w.items.contains(id) && w.craft == 0) return w; } }
        finally { inForItem = false; }
        String name = Names.name(id);
        Set<Integer> drop = Recipes.droppedBy(id);
        if (!Bots.key(id).contains("ore")) drop.remove(Integer.valueOf(id)); // its own block put down somewhere (a torch, a chest): not a source
        int in = Recipes.smeltInput(id);
        Set<Integer> src = in > 0 && in != id ? Recipes.droppedBy(in) : new HashSet<>();
        boolean dropOre = false, srcOre = false;
        for (int m : drop) if (Bots.key(m).contains("ore")) dropOre = true;
        for (int m : src) if (Bots.key(m).contains("ore")) srcOre = true;
        // ores first (copper ore smelts into ingots, redstone ore drops dust), then the crafting grid, then anything else
        if (srcOre) return smelted(name, id, in, src);
        if (dropOre) return mined(name, id, drop);
        if (Recipes.craftable(id)) { Want w = new Want(name); w.items.add(id); w.craft = id; return w; }
        if (!src.isEmpty()) return smelted(name, id, in, src);
        if (!drop.isEmpty()) return mined(name, id, drop);
        return null;
    }

    private static Want mined(String name, int id, Set<Integer> from) {
        Want w = new Want(name);
        w.mine.addAll(from); w.items.add(id);
        for (int m : from) if (Bots.key(m).contains("ore")) w.underground = true;
        return w;
    }

    private static Want smelted(String name, int id, int in, Set<Integer> from) {
        Want w = mined(name, id, from);
        w.smeltFrom = in; w.smeltTo = id;
        return w;
    }
}
