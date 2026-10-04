package com.alexmcclellan.betapt.render;

import com.alexmcclellan.betapt.BetaPT;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL43;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;

/**
 * One average colour per block ID and metadata, taken from the top face of each block
 * in terrain.png (so it follows whatever texture pack is active).
 *
 * Only used by the M2 debug map. M3 replaces it with real per-pixel texturing.
 * Grass, leaves and tall grass are stored grey in terrain.png and tinted green at
 * draw time by Beta, so we apply a fixed green here.
 */
public final class BlockPalette {
    private int buffer;
    /** M8b: each block's average colour (meta 0) as 0xRRGGBB, for the Vulkan probe. */
    public static final int[] RGB = new int[256];
    /** M8c: terrain.png as ARGB pixels, for the Vulkan tracer. */
    public static int[] ATLAS;
    public static int ATLAS_W, ATLAS_H;

    public int buffer() { return buffer; }

    public void build(Minecraft mc) {
        int tex = mc.textureManager.getTextureId("/terrain.png");
        int prev2D = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
        int w = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH);
        int h = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT);
        ByteBuffer px = BufferUtils.createByteBuffer(w * h * 4);
        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
        GL11.glGetTexImage(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, px);
        int tile = w / 16;
        ATLAS_W = w;
        ATLAS_H = h;
        ATLAS = new int[w * h];
        for (int i = 0; i < w * h; i++)
            ATLAS[i] = (px.get(i * 4 + 3) & 255) << 24 | (px.get(i * 4) & 255) << 16 | (px.get(i * 4 + 1) & 255) << 8 | (px.get(i * 4 + 2) & 255);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, prev2D);

        FloatBuffer colors = BufferUtils.createFloatBuffer(256 * 16 * 4);
        for (int id = 0; id < 256; id++) {
            Block block = Block.BLOCKS[id];
            for (int meta = 0; meta < 16; meta++) {
                float[] c = {0, 0, 0, 0};
                if (block != null) {
                    int t;
                    try {
                        t = block.getTexture(1, meta);
                    } catch (Throwable e) {
                        t = block.textureId;
                    }
                    c = average(px, w, tile, t);
                    if (id == 2 || id == 18 || id == 31) { // grass block top, leaves, tall grass
                        c[0] *= 0.55f; c[1] *= 0.85f; c[2] *= 0.40f;
                    }
                }
                if (meta == 0) RGB[id] = (Math.min(255, (int) (c[0] * 255)) << 16) | (Math.min(255, (int) (c[1] * 255)) << 8) | Math.min(255, (int) (c[2] * 255));
                colors.put(c);
            }
        }
        colors.flip();
        buffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, buffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, colors, GL15.GL_STATIC_DRAW);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
        BetaPT.LOGGER.info("Block palette built from terrain.png ({}x{})", w, h);
    }

    private static float[] average(ByteBuffer px, int w, int tile, int t) {
        int ox = (t & 15) * tile, oy = (t >> 4) * tile;
        float r = 0, g = 0, b = 0;
        int n = 0;
        for (int y = 0; y < tile; y++) {
            for (int x = 0; x < tile; x++) {
                int i = ((oy + y) * w + ox + x) * 4;
                int a = px.get(i + 3) & 255;
                if (a < 128) continue;
                r += (px.get(i) & 255) / 255f;
                g += (px.get(i + 1) & 255) / 255f;
                b += (px.get(i + 2) & 255) / 255f;
                n++;
            }
        }
        if (n == 0) return new float[]{0, 0, 0, 0};
        return new float[]{r / n, g / n, b / n, 1};
    }
}
