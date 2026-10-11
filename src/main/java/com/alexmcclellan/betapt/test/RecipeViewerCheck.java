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
