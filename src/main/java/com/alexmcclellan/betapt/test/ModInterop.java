package com.alexmcclellan.betapt.test;

import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Modpack test, "interop" part: do the mods get in each other's way? Nothing is changed, it only reads the game's
 * tables after everything has loaded: keys bound twice, entity and block-entity IDs claimed twice (the later mod
 * silently wins), crafting recipes with the same pattern but different results (only the first one can ever be
 * made), recipes that use an item that doesn't exist, and blocks/items with no display name.
 */
final class ModInterop {
    private ModInterop() {}

    static String report(Minecraft mc) {
        StringBuilder r = new StringBuilder("\nMod interaction checks\n");
        try { keys(mc, r); } catch (Throwable t) { r.append("  keys: check failed: ").append(t).append('\n'); }
        try { entities(r); } catch (Throwable t) { r.append("  entities: check failed: ").append(t).append('\n'); }
        try { blockEntities(r); } catch (Throwable t) { r.append("  block entities: check failed: ").append(t).append('\n'); }
        try { recipes(r); } catch (Throwable t) { r.append("  recipes: check failed: ").append(t).append('\n'); }
        try { smelting(r); } catch (Throwable t) { r.append("  smelting: check failed: ").append(t).append('\n'); }
        try { names(r); } catch (Throwable t) { r.append("  names: check failed: ").append(t).append('\n'); }
        try { drops(mc, r); } catch (Throwable t) { r.append("  drops: check failed: ").append(t).append('\n'); }
        return r.toString();
    }

    /** Which mod a class came from: the file it was loaded from (Apron's remapped copy keeps the mod's file name). */
    static String modOf(Object o) {
        if (o == null) return "?";
        Class<?> c = o instanceof Class<?> k ? k : o.getClass();
        try {
            java.security.CodeSource cs = c.getProtectionDomain().getCodeSource();
            if (cs != null && cs.getLocation() != null) {
                String p = cs.getLocation().getPath();
                p = p.substring(p.lastIndexOf('/') + 1);
                if (p.contains("intermediary") || p.contains("minecraft")) return "Beta";
                p = p.replaceAll("(?i)\\.(zip|jar)$", "").replaceAll("[-_ ]?v?\\d.*$", "");
                return p.isEmpty() ? "?" : p;
            }
        } catch (Throwable ignored) {}
        return c.getName().startsWith("net.minecraft.class_") ? "Beta" : c.getName();
    }

    /** A block's item is Beta's own BlockItem class: the block says which mod it is. */
    static Object owner(Item it) {
        Block b = com.alexmcclellan.betapt.render.EntityCapture.heldBlock(it.id);
        return b != null ? b : it;
    }

    private static void keys(Minecraft mc, StringBuilder r) {
        Map<Integer, List<String>> byCode = new TreeMap<>();
        for (net.minecraft.client.option.KeyBinding k : mc.options.allKeys)
            if (k.code > 0) byCode.computeIfAbsent(k.code, c -> new ArrayList<>()).add(k.translationKey);
        StringBuilder b = new StringBuilder();
        for (Map.Entry<Integer, List<String>> e : byCode.entrySet()) {
            // meant to share a key: Equivalent Exchange's Liquid Jump is the jump key, used while standing on a liquid
            e.getValue().removeIf(k -> k.equals("Liquid Jump") && e.getValue().contains("key.jump"));
            // the recipe viewer's keys (R recipes, U uses, O list) only act in an inventory screen, where
            // in-game keys like Equivalent Exchange's Release Charge (also R) don't
            if (e.getValue().stream().anyMatch(k -> !k.startsWith("key.alwaysmoreitems.")))
                e.getValue().removeIf(k -> k.startsWith("key.alwaysmoreitems."));
            if (e.getValue().size() > 1) b.append("    ").append(org.lwjgl.input.Keyboard.getKeyName(e.getKey())).append(": ").append(e.getValue()).append('\n');
        }
        r.append("  keys bound twice:").append(b.length() == 0 ? " none\n" : "\n" + b);
    }

    @SuppressWarnings("unchecked")
    private static Map<Object, Object> staticMap(Class<?> c, int index) throws Exception {
        int i = 0;
        for (Field f : c.getDeclaredFields())
            if (java.lang.reflect.Modifier.isStatic(f.getModifiers()) && Map.class.isAssignableFrom(f.getType()) && i++ == index) {
                f.setAccessible(true);
                return (Map<Object, Object>) f.get(null);
            }
        return null;
    }

    /** Beta's entity list: two maps each way (string ID and number). A clash leaves one class unreachable by its ID. */
    private static void entities(StringBuilder r) throws Exception {
        Class<?> reg = net.minecraft.entity.EntityRegistry.class;
        Map<Object, Object> idToClass = staticMap(reg, 0), classToId = staticMap(reg, 1), rawToClass = staticMap(reg, 2), classToRaw = staticMap(reg, 3);
        StringBuilder b = new StringBuilder();
        Map<String, Integer> perMod = new TreeMap<>();
        for (Map.Entry<Object, Object> e : classToRaw.entrySet()) {
            Object owner = rawToClass.get(e.getValue());
            perMod.merge(modOf(e.getKey()), 1, Integer::sum);
            if (owner != e.getKey())
                b.append("    number ").append(e.getValue()).append(": ").append(((Class<?>) e.getKey()).getSimpleName()).append(" (").append(modOf(e.getKey()))
                        .append(") lost to ").append(owner == null ? "nothing" : ((Class<?>) owner).getSimpleName() + " (" + modOf(owner) + ")").append('\n');
        }
        for (Map.Entry<Object, Object> e : classToId.entrySet()) {
            Object owner = idToClass.get(e.getValue());
            if (owner != e.getKey())
                b.append("    name ").append(e.getValue()).append(": ").append(((Class<?>) e.getKey()).getSimpleName()).append(" lost to ")
                        .append(owner == null ? "nothing" : ((Class<?>) owner).getSimpleName()).append('\n');
        }
        r.append("  entities: ").append(perMod).append('\n');
        r.append("  entity IDs claimed twice:").append(b.length() == 0 ? " none\n" : "\n" + b);
    }

    private static void blockEntities(StringBuilder r) throws Exception {
        Class<?> be = net.minecraft.block.entity.BlockEntity.class;
        Map<Object, Object> idToClass = staticMap(be, 0), classToId = staticMap(be, 1);
        StringBuilder b = new StringBuilder();
        for (Map.Entry<Object, Object> e : classToId.entrySet()) {
            Object owner = idToClass.get(e.getValue());
            if (owner != e.getKey())
                b.append("    \"").append(e.getValue()).append("\": ").append(((Class<?>) e.getKey()).getName()).append(" (").append(modOf(e.getKey()))
                        .append(") lost to ").append(owner == null ? "nothing" : ((Class<?>) owner).getName() + " (" + modOf(owner) + ")").append('\n');
        }
        r.append("  block entity types: ").append(classToId.size()).append(", names claimed twice:").append(b.length() == 0 ? " none\n" : "\n" + b);
    }

    /**
     * A recipe's inputs and grid size. The game runs with obfuscation-neutral field names, so the fields are found by
     * type: a shaped recipe has an ItemStack[] and its width and height as the first two ints; a shapeless one a List.
     */
    private static Object field(Object o, String name) throws Exception {
        java.util.List<Field> ints = new java.util.ArrayList<>();
        for (Class<?> c = o.getClass(); c != null && c != Object.class; c = c.getSuperclass())
            for (Field f : c.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                f.setAccessible(true);
                if (name.equals("input") && (f.getType() == ItemStack[].class || List.class.isAssignableFrom(f.getType()))) return f.get(o);
                if (f.getType() == int.class) ints.add(f);
            }
        if (name.equals("width") && ints.size() >= 2) return ints.get(0).get(o);
        if (name.equals("height") && ints.size() >= 2) return ints.get(1).get(o);
        return null;
    }

    private static String stack(ItemStack s) {
        if (s == null) return "-";
        Item i = s.itemId >= 0 && s.itemId < Item.ITEMS.length ? Item.ITEMS[s.itemId] : null;
        String n = i == null ? "missing#" + s.itemId : name(s);
        return n + (s.getDamage() > 0 && s.getDamage() != 32767 && s.getDamage() != -1 ? ":" + s.getDamage() : "");
    }

    private static String name(ItemStack s) {
        try { String n = net.minecraft.client.resource.language.TranslationStorage.getInstance().get(s.getTranslationKey() + ".name"); if (n != null && !n.isEmpty() && !n.endsWith(".name")) return n; } catch (Throwable ignored) {}
        return s.getTranslationKey() + "#" + s.itemId;
    }

    private static String patternKey(int w, int h, ItemStack[] in, boolean mirror) {
        StringBuilder k = new StringBuilder().append(w).append('x').append(h).append(':');
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                ItemStack s = in[y * w + (mirror ? w - 1 - x : x)];
                k.append(s == null ? "_" : s.itemId + "/" + (s.getDamage() == -1 || s.getDamage() == 32767 ? "*" : String.valueOf(s.getDamage()))).append(',');
            }
        return k.toString();
    }

    private static void recipes(StringBuilder r) throws Exception {
        List<?> list = net.minecraft.recipe.CraftingRecipeManager.getInstance().getRecipes();
        Map<String, Integer> perMod = new TreeMap<>(), perPkg = new TreeMap<>();
        Map<String, Object[]> seen = new HashMap<>(); // pattern -> {output, mod}
        Map<Integer, Integer> missingIds = new TreeMap<>();
        StringBuilder conflicts = new StringBuilder(), broken = new StringBuilder();
        int nConf = 0, nBroken = 0;
        for (Object rec : list) {
            ItemStack out = null;
            try { out = ((net.minecraft.recipe.CraftingRecipe) rec).getOutput(); } catch (Throwable ignored) {}
            Item outItem = out != null && out.itemId >= 0 && out.itemId < Item.ITEMS.length ? Item.ITEMS[out.itemId] : null;
            String mod = outItem != null ? modOf(owner(outItem)) : modOf(rec);
            perMod.merge(mod, 1, Integer::sum);
            if (outItem != null) { String cn = owner(outItem).getClass().getName(); if (cn.startsWith("buildcraft.")) perPkg.merge(cn.substring(0, cn.indexOf('.', 11) < 0 ? cn.length() : cn.indexOf('.', 11)), 1, Integer::sum); }
            List<ItemStack> ins = new ArrayList<>();
            ItemStack[] grid = null; int w = 0, h = 0;
            Object in = field(rec, "input");
            if (in instanceof ItemStack[] a) { grid = a; w = (Integer) field(rec, "width"); h = (Integer) field(rec, "height"); for (ItemStack s : a) if (s != null) ins.add(s); }
            else if (in instanceof List<?> l) for (Object o : l) if (o instanceof ItemStack s) ins.add(s);
            boolean bad = outItem == null;
            for (ItemStack s : ins) if (s.itemId < 0 || s.itemId >= Item.ITEMS.length || Item.ITEMS[s.itemId] == null) bad = true;
            if (bad) {
                nBroken++;
                if (out != null && outItem == null) missingIds.merge(out.itemId, 1, Integer::sum);
                for (ItemStack s : ins) if (s.itemId < 0 || s.itemId >= Item.ITEMS.length || Item.ITEMS[s.itemId] == null) missingIds.merge(s.itemId, 1, Integer::sum);
                if (nBroken <= 15) {
                    broken.append("    ").append(mod).append(": makes ").append(stack(out)).append(" from");
                    for (ItemStack s : ins) broken.append(' ').append(stack(s));
                    broken.append('\n');
                }
                continue;
            }
            if (grid == null) continue;
            String key = patternKey(w, h, grid, false), mirrored = patternKey(w, h, grid, true);
            Object[] prev = seen.get(key);
            if (prev == null) prev = seen.get(mirrored);
            if (prev != null) {
                ItemStack po = (ItemStack) prev[0];
                if (po.itemId != out.itemId || po.getDamage() != out.getDamage()) {
                    nConf++;
                    if (nConf <= 25) conflicts.append("    ").append(stack(out)).append(" (").append(mod).append(") can't be made: same pattern already makes ")
                            .append(stack(po)).append(" (").append(prev[1]).append(")\n");
                }
            } else seen.put(key, new Object[]{out, mod});
        }
        String dump = System.getProperty("betapt.dumpRecipes");
        if (dump != null) { // -Dbetapt.dumpRecipes=<part of a mod file name>: every recipe that uses or makes that mod's items
            StringBuilder d = new StringBuilder();
            for (Object rec : list) {
                ItemStack out = ((net.minecraft.recipe.CraftingRecipe) rec).getOutput();
                Object in = field(rec, "input");
                List<ItemStack> ins = new ArrayList<>();
                if (in instanceof ItemStack[] a) { for (ItemStack s : a) ins.add(s); }
                else if (in instanceof List<?> l) for (Object o : l) if (o instanceof ItemStack s) ins.add(s);
                boolean hit = out != null && Item.ITEMS[out.itemId] != null && modOf(owner(Item.ITEMS[out.itemId])).contains(dump);
                for (ItemStack s : ins) if (s != null && Item.ITEMS[s.itemId] != null && modOf(owner(Item.ITEMS[s.itemId])).contains(dump)) hit = true;
                if (!hit) continue;
                d.append(out == null ? "-" : out.count + "x " + stack(out)).append("  <=  ");
                if (in instanceof ItemStack[]) d.append(field(rec, "width")).append('x').append(field(rec, "height")).append(' ');
                for (ItemStack s : ins) d.append(stack(s)).append(" | ");
                d.append('\n');
            }
            try { java.nio.file.Files.writeString(com.alexmcclellan.betapt.config.BetaPTConfig.gameDir().resolve("betapt").resolve("recipes-" + dump + ".txt"), d.toString()); } catch (Exception ignored) {}
        }
        r.append("  crafting recipes: ").append(list.size()).append(' ').append(perMod).append('\n');
        r.append("  BuildCraft recipes by part: ").append(perPkg).append('\n');
        r.append("  recipe clashes (same pattern, different result; only the first works): ").append(nConf).append(nConf == 0 ? "\n" : "\n" + conflicts);
        if (nConf > 25) r.append("    ... and ").append(nConf - 25).append(" more\n");
        r.append("  recipes using or making an item that doesn't exist: ").append(nBroken).append(nBroken == 0 ? "\n" : "\n" + broken);
        // what those numbers are: a block with no item (so it can't be held, and recipes naming it can't be made), or nothing at all
        for (var e : missingIds.entrySet()) {
            int id = e.getKey();
            net.minecraft.block.Block b = id >= 0 && id < net.minecraft.block.Block.BLOCKS.length ? net.minecraft.block.Block.BLOCKS[id] : null;
            r.append("    #").append(id).append(" in ").append(e.getValue()).append(" recipes: ")
                    .append(b == null ? "no block or item has this number" : "block " + b.getClass().getName() + " (" + b.getTranslationKey() + ", " + modOf(b) + ") with no item")
                    .append('\n');
        }
        if (!missingIds.isEmpty() && Boolean.getBoolean("betapt.probeItems")) { // which items place those blocks, and under what number
            for (int id = 0; id < Item.ITEMS.length; id++) {
                Item it = Item.ITEMS[id];
                if (it == null) continue;
                StringBuilder f = new StringBuilder();
                for (Class<?> c = it.getClass(); c != null && c != Object.class; c = c.getSuperclass())
                    for (java.lang.reflect.Field fl : c.getDeclaredFields())
                        if (fl.getType() == int.class && !java.lang.reflect.Modifier.isStatic(fl.getModifiers())) {
                            try { fl.setAccessible(true); int v = fl.getInt(it); if (missingIds.containsKey(v)) f.append(' ').append(fl.getName()).append('=').append(v); } catch (Throwable ignored) {}
                        }
                if (f.length() > 0) r.append("    item #").append(id).append(' ').append(it.getClass().getName()).append(' ').append(it.getTranslationKey()).append(f).append('\n');
            }
        }
    }

    /**
     * What each modded block drops when broken (meta 0), checked for items that don't exist: a block whose
     * drop has no item would leave an empty or broken item on the ground. Drops are made in the air above the
     * player and removed straight away.
     */
    private static void drops(Minecraft mc, StringBuilder r) {
        net.minecraft.world.World w = mc.world;
        int x = (int) Math.floor(mc.player.x), y = 120, z = (int) Math.floor(mc.player.z);
        Map<String, Integer> badByMod = new TreeMap<>();
        StringBuilder bad = new StringBuilder();
        int checked = 0, nBad = 0;
        for (int id = 256; id < net.minecraft.block.Block.BLOCKS.length; id++) {
            net.minecraft.block.Block b = net.minecraft.block.Block.BLOCKS[id];
            if (b == null) continue;
            checked++;
            java.util.Set<Object> before = new java.util.HashSet<>(w.entities);
            try { b.dropStacks(w, x, y, z, 0, 1f); } catch (Throwable ignored) {}
            for (Object o : new ArrayList<>(w.entities)) {
                if (before.contains(o) || !(o instanceof net.minecraft.entity.ItemEntity e)) continue;
                int got = e.stack == null ? -1 : e.stack.itemId;
                if (got < 0 || got >= Item.ITEMS.length || Item.ITEMS[got] == null) {
                    nBad++;
                    badByMod.merge(modOf(b), 1, Integer::sum);
                    if (nBad <= 15) bad.append("    ").append(modOf(b)).append(": ").append(b.getTranslationKey()).append(" #").append(id)
                            .append(" drops #").append(got).append('\n');
                }
                e.markDead();
            }
        }
        r.append("  modded blocks whose drop is an item that doesn't exist: ").append(nBad).append(" of ").append(checked)
                .append(nBad == 0 ? "" : " " + badByMod).append('\n').append(bad);
    }

    private static void smelting(StringBuilder r) {
        Map<?, ?> m = net.minecraft.recipe.SmeltingRecipeManager.getInstance().getRecipes();
        Map<String, Integer> perMod = new TreeMap<>();
        int bad = 0;
        for (Map.Entry<?, ?> e : m.entrySet()) {
            ItemStack out = (ItemStack) e.getValue();
            Item i = out != null && out.itemId >= 0 && out.itemId < Item.ITEMS.length ? Item.ITEMS[out.itemId] : null;
            int in = e.getKey() instanceof Integer k ? k : -1;
            if (i == null || in < 0 || in >= Item.ITEMS.length || Item.ITEMS[in] == null) { bad++; continue; }
            perMod.merge(modOf(owner(i)), 1, Integer::sum);
        }
        r.append("  smelting: ").append(m.size()).append(' ').append(perMod).append(", broken ").append(bad).append('\n');
    }

    /** Blocks and items that show as "null.name" or a raw key in tooltips and Block Helper. */
    private static void names(StringBuilder r) {
        Map<String, List<String>> perMod = new LinkedHashMap<>();
        for (int id = 256; id < Item.ITEMS.length; id++) {
            Item it = Item.ITEMS[id];
            if (it == null) continue;
            String n;
            try { n = name(new ItemStack(it)); } catch (Throwable t) { n = "null.name"; }
            if (n.contains("null") || n.contains("#")) perMod.computeIfAbsent(modOf(owner(it)), k -> new ArrayList<>()).add(n.replace(".name", "") + " " + owner(it).getClass().getSimpleName());
        }
        int total = 0;
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String, List<String>> e : perMod.entrySet()) {
            total += e.getValue().size();
            b.append("    ").append(e.getKey()).append(": ").append(e.getValue().size()).append(' ')
                    .append(e.getValue().subList(0, Math.min(6, e.getValue().size()))).append('\n');
        }
        r.append("  blocks/items without a display name: ").append(total).append(total == 0 ? "\n" : "\n" + b);
    }
}
