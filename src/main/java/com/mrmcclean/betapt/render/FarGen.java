package com.mrmcclean.betapt.render;

import net.minecraft.util.math.noise.OctavePerlinNoiseSampler;
import net.minecraft.util.math.noise.OctaveSimplexNoiseSampler;
import net.minecraft.world.World;
import net.minecraft.world.biome.Biome;
import net.minecraft.world.biome.source.BiomeSource;
import net.minecraft.world.gen.chunk.OverworldChunkGenerator;

import java.util.Arrays;
import java.util.Random;

/**
 * Beta's part of FarTerrain: a world's name and seed, and a private copy of the overworld generator for land not made
 * yet. Only its terrain and surface steps run, into a block array of our own: making a Chunk would light it, and
 * lighting queues updates on the world the game is using (a second thread there broke its queue). The generator
 * normally reads the world's own biome source too, so on the far terrain thread it gets its own (FarGenMixin) with
 * its own seed (FarSeedMixin: a server's, which the client world doesn't know). Under StationAPI, a standalone
 * pure-math copy of Beta's noise samplers runs completely off-world so background chunk generation is thread-safe.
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
        // Under StationAPI, use a pure-math Beta 1.7.3 overworld noise generator with zero World references so the
        // background worker never races StationAPI's biome or chunk hooks.
        if (StationCompat.PRESENT) return createStandalone(seed);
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
        Random random = null;
        for (java.lang.reflect.Field f : OverworldChunkGenerator.class.getDeclaredFields())
            if (f.getType() == Random.class && !java.lang.reflect.Modifier.isStatic(f.getModifiers())) { f.setAccessible(true); random = (Random) f.get(g); }
        if (random == null) throw new IllegalStateException("no random in the generator");
        final Random rnd = random;
        byte[] blocks = new byte[32768];
        short[] ids = new short[32768];
        return (cx, cz) -> {
            BIOMES.set(biomes);
            try {
                // OverworldChunkGenerator.getChunk, without the Chunk (and its lighting) and the caves
                rnd.setSeed(cx * 341873128712L + cz * 132897987541L);
                Arrays.fill(blocks, (byte) 0);
                Biome[] b = biomes.getBiomesInArea(null, cx * 16, cz * 16, 16, 16);
                g.buildTerrain(cx, cz, blocks, b, biomes.temperatureMap);
                g.buildSurfaces(cx, cz, blocks, b);
                for (int i = 0; i < 32768; i++) ids[i] = (short) (blocks[i] & 255);
                return ids;
            } finally { BIOMES.remove(); }
        };
    }

    /**
     * Thread-safe standalone Beta 1.7.3 Overworld terrain + surface generator using only Beta's noise samplers and
     * Biome.getBiome lookup (zero World references, safe alongside StationAPI).
     */
    private static FarTerrain.Gen createStandalone(long seed) {
        final Random rnd = new Random(seed);
        final OctavePerlinNoiseSampler minLimit = new OctavePerlinNoiseSampler(rnd, 16);
        final OctavePerlinNoiseSampler maxLimit = new OctavePerlinNoiseSampler(rnd, 16);
        final OctavePerlinNoiseSampler perlin1 = new OctavePerlinNoiseSampler(rnd, 8);
        final OctavePerlinNoiseSampler perlin2 = new OctavePerlinNoiseSampler(rnd, 4);
        final OctavePerlinNoiseSampler perlin3 = new OctavePerlinNoiseSampler(rnd, 4);
        final OctavePerlinNoiseSampler scaleNoise = new OctavePerlinNoiseSampler(rnd, 10);
        final OctavePerlinNoiseSampler depthNoise = new OctavePerlinNoiseSampler(rnd, 16);
        final OctaveSimplexNoiseSampler tempSampler = new OctaveSimplexNoiseSampler(new Random(seed * 9871L), 4);
        final OctaveSimplexNoiseSampler downSampler = new OctaveSimplexNoiseSampler(new Random(seed * 39811L), 4);
        final OctaveSimplexNoiseSampler weirdSampler = new OctaveSimplexNoiseSampler(new Random(seed * 543321L), 2);

        final double[] tempMap = new double[256];
        final double[] downMap = new double[256];
        final double[] weirdMap = new double[256];
        final Biome[] biomes = new Biome[256];
        final double[] heightMap = new double[5 * 17 * 5];
        final double[] scaleBuf = new double[25];
        final double[] depthBuf = new double[25];
        final double[] perlinBuf = new double[5 * 17 * 5];
        final double[] minBuf = new double[5 * 17 * 5];
        final double[] maxBuf = new double[5 * 17 * 5];
        final double[] sandBuf = new double[256];
        final double[] gravelBuf = new double[256];
        final double[] surfBuf = new double[256];
        final byte[] blocks = new byte[32768];
        final short[] ids = new short[32768];

        return (cx, cz) -> {
            rnd.setSeed(cx * 341873128712L + cz * 132897987541L);
            Arrays.fill(blocks, (byte) 0);

            // 1. Biomes (exact Beta 1.7.3 BiomeSource.getBiomesInArea math)
            tempSampler.sample(tempMap, cx * 16, cz * 16, 16, 16, 0.02500000037252903, 0.02500000037252903, 0.25);
            downSampler.sample(downMap, cx * 16, cz * 16, 16, 16, 0.05000000074505806, 0.05000000074505806, 0.3333333333333333);
            weirdSampler.sample(weirdMap, cx * 16, cz * 16, 16, 16, 0.25, 0.25, 0.5882352941176471);
            for (int i = 0; i < 256; i++) {
                double w = weirdMap[i] * 1.1 + 0.5;
                double t = (tempMap[i] * 0.15 + 0.7) * 0.99 + w * 0.01;
                double d = (downMap[i] * 0.15 + 0.5) * 0.998 + w * 0.002;
                t = 1.0 - (1.0 - t) * (1.0 - t);
                if (t < 0.0) t = 0.0; else if (t > 1.0) t = 1.0;
                if (d < 0.0) d = 0.0; else if (d > 1.0) d = 1.0;
                tempMap[i] = t;
                downMap[i] = d;
                biomes[i] = Biome.getBiome(t, d);
            }

            // 2. 5x17x5 density grid (exact OverworldChunkGenerator.generateHeightMap math)
            int x0 = cx * 4, z0 = cz * 4;
            scaleNoise.create(scaleBuf, x0, z0, 5, 5, 1.121, 1.121, 0.5);
            depthNoise.create(depthBuf, x0, z0, 5, 5, 200.0, 200.0, 0.5);
            perlin1.create(perlinBuf, x0, 0.0, z0, 5, 17, 5, 684.412 / 80.0, 684.412 / 160.0, 684.412 / 80.0);
            minLimit.create(minBuf, x0, 0.0, z0, 5, 17, 5, 684.412, 684.412, 684.412);
            maxLimit.create(maxBuf, x0, 0.0, z0, 5, 17, 5, 684.412, 684.412, 684.412);
            int i3d = 0, i2d = 0;
            for (int gx = 0; gx < 5; gx++) {
                int bx = gx * 3 + 1;
                for (int gz = 0; gz < 5; gz++) {
                    int bz = gz * 3 + 1;
                    double t = tempMap[bx * 16 + bz];
                    double d = downMap[bx * 16 + bz] * t;
                    double m = 1.0 - d; m *= m; m *= m; m = 1.0 - m;
                    double sc = (scaleBuf[i2d] + 256.0) / 512.0 * m;
                    if (sc > 1.0) sc = 1.0;
                    double dp = depthBuf[i2d] / 8000.0;
                    if (dp < 0.0) dp = -dp * 0.3;
                    dp = dp * 3.0 - 2.0;
                    if (dp < 0.0) {
                        dp /= 2.0;
                        if (dp < -1.0) dp = -1.0;
                        dp /= 1.4; dp /= 2.0;
                        sc = 0.0;
                    } else {
                        if (dp > 1.0) dp = 1.0;
                        dp /= 8.0;
                    }
                    if (sc < 0.0) sc = 0.0;
                    sc += 0.5;
                    dp = dp * 17.0 / 16.0;
                    double yMid = 8.5 + dp * 4.0;
                    i2d++;
                    for (int gy = 0; gy < 17; gy++) {
                        double fall = (gy - yMid) * 12.0 / sc;
                        if (fall < 0.0) fall *= 4.0;
                        double lo = minBuf[i3d] / 512.0;
                        double hi = maxBuf[i3d] / 512.0;
                        double sel = (perlinBuf[i3d] / 10.0 + 1.0) / 2.0;
                        double v = sel < 0.0 ? lo : sel > 1.0 ? hi : lo + (hi - lo) * sel;
                        v -= fall;
                        if (gy > 13) {
                            double top = (float) (gy - 13) / 3.0f;
                            v = v * (1.0 - top) - 10.0 * top;
                        }
                        heightMap[i3d++] = v;
                    }
                }
            }

            // 3. Build stone / water / ice volume
            for (int gx = 0; gx < 4; gx++) {
                for (int gz = 0; gz < 4; gz++) {
                    for (int gy = 0; gy < 16; gy++) {
                        double d000 = heightMap[(gx * 5 + gz) * 17 + gy];
                        double d010 = heightMap[(gx * 5 + gz + 1) * 17 + gy];
                        double d100 = heightMap[((gx + 1) * 5 + gz) * 17 + gy];
                        double d110 = heightMap[((gx + 1) * 5 + gz + 1) * 17 + gy];
                        double dy00 = (heightMap[(gx * 5 + gz) * 17 + gy + 1] - d000) * 0.125;
                        double dy01 = (heightMap[(gx * 5 + gz + 1) * 17 + gy + 1] - d010) * 0.125;
                        double dy10 = (heightMap[((gx + 1) * 5 + gz) * 17 + gy + 1] - d100) * 0.125;
                        double dy11 = (heightMap[((gx + 1) * 5 + gz + 1) * 17 + gy + 1] - d110) * 0.125;
                        for (int sy = 0; sy < 8; sy++) {
                            double vx0 = d000, vx1 = d010;
                            double dx0 = (d100 - d000) * 0.25, dx1 = (d110 - d010) * 0.25;
                            int y = gy * 8 + sy;
                            for (int sx = 0; sx < 4; sx++) {
                                int x = gx * 4 + sx;
                                double vz = vx0, dz = (vx1 - vx0) * 0.25;
                                int idx = (x << 11) | ((gz * 4) << 7) | y;
                                for (int sz = 0; sz < 4; sz++) {
                                    int z = gz * 4 + sz;
                                    byte b = 0;
                                    if (vz > 0.0) b = 1; // stone
                                    else if (y < 64) b = (y == 63 && tempMap[x * 16 + z] < 0.5) ? (byte) 79 : (byte) 9; // ice or water
                                    blocks[idx] = b;
                                    idx += 128;
                                    vz += dz;
                                }
                                vx0 += dx0;
                                vx1 += dx1;
                            }
                            d000 += dy00; d010 += dy01; d100 += dy10; d110 += dy11;
                        }
                    }
                }
            }

            // 4. Build biome surfaces (grass, dirt, sand, gravel)
            double scale = 1.0 / 32.0;
            perlin2.create(sandBuf, cx * 16, cz * 16, 0.0, 16, 16, 1, scale, scale, 1.0);
            perlin2.create(gravelBuf, cx * 16, 109.0134, cz * 16, 16, 1, 16, scale, 1.0, scale);
            perlin3.create(surfBuf, cx * 16, cz * 16, 0.0, 16, 16, 1, scale * 2.0, scale * 2.0, scale * 2.0);
            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    Biome bio = biomes[x + z * 16];
                    boolean sand = sandBuf[x + z * 16] + rnd.nextDouble() * 0.2 > 0.0;
                    boolean gravel = gravelBuf[x + z * 16] + rnd.nextDouble() * 0.2 > 3.0;
                    int depth = (int) (surfBuf[x + z * 16] / 3.0 + 3.0 + rnd.nextDouble() * 0.25);
                    int run = -1;
                    byte top = bio.topBlockId;
                    byte soil = bio.soilBlockId;
                    int base = (z << 11) | (x << 7);
                    for (int y = 127; y >= 0; y--) {
                        int idx = base | y;
                        if (y <= rnd.nextInt(5)) { blocks[idx] = 7; continue; }
                        byte cur = blocks[idx];
                        if (cur == 0) { run = -1; }
                        else if (cur == 1) {
                            if (run == -1) {
                                if (depth <= 0) { top = 0; soil = 1; }
                                else if (y >= 60 && y <= 65) {
                                    top = bio.topBlockId;
                                    soil = bio.soilBlockId;
                                    if (gravel) { top = 0; soil = 13; }
                                    if (sand) { top = 12; soil = 12; }
                                }
                                if (y < 64 && top == 0) top = 9;
                                run = depth;
                                blocks[idx] = y >= 63 ? top : soil;
                            } else if (run > 0) {
                                run--;
                                blocks[idx] = soil;
                                if (run == 0 && soil == 12) { run = rnd.nextInt(4); soil = 24; }
                            }
                        }
                    }
                }
            }

            for (int i = 0; i < 32768; i++) ids[i] = (short) (blocks[i] & 255);
            return ids;
        };
    }
}
