package com.mrmcclean.betapt.render;

import net.minecraft.block.entity.BlockEntity;
import net.minecraft.client.Minecraft;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Light from mod machines (Effects > Machine light, off by default), as in the Tekkit tracer: their light depends on
 * what the machine is doing, which Beta's block light doesn't know, so they are found among the block entities near
 * the camera and added to the tracer's light list like a carried torch (ids from KIND_BASE, coloured in pt_base.glsl
 * emission(), picked by blockLights' RIS sampling; a working machine's faces glow, pt_light.glsl). For the Beta
 * modpack's mods; plain Beta has none of them, so nothing is found there.
 *   IndustrialCraft 2 (ic2.TileEntityBlock and its machines, Advanced Machines too): its public field active
 *   BuildCraft (the StationAPI port): engines while pumping or powered, coloured by their energy stage (blue, green,
 *   yellow, red, overheat); lava in tanks (field fluid) and in fluid pipes (the pipe's transporter's fluidType)
 */
public final class ModLights {
    private ModLights() {}

    /** Effects > Machine light. */
    public static boolean enabled = false;
    public static final int KIND_BASE = 4096;
    public static final int MACHINE = 0, ENGINE_BLUE = 1, ENGINE_GREEN = 2, ENGINE_YELLOW = 3, ENGINE_RED = 4, ENGINE_OVERHEAT = 5, LAVA = 6;
    static final int RANGE = 48, MAX = 64, EVERY = 10;

    private static final Map<Class<?>, Integer> TYPE = new HashMap<>(); // 0 nothing, 1 IC2 machine, 2 engine, 3 tank, 4 fluid pipe
    private static final Map<Class<?>, java.lang.reflect.Member> ACCESS = new HashMap<>();
    private static final List<int[]> found = new ArrayList<>();
    private static int frame;
    /** How many machine lights the last scan found, by kind (for the tests). */
    public static final int[] counts = new int[7];
    public static int lastCount, lastSeen;

    /** This frame's machine lights for the light list: 4 floats each (spot relative to the camera block, id). */
    public static float[] lights(Minecraft mc, Camera cam) {
        if (!enabled || mc.world == null) { lastCount = 0; return new float[0]; }
        if (frame++ % EVERY == 0) scan(mc, cam);
        int bx = (int) Math.floor(cam.x), by = (int) Math.floor(cam.y), bz = (int) Math.floor(cam.z);
        float[] out = new float[found.size() * 4];
        int i = 0;
        for (int[] f : found) {
            // gatherLights takes exact points and moves them half a block back: a block's own cell
            out[i++] = f[0] - bx + 0.5f; out[i++] = f[1] - by + 0.45f; out[i++] = f[2] - bz + 0.5f; out[i++] = KIND_BASE + f[3];
        }
        return out;
    }

    public static void reset() { found.clear(); lastCount = 0; java.util.Arrays.fill(counts, 0); }

    static void scan(Minecraft mc, Camera cam) {
        found.clear();
        java.util.Arrays.fill(counts, 0);
        List<?> bes = mc.world.blockEntities;
        double r2 = RANGE * RANGE;
        List<int[]> all = new ArrayList<>();
        int seen = 0;
        for (int k = 0; k < bes.size(); k++) {
            Object o;
            try { o = bes.get(k); } catch (Exception e) { break; } // the list changed under us: next scan
            if (!(o instanceof BlockEntity)) continue;
            BlockEntity be = (BlockEntity) o;
            double dx = be.x + 0.5 - cam.x, dy = be.y + 0.5 - cam.y, dz = be.z + 0.5 - cam.z;
            double d2 = dx * dx + dy * dy + dz * dz;
            if (d2 > r2) continue;
            seen++;
            int kind = kindOf(mc, be);
            if (kind >= 0) all.add(new int[]{be.x, be.y, be.z, kind, (int) d2});
        }
        all.sort((a, b) -> Integer.compare(a[4], b[4]));
        for (int[] a : all) {
            if (found.size() >= MAX) break;
            found.add(a);
            counts[a[3]]++;
        }
        lastCount = found.size();
        lastSeen = seen;
    }

    static int kindOf(Minecraft mc, BlockEntity be) {
        Class<?> c = be.getClass();
        Integer t = TYPE.get(c);
        if (t == null) { t = classify(c); TYPE.put(c, t); }
        try {
            switch (t) {
                case 1: return ((java.lang.reflect.Field) ACCESS.get(c)).getBoolean(be) ? MACHINE : -1;
                case 2: {
                    // public fields, not methods: looking the engine's methods up by reflection fails in the modpack
                    boolean on = c.getField("isRedstonePowered").getBoolean(be) || mc.world.isPowered(be.x, be.y, be.z);
                    if (!on) return -1;
                    Object stage = c.getField("energyStage").get(be);
                    String s = stage == null ? "" : stage.toString().toUpperCase(java.util.Locale.ROOT);
                    return s.contains("GREEN") ? ENGINE_GREEN : s.contains("YELLOW") ? ENGINE_YELLOW : s.contains("OVERHEAT") ? ENGINE_OVERHEAT
                            : s.contains("RED") ? ENGINE_RED : ENGINE_BLUE;
                }
                case 3: return lava(((java.lang.reflect.Field) ACCESS.get(c)).get(be)) ? LAVA : -1;
                case 4: {
                    Object tr = ((java.lang.reflect.Field) ACCESS.get(c)).get(be);
                    if (tr == null) return -1;
                    java.lang.reflect.Field ft;
                    try { ft = tr.getClass().getField("fluidType"); } catch (NoSuchFieldException e) { return -1; } // an item or power pipe
                    return lava(ft.get(tr)) ? LAVA : -1;
                }
                default: return -1;
            }
        } catch (Throwable e) {
            TYPE.put(c, 0); // this class doesn't work as expected: left out from now on
            com.mrmcclean.betapt.BetaPT.LOGGER.info("Machine light: {} left out ({})", c.getName(), e.toString());
            return -1;
        }
    }

    /** A fluid or fluid stack that is lava (and, for a stack, not empty). */
    private static boolean lava(Object o) {
        if (o == null) return false;
        try { java.lang.reflect.Field a = o.getClass().getField("amount"); if (a.getInt(o) <= 0) return false; } catch (Throwable ignored) {}
        StringBuilder s = new StringBuilder(String.valueOf(o)); // a stack names its fluid ("FluidStack { Fluid = Lava | ... }")
        try { Object f = o.getClass().getField("fluid").get(o); if (f != null) { o = f; s.append(' ').append(f); } } catch (Throwable ignored) {}
        for (String m : new String[]{"getIdentifier", "getTranslationKey", "getName"}) try { s.append(' ').append(o.getClass().getMethod(m).invoke(o)); } catch (Throwable ignored) {}
        return s.toString().toLowerCase(java.util.Locale.ROOT).contains("lava");
    }

    private static int classify(Class<?> c) {
        String n = c.getName();
        try {
            if (n.startsWith("ic2.")) { ACCESS.put(c, c.getField("active")); return 1; }
            if (n.contains("buildcraft")) {
                try { c.getField("isRedstonePowered"); c.getField("energyStage"); return 2; } catch (NoSuchFieldException ignored) {}
                try { ACCESS.put(c, c.getField("fluid")); return 3; } catch (NoSuchFieldException ignored) {}
                try { ACCESS.put(c, c.getField("transporter")); return 4; } catch (NoSuchFieldException ignored) {}
            }
        } catch (Throwable ignored) {}
        return 0;
    }
}
