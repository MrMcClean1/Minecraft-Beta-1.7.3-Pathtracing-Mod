package com.mrmcclean.betapt.bots;

import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.World;

import java.util.*;

/**
 * Bots go on like players wherever they are: the 5 x 5 chunks around every bot stay loaded (a bot only moves when
 * the 32 blocks around it are), bots saved but not yet back after opening the world are loaded too, and their farms
 * get random ticks. On a server the chunks aren't unloaded either. keepLoaded=false in classicbots.properties turns
 * it off.
 */
public final class BotKeep {
    private BotKeep() {}

    public static final int RADIUS = 2;

    // by dimension, not by World: a server's dimensions came out as one key, and the bot-less ones then cleared the
    // Overworld's chunks (its bots froze when the last player left)
    private static final Map<Integer, Set<Long>> keep = new HashMap<>();
    private static final Map<Integer, List<long[]>> saved = new HashMap<>();
    private static final Map<Integer, long[]> ticks = new HashMap<>(); // first tick seen, last tick run
    private static World current;

    private static int dim(World w) { try { return w.dimension.id; } catch (Throwable t) { return 0; } }

    private static long key(int cx, int cz) { return (long) cx << 32 | cz & 0xFFFFFFFFL; }

    private static boolean on(World w) { return w != null && !w.isRemote && BotConfig.enabled && BotConfig.keepLoaded && BotState.active(); }

    public static synchronized void tick(World w) {
        if (!on(w)) { if (w != null) keep.remove(dim(w)); return; }
        if (w != current && dim(w) == 0 && current != null && dim(current) == 0) { keep.clear(); saved.clear(); ticks.clear(); } // another world opened
        current = w;
        int d = dim(w);
        long now = w.getTime();
        long[] t = ticks.computeIfAbsent(d, k -> new long[]{now, Long.MIN_VALUE});
        if (now == t[1]) return; // once a tick
        t[1] = now;
        long age = now - t[0];
        // after opening the world no bot is ticking yet, so nothing restores the saved ones: do it here for the first
        // minute (BotState brings a bot back once its chunk has stayed loaded, unless the chunk already did)
        if (age < 20 * 60) {
            List<long[]> s = saved.computeIfAbsent(d, k -> savedBots(w));
            if (!s.isEmpty() && Bots.bots(w).size() < s.size()) BotState.tick(w);
        }
        if (age % 20 != 0) return;
        Set<Long> want = new HashSet<>();
        for (BotEntity b : Bots.bots(w)) around(want, (int) Math.floor(b.x) >> 4, (int) Math.floor(b.z) >> 4);
        // the first minute: also where the save says bots were, so they come back without anyone going there
        if (age <= 20 * 60) {
            List<long[]> s = saved.computeIfAbsent(d, k -> savedBots(w));
            for (long[] c : s) around(want, (int) c[0], (int) c[1]);
        }
        keep.put(d, want);
        for (long k : want) {
            int cx = (int) (k >> 32), cz = (int) k;
            try { if (!w.isPosLoaded(cx << 4, 64, cz << 4)) w.getChunk(cx, cz); } catch (Throwable ignored) {}
        }
    }

    private static List<long[]> savedBots(World w) {
        List<long[]> out = new ArrayList<>();
        try {
            java.io.File f = BotState.stateFile(w);
            if (f != null && f.isFile()) for (BotState.Snapshot s : BotState.readFile(f)) out.add(new long[]{(long) Math.floor(s.x) >> 4, (long) Math.floor(s.z) >> 4});
        } catch (Throwable ignored) {}
        return out;
    }

    private static void around(Set<Long> set, int cx, int cz) {
        for (int dx = -RADIUS; dx <= RADIUS; dx++) for (int dz = -RADIUS; dz <= RADIUS; dz++) set.add(key(cx + dx, cz + dz));
    }

    /** Is chunk (cx, cz) held by a bot? (A server doesn't drop it.) */
    public static synchronized boolean held(World w, int cx, int cz) {
        Set<Long> s = w == null ? null : keep.get(dim(w));
        return s != null && s.contains(key(cx, cz));
    }

    /** The bots' chunks join the chunks that get random ticks. */
    @SuppressWarnings("unchecked")
    public static synchronized void addActive(World w, Set<?> active) {
        Set<Long> s = w == null ? null : keep.get(dim(w));
        if (s != null && active != null) for (long k : s) ((Set<Object>) active).add(new ChunkPos((int) (k >> 32), (int) k));
    }
}
