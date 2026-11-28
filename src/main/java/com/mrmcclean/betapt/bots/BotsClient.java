package com.mrmcclean.betapt.bots;

import net.minecraft.client.Minecraft;
import net.minecraft.client.resource.language.TranslationStorage;
import net.minecraft.world.World;

import java.lang.reflect.Method;
import java.util.Iterator;
import java.util.List;

/** Client-only bits: chat lines on screen, the game's item names, and bot markers on Rei's Minimap. */
final class BotsClient {
    private BotsClient() {}

    static Minecraft mc() { return (Minecraft) net.fabricmc.loader.api.FabricLoader.getInstance().getGameInstance(); }

    static void show(String msg) {
        VoiceChat.shown(msg);
        Minecraft mc = mc();
        if (mc != null && mc.inGameHud != null) mc.inGameHud.addChatMessage(msg);
    }

    static String name(int id) {
        String k = id < 256 ? net.minecraft.block.Block.BLOCKS[id].getTranslationKey() : net.minecraft.item.Item.ITEMS[id].getTranslationKey();
        String n = TranslationStorage.getInstance().get(k + ".name");
        return n == null || n.endsWith(".name") ? null : n;
    }

    private static Object rei;
    private static Method getWaypoints;
    private static java.lang.reflect.Constructor<?> waypoint;
    private static java.lang.reflect.Field fName, fX, fY, fZ;
    private static boolean noRei;
    private static World lastWorld;
    private static boolean wasShown = true;
    private static final java.util.Set<String> seen = new java.util.HashSet<>();
    private static final java.util.Set<String> dismissed = new java.util.HashSet<>();

    /** "[Bot] Name" waypoints on Rei's Minimap, updated in place so Disable/Remove/color edits in Rei's menu stick. */
    static void markers(World w) {
        if (noRei) return;
        try {
            if (rei == null) {
                Class<?> c = Class.forName("reifnsk.minimap.main.ReiMinimap");
                rei = c.getField("instance").get(null);
                getWaypoints = c.getMethod("getWaypoints");
                Class<?> wp = Class.forName("reifnsk.minimap.main.waypoint.Waypoint");
                waypoint = wp.getConstructor(String.class, int.class, int.class, int.class, boolean.class, float.class, float.class, float.class);
                fName = wp.getField("name"); fX = wp.getField("x"); fY = wp.getField("y"); fZ = wp.getField("z");
            }
            @SuppressWarnings("unchecked") List<Object> l = (List<Object>) getWaypoints.invoke(rei);
            if (l == null) return;
            if (w != lastWorld) { lastWorld = w; seen.clear(); dismissed.clear(); }
            if (!BotConfig.showOnMap) {
                wasShown = false; seen.clear(); dismissed.clear();
                for (Iterator<Object> it = l.iterator(); it.hasNext(); ) {
                    if (String.valueOf(fName.get(it.next())).startsWith("[Bot] ")) it.remove();
                }
                return;
            }
            if (!wasShown) { wasShown = true; seen.clear(); dismissed.clear(); }

            java.util.Map<String, Object> existing = new java.util.HashMap<>();
            for (Iterator<Object> it = l.iterator(); it.hasNext(); ) {
                Object o = it.next();
                String n = String.valueOf(fName.get(o));
                if (!n.startsWith("[Bot] ")) continue;
                if (existing.containsKey(n)) it.remove(); // drop any duplicate
                else existing.put(n, o);
            }
            // Any marker we added before that is no longer in Rei's list was removed by the player: keep it gone.
            for (String s : seen) if (!existing.containsKey(s)) dismissed.add(s);

            for (BotEntity b : Bots.bots(w)) {
                String label = "[Bot] " + b.botName();
                int bx = (int) Math.floor(b.x), by = (int) Math.floor(b.y), bz = (int) Math.floor(b.z);
                Object cur = existing.get(label);
                if (cur != null) {
                    // Update position in place, preserving the player's enable/disable toggle and color.
                    fX.setInt(cur, bx); fY.setInt(cur, by); fZ.setInt(cur, bz);
                    seen.add(label);
                } else if (!dismissed.contains(label)) {
                    l.add(waypoint.newInstance(label, bx, by, bz, true, 0.3F, 0.9F, 1.0F));
                    seen.add(label);
                }
            }
        } catch (ClassNotFoundException e) { noRei = true; }
        catch (Throwable ignored) {}
    }
}
