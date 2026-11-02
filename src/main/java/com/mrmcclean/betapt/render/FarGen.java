package com.mrmcclean.betapt.render;

import net.minecraft.world.World;
import net.minecraft.world.biome.source.BiomeSource;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.gen.chunk.OverworldChunkGenerator;

/**
 * Beta's part of FarTerrain: a world's name and seed, and a private copy of the overworld generator for land not made
 * yet. The generator normally reads the world's own biome source, which the game uses at the same time, so on the far
 * terrain thread it gets its own (FarGenMixin) and its own seed (for a server's, which the client world doesn't know).
 */
public final class FarGen {
    private FarGen() {}

    public static final ThreadLocal<BiomeSource> BIOMES = new ThreadLocal<>();
    public static final ThreadLocal<Long> SEED = new ThreadLocal<>();

    /** A server's world in the cache: named by its spawn point (what a client knows that stays the same). */
    public static String key(World w) { return "server-" + w.getProperties().getSpawnX() + "_" + w.getProperties().getSpawnZ(); }

    public static long seed(World w) { return w.getSeed(); }

    /** Called on the far terrain thread. */
    public static FarTerrain.Gen create(World world, long seed) {
        // StationAPI's world generation reads the world's biome data on its own path, which the game is using at the
        // same time: a second generator on another thread isn't safe there (a pack fills in from saves and visits)
        if (StationCompat.PRESENT) throw new IllegalStateException("not with StationAPI");
        // another world type (a pack's Skylands, superflat, Indev...) makes other land: only Beta's own is copied
        Object src = world.getChunkSource();
        for (Class<?> k = src.getClass(); k != null && k != Object.class; k = k.getSuperclass())
            for (java.lang.reflect.Field f : k.getDeclaredFields()) {
                if (!net.minecraft.world.chunk.ChunkSource.class.isAssignableFrom(f.getType()) || java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                try {
                    f.setAccessible(true);
                    Object g = f.get(src);
                    if (g != null && g != src && g.getClass() != OverworldChunkGenerator.class)
                        throw new IllegalStateException("this world type's generator (" + g.getClass().getName() + ") isn't Beta's own");
                } catch (IllegalAccessException ignored) {}
            }
        SEED.set(seed);
        BiomeSource biomes;
        try { biomes = new BiomeSource(world); } finally { SEED.remove(); }
        OverworldChunkGenerator g = new OverworldChunkGenerator(world, seed);
        short[] ids = new short[32768];
        return (cx, cz) -> {
            BIOMES.set(biomes);
            try {
                Chunk c = g.getChunk(cx, cz);
                if (c.blocks != null && c.blocks.length >= 32768) {
                    for (int i = 0; i < 32768; i++) ids[i] = (short) (c.blocks[i] & 255);
                } else { // a StationAPI chunk
                    for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) for (int y = 0; y < 128; y++)
                        ids[x << 11 | z << 7 | y] = (short) c.getBlockId(x, y, z);
                }
                return ids;
            } finally { BIOMES.remove(); }
        };
    }
}
