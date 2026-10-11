package com.alexmcclellan.betapt.test;

import net.fabricmc.loader.api.FabricLoader;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/**
 * The modpack's recipe viewer (Always More Items), read by reflection so the mod builds without it: its mode,
 * every recipe page with how many recipes it holds, and recipe types no page can show (a mod's recipes the
 * viewer would silently leave out).
 */
final class RecipeViewerCheck {
    private RecipeViewerCheck() {}

    static final String AMI = "net.glasslauncher.mods.alwaysmoreitems.";

    static boolean present() { return FabricLoader.getInstance().isModLoaded("alwaysmoreitems"); }

    /** Page ids and titles, in the viewer's order. */
    static List<String[]> pages = new ArrayList<>();

    static String report() {
        StringBuilder r = new StringBuilder();
        String version = FabricLoader.getInstance().getModContainer("alwaysmoreitems").map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("?");
        r.append("\nRecipe viewer (Always More Items ").append(version).append(")\n");
        pages.clear();
        try {
            Object mode = Class.forName(AMI + "config.AMIConfig").getMethod("getOverlayMode").invoke(null);
            r.append("  mode: ").append(String.valueOf(mode).replaceFirst(".*\\.", "")).append(String.valueOf(mode).endsWith("recipe") ? "" : " (PROBLEM: the pack starts in recipe mode)").append('\n');
            Object reg = Class.forName(AMI + "util.AlwaysMoreItems").getMethod("getRecipeRegistry").invoke(null);
            Class<?> regApi = Class.forName(AMI + "api.RecipeRegistry"), catApi = Class.forName(AMI + "api.recipe.RecipeCategory");
            Method categories = regApi.getMethod("getRecipeCategories"), recipes = regApi.getMethod("getRecipes", catApi);
            Method uid = catApi.getMethod("getUid"), title = catApi.getMethod("getTitle");
            int total = 0;
            for (Object c : (List<?>) categories.invoke(reg)) {
                int n = ((List<?>) recipes.invoke(reg, c)).size();
                String id = (String) uid.invoke(c);
                pages.add(new String[]{id, (String) title.invoke(c)});
                r.append(String.format(Locale.ROOT, "  %-32s %-30s %5d recipes%s%n", title.invoke(c), id, n, n == 0 ? " (PROBLEM: empty page)" : ""));
                total += n;
            }
            r.append("  ").append(pages.size()).append(" pages, ").append(total).append(" recipes\n");
            for (String[] want : new String[][]{{"ic2", "eebalance.ic2.macerator"}, {"ic2", "eebalance.ic2.extractor"}, {"ic2", "eebalance.ic2.compressor"},
                    {"aether", "eebalance.aether.enchanter"}, {"aether", "eebalance.aether.freezer"}})
                if (pages.stream().noneMatch(p -> p[0].equals(want[1])) && modHere(want[0]))
                    r.append("  PROBLEM: no ").append(want[1]).append(" page\n");
            Field f = reg.getClass().getDeclaredField("unhandledRecipeClasses");
            f.setAccessible(true);
            Set<String> names = new TreeSet<>();
            for (Object c : (Set<?>) f.get(reg)) names.add(((Class<?>) c).getName() + " (" + ModInterop.modOf(c) + ")");
            r.append("  recipe types no page shows: ").append(names.isEmpty() ? "none" : names + " PROBLEM").append('\n');
        } catch (Throwable t) {
            r.append("  check failed: ").append(t).append('\n');
        }
        return r.toString();
    }

    private static boolean modHere(String which) {
        try {
            Class.forName(which.equals("ic2") ? "ic2.TileEntityMacerator" : "com.matthewperiut.aether.blockentity.block.BlockEntityEnchanter");
            return true;
        } catch (Throwable t) { return false; }
    }

    /**
     * The "+" button on the recipe for this item, as a player would press it over the screen that's open (Ctrl too,
     * when craft: the pack's auto-craft). Returns null when it moved the items, else why not.
     */
    static String plus(net.minecraft.client.Minecraft mc, int itemId, boolean craft) { return plus(mc, itemId, -1, craft, "minecraft.crafting"); }

    /** meta: the output's damage value to match too (IndustrialCraft's dusts are one item), or -1. */
    static String plus(net.minecraft.client.Minecraft mc, int itemId, int meta, boolean craft, String page) {
        if (!(mc.currentScreen instanceof net.minecraft.client.gui.screen.ingame.HandledScreen)) return "no inventory screen open";
        try {
            Object overlay = Class.forName(AMI + "gui.screen.OverlayScreen").getField("INSTANCE").get(null);
            Object gui = overlay.getClass().getField("recipesGui").get(overlay);
            Object focus = Class.forName(AMI + "recipe.Focus").getConstructor(net.minecraft.item.ItemStack.class).newInstance(new net.minecraft.item.ItemStack(itemId, 1, Math.max(meta, 0)));
            gui.getClass().getMethod("showRecipes", focus.getClass()).invoke(gui, focus);
            Object layout = null;
            for (Object l : (List<?>) gui.getClass().getMethod("getRecipeLayouts").invoke(gui)) {
                // through the public interfaces: a category or recipe class may be package-private (the pack's own)
                Object cat = l.getClass().getMethod("getRecipeCategory").invoke(l);
                if (!page.equals(Class.forName(AMI + "api.recipe.RecipeCategory").getMethod("getUid").invoke(cat))) continue;
                Object w = l.getClass().getMethod("getRecipeWrapper").invoke(l);
                for (Object o : (List<?>) Class.forName(AMI + "api.recipe.RecipeWrapper").getMethod("getOutputs").invoke(w))
                    if (o instanceof net.minecraft.item.ItemStack s && s.itemId == itemId && (meta < 0 || s.getDamage() == meta)) layout = l;
                if (layout != null) break;
            }
            if (layout == null) { gui.getClass().getMethod("close").invoke(gui); return "no " + page + " recipe for it on the first page"; }
            Class<?> util = Class.forName(AMI + "transfer.RecipeTransferUtil");
            boolean moved = (Boolean) util.getMethod("transferRecipe", Class.forName(AMI + "gui.RecipeLayout"), net.minecraft.entity.player.PlayerEntity.class, boolean.class)
                    .invoke(null, layout, mc.player, false);
            String err = "";
            if (!moved) {
                Object e = util.getMethod("getTransferRecipeError", Class.forName(AMI + "gui.RecipeLayout"), net.minecraft.entity.player.PlayerEntity.class).invoke(null, layout, mc.player);
                Object container = ((net.minecraft.client.gui.screen.ingame.HandledScreen) mc.currentScreen).handler;
                Object reg = Class.forName(AMI + "util.AlwaysMoreItems").getMethod("getRecipeRegistry").invoke(null);
                StringBuilder ins = new StringBuilder();
                Object group = l0(layout).getClass().getMethod("getItemStacks").invoke(layout);
                java.util.Map<?, ?> ings = (java.util.Map<?, ?>) Class.forName(AMI + "api.gui.GuiIngredientGroup").getMethod("getGuiIngredients").invoke(group);
                for (Object g : ings.values()) {
                    Class<?> gi = Class.forName(AMI + "gui.widget.ingredients.IGuiIngredient");
                    if (!(Boolean) gi.getMethod("isInput").invoke(g)) continue;
                    for (Object st : (List<?>) gi.getMethod("getAll").invoke(g)) if (st instanceof net.minecraft.item.ItemStack x) ins.append(x.itemId).append(':').append(x.getDamage()).append('x').append(x.count).append(' ');
                }
                err = " (" + (e == null ? "no error" : e.getClass().getSimpleName()) + "; screen " + container.getClass().getName() + "; needs " + ins + "; have iron ore " + count(mc, 15) + ")";
            }
            gui.getClass().getMethod("close").invoke(gui);
            if (!moved) return "the + button refused (not there for this screen, or items missing)" + err;
            if (craft) Class.forName("com.alexmcclellan.eebalance.ami.AutoCraft").getMethod("schedule", net.minecraft.client.Minecraft.class).invoke(null, mc);
            return null;
        } catch (Throwable t) {
            return "failed: " + (t.getCause() != null ? t.getCause() : t);
        }
    }

    private static Object l0(Object o) { return o; }

    /** The first crafting recipe that makes this item, as the recipe viewer holds it (its wrapper), or null. */
    static Object craftingRecipeFor(int itemId) {
        try {
            Object reg = Class.forName(AMI + "util.AlwaysMoreItems").getMethod("getRecipeRegistry").invoke(null);
            Class<?> regApi = Class.forName(AMI + "api.RecipeRegistry"), catApi = Class.forName(AMI + "api.recipe.RecipeCategory");
            List<?> cats = (List<?>) regApi.getMethod("getRecipeCategories", List.class).invoke(reg, List.of("minecraft.crafting"));
            List<?> rs = (List<?>) regApi.getMethod("getRecipesWithOutput", catApi, net.minecraft.item.ItemStack.class).invoke(reg, cats.get(0), new net.minecraft.item.ItemStack(itemId, 1, 0));
            for (Object r : rs) {
                if (Class.forName(AMI + "api.recipe.wrapper.CraftingRecipeWrapper").isInstance(r)) return r;
                Object h = regApi.getMethod("getRecipeHandler", Class.class).invoke(reg, r.getClass());
                if (h != null) return Class.forName(AMI + "api.recipe.RecipeHandler").getMethod("getRecipeWrapper", Object.class).invoke(h, r);
            }
        } catch (Throwable ignored) {}
        return null;
    }

    /** The pack's Ctrl-click with missing parts: how many crafts it plans, then starts them. -1: no pack mod. */
    static int craftWithParts(net.minecraft.client.Minecraft mc, Object wrapper, boolean start) {
        try {
            Class<?> ac = Class.forName("com.alexmcclellan.eebalance.ami.AutoCraft");
            int n = (Integer) ac.getMethod("craftsNeeded", net.minecraft.client.Minecraft.class, Object.class).invoke(null, mc, wrapper);
            if (start && n > 0) ac.getMethod("craftWithParts", net.minecraft.client.Minecraft.class, Object.class).invoke(null, mc, wrapper);
            return n;
        } catch (Throwable t) {
            return -1;
        }
    }

    static int count(net.minecraft.client.Minecraft mc, int itemId) {
        int n = 0;
        for (net.minecraft.item.ItemStack s : mc.player.inventory.main) if (s != null && s.itemId == itemId) n += s.count;
        return n;
    }

    /** Which screens have a "+" button for which recipe pages. */
    static String transferTable() {
        try {
            Object reg = Class.forName(AMI + "util.AlwaysMoreItems").getMethod("getRecipeRegistry").invoke(null);
            java.lang.reflect.Field f = reg.getClass().getDeclaredField("recipeTransferHandlers");
            f.setAccessible(true);
            Object table = f.get(reg);
            // Guava's Table, through its public interface (the cell classes are private)
            Class<?> tableApi = Class.forName("com.google.common.collect.Table"), cellApi = Class.forName("com.google.common.collect.Table$Cell");
            java.util.Set<?> cells = (java.util.Set<?>) tableApi.getMethod("cellSet").invoke(table);
            java.util.Map<String, java.util.List<String>> by = new java.util.TreeMap<>();
            for (Object c : cells) {
                Class<?> row = (Class<?>) cellApi.getMethod("getRowKey").invoke(c);
                by.computeIfAbsent(row.getSimpleName(), k -> new ArrayList<>()).add((String) cellApi.getMethod("getColumnKey").invoke(c));
            }
            return by.toString();
        } catch (Throwable t) {
            return "couldn't read: " + t;
        }
    }

    /** Opens the viewer on one page over the current screen (the inventory). */
    static void show(String uid) throws Exception {
        Object overlay = Class.forName(AMI + "gui.screen.OverlayScreen").getField("INSTANCE").get(null);
        Object gui = overlay.getClass().getField("recipesGui").get(overlay);
        gui.getClass().getMethod("showCategories", List.class).invoke(gui, List.of(uid));
    }

    static void close() {
        try {
            Object overlay = Class.forName(AMI + "gui.screen.OverlayScreen").getField("INSTANCE").get(null);
            Object gui = overlay.getClass().getField("recipesGui").get(overlay);
            gui.getClass().getMethod("close").invoke(gui);
        } catch (Throwable ignored) {}
    }
}
