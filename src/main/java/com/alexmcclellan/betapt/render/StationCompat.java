package com.alexmcclellan.betapt.render;

import com.alexmcclellan.betapt.BetaPT;
import net.minecraft.world.chunk.Chunk;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL43;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;

/**
 * StationAPI (the modpack's mod loader) changes two things the tracer reads directly:
 *  - terrain.png is no longer a 16x16 grid of tiles: every texture is packed into one big "game atlas"
 *    wherever it fits. We rebuild a 16x16 grid copy (tile index -> StationAPI sprite) so all our shaders
 *    keep working, and copy the tiles again on the GPU every other frame so water and lava stay animated.
 *  - chunks keep their blocks in sections instead of Beta's byte array, so blocks are read one by one.
 * Without StationAPI none of this runs. StationAPI is reached by reflection: it isn't a build dependency.
 */
public final class StationCompat {
    private StationCompat() {}

    public static final boolean PRESENT = classExists("net.modificationstation.stationapi.api.client.texture.atlas.Atlases");

    private static boolean classExists(String n) {
        try { Class.forName(n, false, StationCompat.class.getClassLoader()); return true; } catch (Throwable t) { return false; }
    }

    // ------------------------------------------------------------------ atlas

    /** Our 16-tiles-wide copy of the terrain textures (0 = not built). */
    public static int gridTexture;
    public static int gridTile;
    private static int[] copies = new int[0]; // per tile: srcX, srcY, dstX, dstY (same-size tiles only)
    private static int copyCount, frame;
    /** The game atlas the grid was built from; StationAPI rebuilds it on resource reloads (joining a server, for one). */
    private static int builtAtlas, builtW, builtH, readFbo, drawFbo;
    /** Set when the game atlas changed: PathTracer then rebuilds the palette (and with it the grid). */
    public static volatile boolean stale;

    /** Highest block ID + 1 the tracers handle (12 bits; StationAPI hands out IDs from 256 up for modded blocks). */
    public static final int MAX_ID = 4096;
    /** Rows of 16 tiles in the terrain grid (16 for Beta's terrain.png; more with StationAPI's modded textures). */
    public static int gridRows = 16;
    /** Modded items' textures as a grid like gui/items.png (ARGB, 16 tiles wide), for the traced hand; null without StationAPI. */
    public static int[] itemGrid;
    public static int itemGridW;

    private static Object atlas(String getter) throws Exception {
        Class<?> atlases = Class.forName("net.modificationstation.stationapi.api.client.texture.atlas.Atlases", true, StationCompat.class.getClassLoader());
        return atlases.getMethod(getter).invoke(null);
    }

    private static int atlasSize(Object atlas) {
        for (Class<?> c = atlas.getClass(); c != null; c = c.getSuperclass()) {
            try {
                java.lang.reflect.Field f = c.getDeclaredField("size");
                f.setAccessible(true);
                return f.getInt(atlas);
            } catch (NoSuchFieldException ignored) {
            } catch (Throwable t) { break; }
        }
        return 256;
    }

    /**
     * Copies every sprite of a StationAPI atlas into a grid 16 tiles wide (tile index t at column t % 16,
     * row t / 16), from the game atlas pixels (RGBA, aw x ah). copiesOut gets {srcX, srcY, dstX, dstY} for
     * the tiles that can be re-copied as they are (same size). Returns {width, height, tile size} or null.
     */
    private static int[] gridFrom(Object atl, ByteBuffer atlasPx, int aw, int ah, ByteBuffer out, int tile, int rows, int[] copiesOut, int[] countOut) throws Exception {
        Method get = atl.getClass().getMethod("getTexture", int.class);
        int n = 0, missing = 0, w = tile * 16;
        Method gx = null, gy = null, gw = null, gh = null;
        for (int t = 0; t < rows * 16; t++) {
            Object s;
            try { s = get.invoke(atl, t); } catch (Throwable e) { s = null; }
            if (s == null) { missing++; continue; }
            if (gx == null) { Class<?> sc = s.getClass(); gx = sc.getMethod("getX"); gy = sc.getMethod("getY"); gw = sc.getMethod("getWidth"); gh = sc.getMethod("getHeight"); }
            int sx = (Integer) gx.invoke(s), sy = (Integer) gy.invoke(s), sw = (Integer) gw.invoke(s), sh = (Integer) gh.invoke(s);
            if (sw <= 0 || sh <= 0 || sx < 0 || sy < 0 || sx + sw > aw || sy + sh > ah) { missing++; continue; }
            int dx = (t & 15) * tile, dy = (t >> 4) * tile;
            for (int y = 0; y < tile; y++)
                for (int x = 0; x < tile; x++) {
                    int src = ((sy + y * sh / tile) * aw + sx + x * sw / tile) * 4, dst = ((dy + y) * w + dx + x) * 4;
                    for (int c = 0; c < 4; c++) out.put(dst + c, atlasPx.get(src + c));
                }
            if (copiesOut != null && sw == tile && sh == tile && n * 4 + 3 < copiesOut.length) {
                copiesOut[n * 4] = sx; copiesOut[n * 4 + 1] = sy; copiesOut[n * 4 + 2] = dx; copiesOut[n * 4 + 3] = dy; n++;
            }
        }
        countOut[0] = n; countOut[1] = missing;
        return new int[]{w, rows * tile, tile};
    }

    /**
     * Rebuilds the terrain grid (every sprite of StationAPI's terrain atlas, Beta's 256 tiles first, then the
     * modded ones) and the items grid, from the game atlas pixels. Returns the terrain grid's RGBA pixels
     * (16 * tile wide, gridRows * tile high), or null if StationAPI's atlas couldn't be read.
     */
    public static ByteBuffer buildGrid(int atlasTex, ByteBuffer atlasPx, int aw, int ah, int srcFormat) {
        builtAtlas = atlasTex; builtW = aw; builtH = ah; stale = false;
        try {
            Object terrain = atlas("getTerrain");
            Object s0 = terrain.getClass().getMethod("getTexture", int.class).invoke(terrain, 0);
            int tile = (Integer) s0.getClass().getMethod("getWidth").invoke(s0);
            if (tile <= 0 || tile > 512) return null;
            int count = Math.max(256, atlasSize(terrain));
            int rows = (count + 15) / 16;
            ByteBuffer out = BufferUtils.createByteBuffer(16 * tile * rows * tile * 4);
            int[] cp = new int[rows * 16 * 4], cnt = new int[2];
            int[] dims = gridFrom(terrain, atlasPx, aw, ah, out, tile, rows, cp, cnt);
            copies = cp; copyCount = cnt[0]; gridTile = tile; gridRows = rows;
            int w = dims[0], h = dims[1];
            dumpGrid(out, w, h, "stationapi-terrain.png");
            if (gridTexture == 0) gridTexture = GL11.glGenTextures();
            int prev = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, gridTexture);
            GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, w, h, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, out);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, org.lwjgl.opengl.GL12.GL_TEXTURE_MAX_LEVEL, 0);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, prev);
            BetaPT.LOGGER.info("StationAPI: {} terrain textures rebuilt as a {}x{} grid from the {}x{} game atlas ({} missing)",
                    rows * 16 - cnt[1], w, h, aw, ah, cnt[1]);
            buildItemGrid(atlasPx, aw, ah);
            return out;
        } catch (Throwable e) {
            BetaPT.LOGGER.warn("StationAPI: could not read the terrain atlas: {}", e.toString());
            return null;
        }
    }

    private static void buildItemGrid(ByteBuffer atlasPx, int aw, int ah) {
        try {
            Object items = atlas("getGuiItems");
            Object s0 = items.getClass().getMethod("getTexture", int.class).invoke(items, 0);
            int tile = (Integer) s0.getClass().getMethod("getWidth").invoke(s0);
            int rows = (Math.max(256, atlasSize(items)) + 15) / 16;
            ByteBuffer out = BufferUtils.createByteBuffer(16 * tile * rows * tile * 4);
            int[] dims = gridFrom(items, atlasPx, aw, ah, out, tile, rows, null, new int[2]);
            int[] argb = new int[dims[0] * dims[1]];
            for (int i = 0; i < argb.length; i++)
                argb[i] = (out.get(i * 4 + 3) & 255) << 24 | (out.get(i * 4) & 255) << 16 | (out.get(i * 4 + 1) & 255) << 8 | (out.get(i * 4 + 2) & 255);
            itemGrid = argb;
            itemGridW = dims[0];
        } catch (Throwable e) {
            BetaPT.LOGGER.warn("StationAPI: could not read the item atlas: {}", e.toString());
        }
    }

    // ------------------------------------------------------------------ texture indices of modded blocks and items

    private static Method spriteSheetGet, sheetIndex;
    private static final java.util.Map<Class<?>, Method> textureFile = new java.util.concurrent.ConcurrentHashMap<>();
    private static final Method NONE;
    static { Method m = null; try { m = Object.class.getMethod("hashCode"); } catch (Exception ignored) {} NONE = m; }

    /**
     * Forge mods (IndustrialCraft 2, BuildCraft, RedPower, Equivalent Exchange) draw from their own texture
     * sheets (getTextureFile()); Apron packs each sheet into StationAPI's atlas. This turns a block's or item's
     * own texture index into the atlas index, the way Apron does when Beta draws it. Anything else: unchanged.
     */
    private static int mapIndex(Object owner, int raw, String atlasGetter) {
        if (!PRESENT || owner == null) return raw;
        try {
            Method tf = textureFile.computeIfAbsent(owner.getClass(), c -> {
                try { Method m = c.getMethod("getTextureFile"); return m.getReturnType() == String.class ? m : NONE; }
                catch (NoSuchMethodException e) { return NONE; }
            });
            if (tf == NONE) return raw;
            String file = (String) tf.invoke(owner);
            if (file == null || file.equals("/terrain.png") || file.equals("/gui/items.png")) return raw;
            if (spriteSheetGet == null) {
                Class<?> client = Class.forName("io.github.fabriccompatibilitylayers.forge.stapi.client.ForgeStAPIClient", true, StationCompat.class.getClassLoader());
                spriteSheetGet = client.getMethod("getSpriteSheet", String.class);
            }
            Object sheet = spriteSheetGet.invoke(null, file);
            if (sheet == null) return raw;
            if (sheetIndex == null)
                for (Method m : sheet.getClass().getMethods()) if (m.getName().equals("getTextureIndex") && m.getParameterCount() == 2) sheetIndex = m;
            return (Integer) sheetIndex.invoke(sheet, atlas(atlasGetter), raw);
        } catch (Throwable t) {
            return raw;
        }
    }

    /** A block face's tile in the terrain grid. */
    public static int terrainTile(Object block, int raw) { return mapIndex(block, raw, "getTerrain"); }

    /** An item's tile in the items grid. */
    public static int itemTile(Object item, int raw) { return mapIndex(item, raw, "getGuiItems"); }

    // ------------------------------------------------------------------ block tables beyond Beta's 256

    public static int blockCount() { return Math.min(MAX_ID, net.minecraft.block.Block.BLOCKS.length); }

    public static int luminance(int id) {
        int[] l = net.minecraft.block.Block.BLOCKS_LIGHT_LUMINANCE;
        return id >= 0 && id < l.length ? l[id] : 0;
    }

    public static boolean opaque(int id) {
        boolean[] o = net.minecraft.block.Block.BLOCKS_OPAQUE;
        return id >= 0 && id < o.length && o[id];
    }

    /** Saves the rebuilt grid as .minecraft/betapt/stationapi-terrain.png, to check tiles against terrain.png. */
    private static void dumpGrid(ByteBuffer px, int w, int h, String name) {
        try {
            java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_ARGB);
            for (int i = 0; i < w * h; i++)
                img.setRGB(i % w, i / w, (px.get(i * 4 + 3) & 255) << 24 | (px.get(i * 4) & 255) << 16 | (px.get(i * 4 + 1) & 255) << 8 | (px.get(i * 4 + 2) & 255));
            java.nio.file.Path dir = com.alexmcclellan.betapt.config.BetaPTConfig.gameDir().resolve("betapt");
            java.nio.file.Files.createDirectories(dir);
            javax.imageio.ImageIO.write(img, "png", dir.resolve(name).toFile());
        } catch (Throwable t) {
            BetaPT.LOGGER.warn("StationAPI: could not save the tile grid: {}", t.toString());
        }
    }

    /** The animated tiles in our grid (water, lava, fire, portals, modded ones): x, y per tile, gridTile pixels square. */
    public static int[] animatedTiles() {
        if (gridTexture == 0 || stale) return new int[0];
        int[] out = new int[copyCount * 2];
        for (int i = 0; i < copyCount; i++) { out[i * 2] = copies[i * 4 + 2]; out[i * 2 + 1] = copies[i * 4 + 3]; }
        return out;
    }

    /** The terrain texture the tracer should sample: our grid with StationAPI, Beta's terrain.png otherwise. */
    public static int terrainTexture(int betaTerrain) {
        if (gridTexture == 0) return betaTerrain;
        if ((frame & 31) == 0 && (betaTerrain != builtAtlas
                || org.lwjgl.opengl.GL45.glGetTextureLevelParameteri(betaTerrain, 0, GL11.GL_TEXTURE_WIDTH) != builtW
                || org.lwjgl.opengl.GL45.glGetTextureLevelParameteri(betaTerrain, 0, GL11.GL_TEXTURE_HEIGHT) != builtH)) stale = true;
        if (stale) { frame++; return gridTexture; } // tiles moved: no copies until the grid is rebuilt
        // animated tiles (water, lava, fire, portal) are redrawn into the game atlas: copy them over on the GPU
        if ((frame++ & 1) == 0 && copyCount > 0) {
            // a framebuffer blit, not glCopyImageSubData: the game atlas's internal format can differ from ours
            if (readFbo == 0) { readFbo = org.lwjgl.opengl.GL30.glGenFramebuffers(); drawFbo = org.lwjgl.opengl.GL30.glGenFramebuffers(); }
            int prevRead = GL11.glGetInteger(org.lwjgl.opengl.GL30.GL_READ_FRAMEBUFFER_BINDING);
            int prevDraw = GL11.glGetInteger(org.lwjgl.opengl.GL30.GL_DRAW_FRAMEBUFFER_BINDING);
            org.lwjgl.opengl.GL30.glBindFramebuffer(org.lwjgl.opengl.GL30.GL_READ_FRAMEBUFFER, readFbo);
            org.lwjgl.opengl.GL30.glFramebufferTexture2D(org.lwjgl.opengl.GL30.GL_READ_FRAMEBUFFER, org.lwjgl.opengl.GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, betaTerrain, 0);
            org.lwjgl.opengl.GL30.glBindFramebuffer(org.lwjgl.opengl.GL30.GL_DRAW_FRAMEBUFFER, drawFbo);
            org.lwjgl.opengl.GL30.glFramebufferTexture2D(org.lwjgl.opengl.GL30.GL_DRAW_FRAMEBUFFER, org.lwjgl.opengl.GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, gridTexture, 0);
            for (int i = 0; i < copyCount; i++) {
                int sx = copies[i * 4], sy = copies[i * 4 + 1], dx = copies[i * 4 + 2], dy = copies[i * 4 + 3];
                org.lwjgl.opengl.GL30.glBlitFramebuffer(sx, sy, sx + gridTile, sy + gridTile, dx, dy, dx + gridTile, dy + gridTile,
                        GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST);
            }
            org.lwjgl.opengl.GL30.glBindFramebuffer(org.lwjgl.opengl.GL30.GL_READ_FRAMEBUFFER, prevRead);
            org.lwjgl.opengl.GL30.glBindFramebuffer(org.lwjgl.opengl.GL30.GL_DRAW_FRAMEBUFFER, prevDraw);
        }
        return gridTexture;
    }

    // ------------------------------------------------------------------ chunks

    /** True when the chunk keeps Beta's own block arrays (no StationAPI). */
    private static long readNanos; private static int reads;

    public static boolean legacy(Chunk c) { return c.blocks != null && c.blocks.length >= 32768 && c.meta != null && !PRESENT; }

    /**
     * The chunk's blocks in Beta's layout (index x << 11 | z << 7 | y, metadata as nibbles).
     * IDs up to MAX_ID - 1 (StationAPI's modded blocks are 256 and up); anything higher shows as stone.
     */
    public static void read(Chunk c, short[] ids, byte[] meta) {
        if (legacy(c)) {
            byte[] b = c.blocks;
            for (int i = 0; i < 32768; i++) ids[i] = (short) (b[i] & 255);
            System.arraycopy(c.meta.bytes, 0, meta, 0, 16384);
            return;
        }
        long t0 = System.nanoTime();
        java.util.Arrays.fill(meta, (byte) 0);
        for (int x = 0; x < 16; x++)
            for (int z = 0; z < 16; z++)
                for (int y = 0; y < 128; y++) {
                    int i = x << 11 | z << 7 | y;
                    int id = c.getBlockId(x, y, z);
                    if (id >= MAX_ID || id < 0) id = 1;
                    ids[i] = (short) id;
                    if (id != 0) {
                        int m = c.getBlockMeta(x, y, z) & 15;
                        meta[i >> 1] |= (byte) ((i & 1) == 0 ? m : m << 4);
                    }
                }
        readNanos += System.nanoTime() - t0;
        if (++reads == 256) BetaPT.LOGGER.info("StationAPI: reading a chunk takes {} ms on average", String.format("%.2f", readNanos / 256 / 1e6));
    }
}
