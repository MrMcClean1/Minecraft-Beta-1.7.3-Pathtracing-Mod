package com.mrmcclean.betapt.render;

import net.minecraft.world.World;
import net.minecraft.world.biome.Biome;
import net.minecraft.world.biome.source.BiomeSource;
import net.minecraft.world.gen.chunk.OverworldChunkGenerator;

/**
 * Beta's part of FarTerrain: a world's name and seed, and a private copy of the overworld generator for land not made
 * yet. Only its terrain and surface steps run, into a block array of our own: making a Chunk would light it, and
 * lighting queues updates on the world the game is using (a second thread there broke its queue). The generator
 * normally reads the world's own biome source too, so on the far terrain thread it gets its own (FarGenMixin) with
 * its own seed (FarSeedMixin: a server's, which the client world doesn't know).
 */
public final class FarGen {
    private FarGen() {}

    public static final ThreadLocal<BiomeSource> BIOMES = new ThreadLocal<>();
    public static final ThreadLocal<Long> SEED = new ThreadLocal<>();

    /** A server's world in the cache: named by its spawn point (what a client knows that stays the same). */
    public static String key(World w) { return "server-" + w.getProperties().getSpawnX() + "_" + w.getProperties().getSpawnZ(); }

    public static long seed(World w) { return w.getSeed(); }

    /** Called on the far terrain thread. */
    public static FarTerrain.Gen create(World world, long seed) throws Exception {
        // StationAPI's world generation reads the world's biome data on its own path, which the game is using at the
        // same time: a second generator on another thread isn't safe there (a pack fills in from saves and visits)
        if (StationCompat.PRESENT) throw new IllegalStateException("not with StationAPI");
        // another world type makes other land: only Beta's own is copied
        Object src = world.getChunkSource();
        for (Class<?> k = src.getClass(); k != null && k != Object.class; k = k.getSuperclass())
            for (java.lang.reflect.Field f : k.getDeclaredFields()) {
                if (!net.minecraft.world.chunk.ChunkSource.class.isAssignableFrom(f.getType()) || java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                f.setAccessible(true);
                Object g = f.get(src);
                if (g != null && g != src && g.getClass() != OverworldChunkGenerator.class)
                    throw new IllegalStateException("this world type's generator (" + g.getClass().getName() + ") isn't Beta's own");
            }
        SEED.set(seed);
        BiomeSource biomes;
        try { biomes = new BiomeSource(world); } finally { SEED.remove(); }
        OverworldChunkGenerator g = new OverworldChunkGenerator(world, seed);
        java.util.Random random = null;
        for (java.lang.reflect.Field f : OverworldChunkGenerator.class.getDeclaredFields())
            if (f.getType() == java.util.Random.class && !java.lang.reflect.Modifier.isStatic(f.getModifiers())) { f.setAccessible(true); random = (java.util.Random) f.get(g); }
        if (random == null) throw new IllegalStateException("no random in the generator");
        final java.util.Random rnd = random;
        byte[] blocks = new byte[32768];
        short[] ids = new short[32768];
        return (cx, cz) -> {
            BIOMES.set(biomes);
            try {
                // OverworldChunkGenerator.getChunk, without the Chunk (and its lighting) and the caves
                rnd.setSeed(cx * 341873128712L + cz * 132897987541L);
                java.util.Arrays.fill(blocks, (byte) 0);
                Biome[] b = biomes.getBiomesInArea(null, cx * 16, cz * 16, 16, 16);
                g.buildTerrain(cx, cz, blocks, b, biomes.temperatureMap);
                g.buildSurfaces(cx, cz, blocks, b);
                for (int i = 0; i < 32768; i++) ids[i] = (short) (blocks[i] & 255);
                return ids;
            } finally { BIOMES.remove(); }
        };
    }
}
