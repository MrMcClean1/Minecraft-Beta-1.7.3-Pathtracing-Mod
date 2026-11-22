package com.mrmcclean.betapt.bots;

import net.minecraft.block.Block;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.recipe.CraftingRecipe;
import net.minecraft.recipe.CraftingRecipeManager;
import net.minecraft.recipe.SmeltingRecipeManager;

import java.lang.reflect.Field;
import java.util.*;

/**
 * Every crafting and furnace recipe in the game, read from the game itself, so modded items (IndustrialCraft,
 * BuildCraft, RedPower...) count the same as vanilla ones: a bot can make anything from what it carries, parts first,
 * and knows which raw thing to go and get when something is missing.
 */
public final class Recipes {
    private Recipes() {}

    /** One recipe: what it makes, how many, and what it takes ({itemId, damage or -1, count} each). */
    static final class R { int out, outCount; final List<int[]> needs = new ArrayList<>(); }

    private static Map<Integer, List<R>> byOutput;
    private static int skipped;

    @SuppressWarnings("unchecked")
    private static Map<Integer, List<R>> all() {
        if (byOutput != null) return byOutput;
        Map<Integer, List<R>> m = new HashMap<>();
        for (Object o : CraftingRecipeManager.getInstance().getRecipes()) {
            if (!(o instanceof CraftingRecipe)) continue;
            ItemStack out = ((CraftingRecipe) o).getOutput();
            if (out == null || out.count <= 0) continue;
            R r = new R();
            r.out = out.itemId; r.outCount = out.count;
            List<ItemStack> ins = new ArrayList<>();
            // vanilla's and ModLoader's recipes keep their input as an ItemStack array (shaped) or a list (shapeless)
            for (Class<?> c = o.getClass(); c != null && c != Object.class; c = c.getSuperclass())
                for (Field f : c.getDeclaredFields()) {
                    try {
                        f.setAccessible(true);
                        Object v = f.get(o);
                        if (v instanceof ItemStack[]) for (ItemStack s : (ItemStack[]) v) { if (s != null) ins.add(s); }
                        else if (v instanceof List) for (Object s : (List<Object>) v) { if (s instanceof ItemStack) ins.add((ItemStack) s); }
                        else if (v instanceof Object[] && f.getType().getComponentType() != null && f.getType().getComponentType().getName().contains("Either"))
                            for (Object e : (Object[]) v) { ItemStack s = either(e); if (s != null) ins.add(s); } // StationAPI: a tag or an item each
                    } catch (Throwable ignored) {}
                }
            if (ins.isEmpty()) { // a recipe kind it can't read
                if (BotEntity.DEBUG && skipped++ < 40) {
                    StringBuilder fs = new StringBuilder();
                    for (Class<?> c = o.getClass(); c != null && c != Object.class; c = c.getSuperclass()) for (Field f : c.getDeclaredFields()) fs.append(' ').append(f.getType().getSimpleName()).append(' ').append(f.getName());
                    Bots.log("debug recipe not read: " + o.getClass().getName() + " makes " + out.itemId + " (" + Names.name(out.itemId) + "), fields" + fs);
                }
                continue;
            }
            for (ItemStack s : ins) {
                int dmg = s.getDamage();
                int[] same = null;
                for (int[] n : r.needs) if (n[0] == s.itemId && n[1] == dmg) same = n;
                if (same != null) same[2]++; else r.needs.add(new int[]{s.itemId, dmg, 1});
            }
            m.computeIfAbsent(r.out, k -> new ArrayList<>()).add(r);
        }
        // plain recipes first: all-vanilla parts, then the fewest kinds of part (a chest from planks, not from a modded chest)
        // and never raw ore first (a mod's recycling recipe made a wooden pickaxe from redstone ore); then the fewest parts per item (a furnace from 8 cobblestone, not from sugar)
        for (List<R> l : m.values()) l.sort(Comparator.comparingInt((R r) -> { int ore = 0; for (int[] n : r.needs) if (n[0] == 14 || n[0] == 15 || n[0] == 16 || n[0] == 21 || n[0] == 56 || n[0] == 73 || n[0] == 74) ore++; return ore; })
                .thenComparingInt((R r) -> { int mod = 0; for (int[] n : r.needs) if (!vanilla(n[0])) mod++; return mod; }).thenComparingInt(r -> r.needs.size())
                .thenComparingDouble(r -> { int n = 0; for (int[] x : r.needs) n += x[2]; return n / (double) Math.max(1, r.outCount); }));
        byOutput = m;
        return m;
    }

    private static final Map<Object, Integer> tagItem = new HashMap<>();

    /** One StationAPI ingredient (Either of a tag or an item stack) as a stack; a tag becomes the first item in it (vanilla first). */
    private static ItemStack either(Object e) {
        if (e == null) return null;
        try {
            // through the public Either type: its Left and Right classes are private, so their own methods can't be called
            Class<?> either = e.getClass();
            while (either.getSuperclass() != null && either.getSuperclass() != Object.class) either = either.getSuperclass();
            Optional<?> right = (Optional<?>) either.getMethod("right").invoke(e);
            if (right.isPresent() && right.get() instanceof ItemStack) return (ItemStack) right.get();
            Optional<?> left = (Optional<?>) either.getMethod("left").invoke(e);
            if (!left.isPresent()) return null;
            Object tag = left.get();
            Integer id = tagItem.get(tag);
            if (id == null) {
                id = 0;
                // StationAPI: ItemStack.isIn(tag, TagEvaluationContext.DEFAULT)
                java.lang.reflect.Method isIn = null;
                Object ctx = null;
                for (java.lang.reflect.Method mm : ItemStack.class.getMethods())
                    if (mm.getName().equals("isIn") && mm.getParameterCount() == 2 && mm.getParameterTypes()[0].isInstance(tag)) {
                        isIn = mm;
                        try { ctx = mm.getParameterTypes()[1].getField("DEFAULT").get(null); } catch (Throwable ignored) {}
                    }
                if (isIn != null) for (int pass = 0; pass < 2 && id == 0; pass++)
                    for (int i = 1; i < Item.ITEMS.length; i++) {
                        if (Item.ITEMS[i] == null || (pass == 0) != vanilla(i)) continue;
                        try { if ((Boolean) isIn.invoke(new ItemStack(i, 1, 0), tag, ctx)) { id = i; break; } } catch (Throwable ignored) {}
                    }
                if (id == 0) { // by the tag's own name ("minecraft:planks" -> wooden planks), vanilla first
                    String tn = String.valueOf(tag).replaceAll("^.*[:/ ]([a-z_]+)]?$", "$1").replace('_', ' ');
                    String want = norm(tn);
                    for (int pass = 0; pass < 2 && id == 0 && !want.isEmpty(); pass++)
                        for (int i = 1; i < Item.ITEMS.length; i++) {
                            if (Item.ITEMS[i] == null || (pass == 0) != vanilla(i)) continue;
                            String k = norm(Names.key(i)), n = norm(Names.name(i));
                            if (k.contains(want) || n.contains(want) || want.contains(k) && k.length() >= 4) { id = i; break; }
                        }
                }
                if (id == 0) Bots.log("Recipes: couldn't read tag " + tag);
                tagItem.put(tag, id);
            }
            return id > 0 ? new ItemStack(id, 1, -1) : null;
        } catch (Throwable t) { if (BotEntity.DEBUG && skipped++ < 45) Bots.log("debug recipe ingredient not read: " + t); return null; }
    }

    /** How many recipes it knows (vanilla and modded). */
    public static int count() { int n = 0; for (List<R> l : all().values()) n += l.size(); return n; }

    static boolean craftable(int id) { return all().containsKey(id); }

    /** The furnace input that smelts into this item, or 0. */
    @SuppressWarnings("unchecked")
    static int smeltInput(int id) {
        for (Map.Entry<Object, Object> e : ((Map<Object, Object>) SmeltingRecipeManager.getInstance().getRecipes()).entrySet())
            if (e.getValue() instanceof ItemStack && ((ItemStack) e.getValue()).itemId == id && e.getKey() instanceof Integer) return (Integer) e.getKey();
        return 0;
    }

    /** The item a player means by a word ("bucket", "copper cable", "iron door"), crafted or smelted; 0 if none. */
    static int find(String word) {
        String w = norm(word);
        if (w.isEmpty()) return 0;
        // the exact name first, among everything (a chest is a chest, not "bone chest", even if its recipe can't be read)
        for (int id = 1; id < Item.ITEMS.length; id++)
            if ((Item.ITEMS[id] != null || id < Block.BLOCKS.length && Block.BLOCKS[id] != null) && (norm(Names.name(id)).equals(w) || norm(Names.key(id)).equals(w))) return id;
        Set<Integer> ids = new LinkedHashSet<>(all().keySet());
        for (Object o : ((Map<?, ?>) SmeltingRecipeManager.getInstance().getRecipes()).values()) if (o instanceof ItemStack) ids.add(((ItemStack) o).itemId);
        int best = 0, bestScore = 0;
        for (int id : ids) {
            for (String n : new String[]{norm(Names.name(id)), norm(Names.key(id))}) {
                if (n.isEmpty()) continue;
                int score = n.equals(w) ? 3 : (n.contains(w) || w.contains(n)) && Math.min(n.length(), w.length()) >= 3 ? 1 : 0;
                if (score > bestScore || score == bestScore && score > 0 && Names.name(id).length() < Names.name(best).length()) { best = id; bestScore = score; }
            }
        }
        return best;
    }

    private static String norm(String s) {
        if (s == null) return "";
        s = s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9 ]", " ").replaceAll("\\b(a|an|the|some|me|of)\\b", " ").replaceAll("\\s+", " ").trim();
        return s.replaceAll("(?<=[a-z])s\\b", "").replace(" ", "");
    }

    private static int have(BotEntity b, int id, int dmg) {
        int n = 0;
        for (ItemStack s : b.inv) if (s != null && s.itemId == id && (dmg == -1 || s.getDamage() == dmg)) n += s.count;
        return n;
    }

    private static void take(BotEntity b, int id, int dmg, int n) {
        for (int i = 0; i < b.inv.length && n > 0; i++) {
            ItemStack s = b.inv[i];
            if (s == null || s.itemId != id || dmg != -1 && s.getDamage() != dmg) continue;
            int t = Math.min(n, s.count);
            s.count -= t; n -= t;
            if (s.count <= 0) b.inv[i] = null;
        }
    }

    /**
     * Makes count of an item from what the bot carries, making the parts first (planks, then sticks...). Stops at
     * the first part it can't make; parts already made stay in its pack. True when it has count.
     */
    static boolean make(BotEntity b, int id, int count) { return make(b, id, -1, count, 0); }

    private static boolean make(BotEntity b, int id, int dmg, int count, int depth) {
        if (have(b, id, dmg) >= count) return true;
        List<R> rs = all().get(id);
        if (rs == null || depth > 5) return false;
        for (R r : rs) {
            int times = (count - have(b, id, dmg) + r.outCount - 1) / r.outCount;
            boolean ok = true;
            for (int[] n : r.needs) {
                if (n[0] == id) { ok = false; break; } // turns into itself (dyes, storage blocks back and forth)
                if (!make(b, n[0], n[1], n[2] * times, depth + 1)) { ok = false; break; }
            }
            if (!ok) continue;
            for (int[] n : r.needs) take(b, n[0], n[1], n[2] * times);
            for (int k = 0; k < times; k++) b.add(new ItemStack(r.out, r.outCount, 0));
            if (have(b, id, dmg) >= count) return true;
        }
        return have(b, id, dmg) >= count;
    }

    /**
     * The first raw thing (not made by any recipe it can follow) that's short for count of this item:
     * {itemId, how many}; null if nothing is short or there's no way.
     */
    static int[] missing(BotEntity b, int id, int count) { return missing(b, id, -1, count, 0, new HashSet<>()); }

    private static int[] missing(BotEntity b, int id, int dmg, int count, int depth, Set<Integer> visiting) {
        int short_ = count - have(b, id, dmg);
        if (short_ <= 0) return null;
        // a part it can go and get as it is (mined, chopped, smelted) is got, not made: a mod's recipe made cobblestone from sugar
        if (depth > 0) { Want direct = Want.forItem(id); if (direct != null && direct.craft == 0) return new int[]{id, short_}; }
        List<R> rs = all().get(id);
        if (rs == null || depth > 5 || !visiting.add(id)) return Want.forItem(id) != null ? new int[]{id, short_} : null;
        try {
            for (R r : rs) {
                int times = (short_ + r.outCount - 1) / r.outCount;
                boolean dead = false;
                for (int[] n : r.needs) {
                    if (n[0] == id) { dead = true; break; }
                    int[] m = missing(b, n[0], n[1], n[2] * times, depth + 1, visiting);
                    if (m != null) return m;
                    if (have(b, n[0], n[1]) < n[2] * times && !craftable(n[0]) && Want.forItem(n[0]) == null) { dead = true; break; }
                }
                if (!dead) return null; // everything's there: make() does the rest
            }
            // no recipe it can follow: get the thing itself if it can be found
            return Want.forItem(id) != null ? new int[]{id, short_} : null;
        } finally {
            visiting.remove(id);
        }
    }

    /** Blocks that drop this item when broken (ores, logs, modded ores too). */
    static Set<Integer> droppedBy(int item) {
        Set<Integer> out = new HashSet<>();
        Random r = new Random(1);
        for (int id = 1; id < Block.BLOCKS.length; id++) {
            Block blk = Bots.block(id);
            if (blk == null) continue;
            int d;
            try { d = blk.getDroppedItemId(0, r); } catch (Throwable t) { continue; }
            if (d == item) out.add(id);
        }
        return out;
    }

    /** Beta's own ids: blocks up to 96 (the trapdoor), items 256 to 359, the two records. Anything else came from a mod. */
    static boolean vanilla(int id) { return id >= 0 && id < 97 || id >= 256 && id < 360 || id == 2256 || id == 2257; }

    static List<Integer> moddedOutputs() { List<Integer> l = new ArrayList<>(); for (int id : all().keySet()) if (!vanilla(id)) l.add(id); Collections.sort(l); return l; }

    static int moddedCount() { int n = 0; for (Map.Entry<Integer, List<R>> e : all().entrySet()) if (!vanilla(e.getKey())) n += e.getValue().size(); return n; }

    /** The parts of a recipe for this item if they're all vanilla things ({id, damage, count}), else null. */
    static int[][] vanillaParts(int id) {
        List<R> rs = all().get(id);
        if (rs == null) return null;
        for (R r : rs) {
            boolean ok = true;
            for (int[] n : r.needs) if (!vanilla(n[0])) ok = false;
            if (ok) return r.needs.toArray(new int[0][]);
        }
        return null;
    }

    static boolean isItem(int id) { return id >= 256 && id < Item.ITEMS.length && Item.ITEMS[id] != null; }
}
