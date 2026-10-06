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

    /** Our 16x16-tile copy of the terrain tiles (0 = not built). */
    public static int gridTexture;
    private static int gridTile;
    private static int[] copies = new int[0]; // per tile: srcX, srcY, dstX, dstY (same-size tiles only)
    private static int copyCount, frame;
    /** The game atlas the grid was built from; StationAPI rebuilds it on resource reloads (joining a server, for one). */
    private static int builtAtlas, builtW, builtH, readFbo, drawFbo;
    /** Set when the game atlas changed: PathTracer then rebuilds the palette (and with it the grid). */
    public static volatile boolean stale;

    /**
     * Rebuilds the grid from the game atlas pixels (RGBA, aw x ah). Returns the grid's RGBA pixels,
     * size 16*tile square, or null if StationAPI's atlas couldn't be read.
     */
    public static ByteBuffer buildGrid(int atlasTex, ByteBuffer atlas, int aw, int ah, int srcFormat) {
        builtAtlas = atlasTex; builtW = aw; builtH = ah; stale = false;
        try {
            Class<?> atlases = Class.forName("net.modificationstation.stationapi.api.client.texture.atlas.Atlases", true, StationCompat.class.getClassLoader());
            Object terrain = atlases.getMethod("getTerrain").invoke(null);
            Method get = terrain.getClass().getMethod("getTexture", int.class);
            Object s0 = get.invoke(terrain, 0);
            Class<?> sc = s0.getClass();
            Method gx = sc.getMethod("getX"), gy = sc.getMethod("getY"), gw = sc.getMethod("getWidth"), gh = sc.getMethod("getHeight");
            int tile = (Integer) gw.invoke(s0);
            if (tile <= 0 || tile > 512) return null;
            int size = tile * 16;
            ByteBuffer out = BufferUtils.createByteBuffer(size * size * 4);
            int[] cp = new int[256 * 4];
            int n = 0, missing = 0;
            for (int t = 0; t < 256; t++) {
                Object s;
                try { s = get.invoke(terrain, t); } catch (Throwable e) { s = null; }
                if (s == null) { missing++; continue; }
                int sx = (Integer) gx.invoke(s), sy = (Integer) gy.invoke(s), sw = (Integer) gw.invoke(s), sh = (Integer) gh.invoke(s);
                if (sw <= 0 || sh <= 0 || sx < 0 || sy < 0 || sx + sw > aw || sy + sh > ah) { missing++; continue; }
                int dx = (t & 15) * tile, dy = (t >> 4) * tile;
                for (int y = 0; y < tile; y++)
                    for (int x = 0; x < tile; x++) {
                        int src = ((sy + y * sh / tile) * aw + sx + x * sw / tile) * 4, dst = ((dy + y) * size + dx + x) * 4;
                        for (int c = 0; c < 4; c++) out.put(dst + c, atlas.get(src + c));
                    }
                if (sw == tile && sh == tile) { cp[n * 4] = sx; cp[n * 4 + 1] = sy; cp[n * 4 + 2] = dx; cp[n * 4 + 3] = dy; n++; }
            }
            copies = cp; copyCount = n; gridTile = tile;
            dumpGrid(out, size);
            if (gridTexture == 0) gridTexture = GL11.glGenTextures();
            int prev = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, gridTexture);
            GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, size, size, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, out);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, org.lwjgl.opengl.GL12.GL_TEXTURE_MAX_LEVEL, 0);
            BetaPT.LOGGER.info("StationAPI: terrain tiles rebuilt as a {}x{} grid from the {}x{} game atlas ({} tiles, {} missing)",
                    size, size, aw, ah, 256 - missing, missing);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, prev);
            return out;
        } catch (Throwable e) {
            BetaPT.LOGGER.warn("StationAPI: could not read the terrain atlas: {}", e.toString());
            return null;
        }
    }

    /** Saves the rebuilt grid as .minecraft/betapt/stationapi-terrain.png, to check tiles against terrain.png. */
    private static void dumpGrid(ByteBuffer px, int size) {
        try {
            java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(size, size, java.awt.image.BufferedImage.TYPE_INT_ARGB);
            for (int i = 0; i < size * size; i++)
                img.setRGB(i % size, i / size, (px.get(i * 4 + 3) & 255) << 24 | (px.get(i * 4) & 255) << 16 | (px.get(i * 4 + 1) & 255) << 8 | (px.get(i * 4 + 2) & 255));
            java.nio.file.Path dir = com.alexmcclellan.betapt.config.BetaPTConfig.gameDir().resolve("betapt");
            java.nio.file.Files.createDirectories(dir);
            javax.imageio.ImageIO.write(img, "png", dir.resolve("stationapi-terrain.png").toFile());
        } catch (Throwable t) {
            BetaPT.LOGGER.warn("StationAPI: could not save the tile grid: {}", t.toString());
        }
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
     * Block IDs above 255 (StationAPI allows more) show as stone for now.
     */
    public static void read(Chunk c, byte[] ids, byte[] meta) {
        if (legacy(c)) {
            System.arraycopy(c.blocks, 0, ids, 0, 32768);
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
                    if (id > 255 || id < 0) id = 1;
                    ids[i] = (byte) id;
                    if (id != 0) {
                        int m = c.getBlockMeta(x, y, z) & 15;
                        meta[i >> 1] |= (byte) ((i & 1) == 0 ? m : m << 4);
                    }
                }
        readNanos += System.nanoTime() - t0;
        if (++reads == 256) BetaPT.LOGGER.info("StationAPI: reading a chunk takes {} ms on average", String.format("%.2f", readNanos / 256 / 1e6));
    }
}
