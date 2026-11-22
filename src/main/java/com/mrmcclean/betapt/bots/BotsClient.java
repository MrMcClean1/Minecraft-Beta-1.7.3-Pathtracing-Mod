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
    private static boolean noRei;

    /** "[Bot] Name" waypoints on Rei's Minimap, refreshed every two seconds (only while showOnMap is on). */
    static void markers(World w) {
        if (noRei) return;
        try {
            if (rei == null) {
                Class<?> c = Class.forName("reifnsk.minimap.main.ReiMinimap");
                rei = c.getField("instance").get(null);
                getWaypoints = c.getMethod("getWaypoints");
                Class<?> wp = Class.forName("reifnsk.minimap.main.waypoint.Waypoint");
                waypoint = wp.getConstructor(String.class, int.class, int.class, int.class, boolean.class, float.class, float.class, float.class);
            }
            @SuppressWarnings("unchecked") List<Object> l = (List<Object>) getWaypoints.invoke(rei);
            if (l == null) return;
            for (Iterator<Object> it = l.iterator(); it.hasNext(); ) {
                Object o = it.next();
                if (String.valueOf(o.getClass().getField("name").get(o)).startsWith("[Bot] ")) it.remove();
            }
            if (!BotConfig.showOnMap) return;
            for (BotEntity b : Bots.bots(w))
                l.add(waypoint.newInstance("[Bot] " + b.botName(), (int) Math.floor(b.x), (int) Math.floor(b.y), (int) Math.floor(b.z), true, 0.3F, 0.9F, 1.0F));
        } catch (ClassNotFoundException e) { noRei = true; }
        catch (Throwable ignored) {}
    }
}
