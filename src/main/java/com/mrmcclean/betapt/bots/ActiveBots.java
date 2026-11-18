package com.mrmcclean.betapt.bots;

import net.minecraft.entity.Entity;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.List;

/**
 * The bots that are running: this mod's own, or in the modpack the copy its pack mod (EE Balance) carries, which
 * then takes over (BotsMixinPlugin). The Tab list and the Bots page go through here so they work with either.
 */
public final class ActiveBots {
    private ActiveBots() {}

    private static final String PKG = net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("eebalance")
            ? "com.mrmcclean.eebalance.bots." : "com.mrmcclean.betapt.bots.";

    private static Class<?> cls(String n) throws ClassNotFoundException { return Class.forName(PKG + n); }

    /** One bot for the list. */
    public static final class Line { public String name, status; public int health; public Entity entity; }

    public static List<Line> list(World w) {
        List<Line> out = new ArrayList<>();
        try {
            for (Object o : (List<?>) cls("Bots").getMethod("bots", World.class).invoke(null, w)) {
                Line l = new Line();
                l.entity = (Entity) o;
                l.name = (String) o.getClass().getMethod("botName").invoke(o);
                l.health = o.getClass().getField("health").getInt(o);
                Object brain = o.getClass().getField("brain").get(o);
                l.status = (String) brain.getClass().getMethod("statusLine").invoke(brain);
                out.add(l);
            }
        } catch (Throwable ignored) {}
        return out;
    }

    public static boolean flag(String field) {
        try { return cls("BotConfig").getField(field).getBoolean(null); } catch (Throwable t) { return true; }
    }

    public static void toggle(String field) {
        try {
            Class<?> c = cls("BotConfig");
            c.getField(field).setBoolean(null, !c.getField(field).getBoolean(null));
            c.getMethod("save").invoke(null);
        } catch (Throwable ignored) {}
    }
}
