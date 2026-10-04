package com.alexmcclellan.betapt.render;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL43;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.HashMap;
import java.util.Map;

/**
 * M6: mobs in the path-traced world.
 *
 * Every Beta mob is a handful of boxes (ModelPart): head, body, legs. Each frame, before the
 * path tracer runs, Beta's entity pass is run once "dry" (nothing drawn to the screen) and
 * ModelPartMixin reports each box as it would be drawn, together with OpenGL's current
 * transform, which already has the walk animation, body turn, creeper swell and so on baked
 * in. We turn that into a box floating in the world (centre, axes, size) plus where its skin
 * sits on the mob's texture, and the path tracer draws, lights and shadows those boxes like
 * the rest of the world. Beta's own drawing of the boxes is then switched off.
 *
 * Boxes are grouped per entity with a bounding box around each group, so a ray only looks
 * at a mob's parts if it passes near that mob at all.
 */
public final class EntityCapture {
    private EntityCapture() {}

    public static boolean active;               // true only during the dry capture pass
    public static boolean suppressModels;       // true during Beta's real entity pass: boxes are path traced instead
    private static final int MAX_ENTITIES = 256, MAX_BOXES = 4096;
    private static final double MAX_DISTANCE = 160;

    // this frame's camera, set by PathTracer when it reads Beta's matrices
    private static final double[] viewRows = new double[9];  // rows of the view rotation R
    private static final double[] viewT = new double[3];
    private static double camX, camY, camZ;                   // camera entity position the matrices are relative to

    // collected boxes: centre (world), inverse axes (9), half size (3), albedo (3),
    // skin layer, texture offset u/v, mirror flag, box size in texels (packed)
    private static final double[][] boxes = new double[MAX_BOXES][];
    private static int boxCount;
    private static final int[] entFirst = new int[MAX_ENTITIES], entCount = new int[MAX_ENTITIES];
    private static int entityCount;
    private static boolean inEntity;

    // finished list from the previous frame, ready to upload
    private static final double[][] readyBoxes = new double[MAX_BOXES][];
    private static int readyBoxCount, readyEntityCount;
    private static final int[] readyFirst = new int[MAX_ENTITIES], readyCount = new int[MAX_ENTITIES];

    private static final FloatBuffer mvBuf = BufferUtils.createFloatBuffer(16);
    private static final Map<Integer, float[]> albedoCache = new HashMap<>();
    private static int boxBuffer, entityBuffer;

    /** Called from Camera.fromGl with the view matrix it just read. */
    static void setView(float[] m, double entX, double entY, double entZ) {
        viewRows[0] = m[0]; viewRows[1] = m[4]; viewRows[2] = m[8];
        viewRows[3] = m[1]; viewRows[4] = m[5]; viewRows[5] = m[9];
        viewRows[6] = m[2]; viewRows[7] = m[6]; viewRows[8] = m[10];
        viewT[0] = m[12]; viewT[1] = m[13]; viewT[2] = m[14];
        camX = entX; camY = entY; camZ = entZ;
    }

    /** Start of Beta's entity pass. */
    public static void begin() {
        boxCount = 0;
        entityCount = 0;
        active = true;
    }

    /** End of Beta's entity pass: hand the list to the next frame. */
    public static void end() {
        active = false;
        for (int i = 0; i < boxCount; i++) readyBoxes[i] = boxes[i];
        readyBoxCount = boxCount;
        System.arraycopy(entFirst, 0, readyFirst, 0, entityCount);
        System.arraycopy(entCount, 0, readyCount, 0, entityCount);
        readyEntityCount = entityCount;
    }

    private static float entityBrightness = 1f;
    private static final FloatBuffer colorBuf = BufferUtils.createFloatBuffer(16);

    /**
     * Beta passes its own lighting (the mob's light level) through the drawing colour for
     * overlays like sheep wool and the red hurt flash. We divide it back out, because the
     * path tracer does its own lighting.
     */
    public static void beginEntity(net.minecraft.entity.Entity entity, float tickDelta, double x, double y, double z) {
        entityBrightness = 1f;
        if (active && entity != null) {
            try { entityBrightness = Math.max(0.05f, entity.getBrightnessAtEyes(tickDelta)); } catch (Throwable ignored) {}
        }
        beginEntity(x, y, z);
    }

    public static void beginEntity(double x, double y, double z) {
        inEntity = false;
        if (!active || entityCount >= MAX_ENTITIES) return;
        // x, y, z are relative to the camera; skip far-away mobs
        if (x * x + y * y + z * z > MAX_DISTANCE * MAX_DISTANCE) return;
        entFirst[entityCount] = boxCount;
        entCount[entityCount] = 0;
        inEntity = true;
    }

    public static void endEntity() {
        if (!inEntity) return;
        inEntity = false;
        if (entCount[entityCount] > 0) entityCount++;
    }

    /**
     * One model box being drawn. (x0..x1 etc.) is the box in model units, scale is Beta's
     * 1/16, pivot and angles are the part's own, exactly as ModelPart.render applies them.
     */
    public static void addPart(float x0, float y0, float z0, float x1, float y1, float z1, float scale,
                               float px, float py, float pz, float pitch, float yaw, float roll,
                               int texU, int texV, int sx, int sy, int sz, boolean mirror) {
        if (!inEntity || boxCount >= MAX_BOXES) return;
        GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, mvBuf);
        double[] m = new double[16];
        for (int i = 0; i < 16; i++) m[i] = mvBuf.get(i);
        // M = MV * T(pivot * scale) * Rz(roll) * Ry(yaw) * Rx(pitch) * S(scale), same order as ModelPart.render
        m = mul(m, translate(px * scale, py * scale, pz * scale));
        if (roll != 0) m = mul(m, rotZ(roll));
        if (yaw != 0) m = mul(m, rotY(yaw));
        if (pitch != 0) m = mul(m, rotX(pitch));
        m = mul(m, scaleM(scale));
        // into the world: worldRel = R^T (M q - t); A = R^T * M3 maps box directions into the world
        double[] a = new double[9];
        for (int r = 0; r < 3; r++) for (int c = 0; c < 3; c++) {
            double s = 0;
            for (int k = 0; k < 3; k++) s += viewRows[k * 3 + r] * m[c * 4 + k];
            a[r * 3 + c] = s;
        }
        double cx = (x0 + x1) * 0.5, cy = (y0 + y1) * 0.5, cz = (z0 + z1) * 0.5;
        double[] mc = new double[3];
        for (int k = 0; k < 3; k++) mc[k] = m[k] * cx + m[4 + k] * cy + m[8 + k] * cz + m[12 + k] - viewT[k];
        double wx = camX, wy = camY, wz = camZ;
        for (int k = 0; k < 3; k++) {
            wx += viewRows[k * 3] * mc[k];
            wy += viewRows[k * 3 + 1] * mc[k];
            wz += viewRows[k * 3 + 2] * mc[k];
        }
        double[] inv = invert3(a);
        if (inv == null) return;
        // the drawing colour, with Beta's lighting divided back out (dyed wool, hurt flash, creeper flash)
        GL11.glGetFloat(GL11.GL_CURRENT_COLOR, colorBuf);
        double tr = Math.min(1.0, colorBuf.get(0) / entityBrightness), tg = Math.min(1.0, colorBuf.get(1) / entityBrightness),
                tb = Math.min(1.0, colorBuf.get(2) / entityBrightness), alpha = colorBuf.get(3);
        tr = Math.pow(tr, 2.2); tg = Math.pow(tg, 2.2); tb = Math.pow(tb, 2.2);
        boolean textured = GL11.glIsEnabled(GL11.GL_TEXTURE_2D);
        double layer, cr, cg, cb;
        if (!textured) {
            // an untextured overlay drawn over the mob (red hurt flash, white creeper flash): a tint, not a box of its own
            layer = -2; cr = tr; cg = tg; cb = tb;
        } else {
            layer = skinLayerOfBoundTexture();
            if (layer < 0) {
                float[] alb = albedoOfBoundTexture();
                cr = alb[0] * tr; cg = alb[1] * tg; cb = alb[2] * tb;
            } else {
                cr = tr; cg = tg; cb = tb; // multiplies the skin's own colours
            }
        }
        boxes[boxCount++] = new double[]{wx, wy, wz, inv[0], inv[1], inv[2], inv[3], inv[4], inv[5], inv[6], inv[7], inv[8],
                Math.abs(x1 - x0) * 0.5, Math.abs(y1 - y0) * 0.5, Math.abs(z1 - z0) * 0.5, cr, cg, cb,
                layer, texU, texV, mirror ? 1 : 0, sx + sy * 256 + sz * 65536, alpha};
        entCount[entityCount]++;
    }

    /**
     * Upload last frame's boxes, positioned relative to this frame's camera block.
     * Box buffer: 6 vec4 per box (centre + half x, inverse axes rows + half y/z, albedo + skin
     * layer, texture u/v + mirror + packed size).
     * Entity buffer: 2 vec4 per entity (bounding box min + first box, max + box count).
     */
    public static int upload(int camBlockX, int camBlockY, int camBlockZ) {
        if (boxBuffer == 0) { boxBuffer = GL15.glGenBuffers(); entityBuffer = GL15.glGenBuffers(); }
        FloatBuffer b = BufferUtils.createFloatBuffer(Math.max(1, readyBoxCount) * 24);
        FloatBuffer e = BufferUtils.createFloatBuffer(Math.max(1, readyEntityCount) * 8);
        if (lastBoxes.length < readyBoxCount * 24) lastBoxes = new float[Math.max(readyBoxCount, 64) * 24 * 2];
        for (int i = 0; i < readyBoxCount; i++) {
            double[] x = readyBoxes[i];
            b.put((float) (x[0] - camBlockX)).put((float) (x[1] - camBlockY)).put((float) (x[2] - camBlockZ)).put((float) x[12]);
            b.put((float) x[3]).put((float) x[4]).put((float) x[5]).put((float) x[13]);
            b.put((float) x[6]).put((float) x[7]).put((float) x[8]).put((float) x[14]);
            b.put((float) x[9]).put((float) x[10]).put((float) x[11]).put((float) x[23]); // .w: overlay opacity
            b.put((float) x[15]).put((float) x[16]).put((float) x[17]).put((float) x[18]);
            b.put((float) x[19]).put((float) x[20]).put((float) x[21]).put((float) x[22]);
        }
        for (int i = 0; i < readyEntityCount; i++) {
            double[] lo = {1e9, 1e9, 1e9}, hi = {-1e9, -1e9, -1e9};
            for (int k = readyFirst[i]; k < readyFirst[i] + readyCount[i]; k++) {
                double[] x = readyBoxes[k];
                // a box's reach along each world axis: |A| * half size, where A is the inverse of the stored inverse
                double r = Math.sqrt(x[12] * x[12] + x[13] * x[13] + x[14] * x[14]) / minScale(x);
                for (int c = 0; c < 3; c++) { lo[c] = Math.min(lo[c], x[c] - r); hi[c] = Math.max(hi[c], x[c] + r); }
            }
            e.put((float) (lo[0] - camBlockX)).put((float) (lo[1] - camBlockY)).put((float) (lo[2] - camBlockZ)).put(readyFirst[i]);
            e.put((float) (hi[0] - camBlockX)).put((float) (hi[1] - camBlockY)).put((float) (hi[2] - camBlockZ)).put(readyCount[i]);
        }
        b.flip();
        b.get(lastBoxes, 0, readyBoxCount * 24);
        lastBoxCount = readyBoxCount;
        b.rewind();
        e.flip();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, boxBuffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, b, GL15.GL_STREAM_DRAW);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, entityBuffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, e, GL15.GL_STREAM_DRAW);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
        return readyEntityCount;
    }

    public static int boxBuffer() { return boxBuffer; }

    // M8c: the same boxes for the Vulkan tracer (24 floats each, as in the box buffer)
    private static float[] lastBoxes = new float[64 * 24];
    private static int lastBoxCount;
    public static float[] lastBoxes() { return lastBoxes; }
    public static int lastUploadedCount() { return lastBoxCount; }
    public static int skinCount() { return skinCount; }

    /** Every skin copied in so far, ARGB, 64 x 32 per layer, layers one after the other (for the Vulkan tracer). */
    public static int[] skinPixels() {
        if (skinArray == 0 || skinCount == 0) return new int[0];
        java.nio.ByteBuffer px = BufferUtils.createByteBuffer(SKIN_W * SKIN_H * 4 * MAX_SKINS);
        int bound = GL11.glGetInteger(org.lwjgl.opengl.GL30.GL_TEXTURE_BINDING_2D_ARRAY);
        GL11.glBindTexture(org.lwjgl.opengl.GL30.GL_TEXTURE_2D_ARRAY, skinArray);
        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
        GL11.glGetTexImage(org.lwjgl.opengl.GL30.GL_TEXTURE_2D_ARRAY, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, px);
        GL11.glBindTexture(org.lwjgl.opengl.GL30.GL_TEXTURE_2D_ARRAY, bound);
        int[] out = new int[SKIN_W * SKIN_H * skinCount];
        for (int i = 0; i < out.length; i++)
            out[i] = (px.get(i * 4 + 3) & 255) << 24 | (px.get(i * 4) & 255) << 16 | (px.get(i * 4 + 1) & 255) << 8 | (px.get(i * 4 + 2) & 255);
        return out;
    }
    public static int skinArray() { return skinArray; }

    // ---- skins: every 64 x 32 mob texture copied into one texture array the tracer can read ----
    private static final int SKIN_W = 64, SKIN_H = 32, MAX_SKINS = 128;
    private static int skinArray, skinCount;
    private static final Map<Integer, Integer> skinLayers = new HashMap<>();

    /** Layer of the texture Beta has bound right now (copied in the first time), or -1 if it isn't a 64 x 32 skin. */
    private static int skinLayerOfBoundTexture() {
        int tex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        Integer known = skinLayers.get(tex);
        if (known != null) return known;
        int layer = -1;
        int w = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH);
        int h = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT);
        if (w == SKIN_W && h == SKIN_H && skinCount < MAX_SKINS) {
            if (skinArray == 0) {
                skinArray = GL11.glGenTextures();
                int bound = GL11.glGetInteger(org.lwjgl.opengl.GL30.GL_TEXTURE_BINDING_2D_ARRAY);
                GL11.glBindTexture(org.lwjgl.opengl.GL30.GL_TEXTURE_2D_ARRAY, skinArray);
                org.lwjgl.opengl.GL42.glTexStorage3D(org.lwjgl.opengl.GL30.GL_TEXTURE_2D_ARRAY, 1, GL11.GL_RGBA8, SKIN_W, SKIN_H, MAX_SKINS);
                GL11.glTexParameteri(org.lwjgl.opengl.GL30.GL_TEXTURE_2D_ARRAY, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
                GL11.glTexParameteri(org.lwjgl.opengl.GL30.GL_TEXTURE_2D_ARRAY, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
                GL11.glBindTexture(org.lwjgl.opengl.GL30.GL_TEXTURE_2D_ARRAY, bound);
            }
            layer = skinCount++;
            org.lwjgl.opengl.GL43.glCopyImageSubData(tex, GL11.GL_TEXTURE_2D, 0, 0, 0, 0,
                    skinArray, org.lwjgl.opengl.GL30.GL_TEXTURE_2D_ARRAY, 0, 0, 0, layer, SKIN_W, SKIN_H, 1);
        }
        skinLayers.put(tex, layer);
        return layer;
    }
    public static int entityBuffer() { return entityBuffer; }
    public static int lastBoxCount() { return readyBoxCount; }

    /** Smallest stretch of the inverse axes, i.e. 1 / largest world size per local unit (for a safe bounding box). */
    private static double minScale(double[] x) {
        double s = Double.MAX_VALUE;
        for (int r = 0; r < 3; r++) {
            double l = Math.sqrt(x[3 + r * 3] * x[3 + r * 3] + x[4 + r * 3] * x[4 + r * 3] + x[5 + r * 3] * x[5 + r * 3]);
            s = Math.min(s, l);
        }
        return Math.max(s, 1e-6);
    }

    /** Average colour of the mob's skin (linear light), worked out once per texture. */
    private static float[] albedoOfBoundTexture() {
        int tex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        float[] cached = albedoCache.get(tex);
        if (cached != null) return cached;
        float[] out = {0.5f, 0.5f, 0.5f};
        try {
            int w = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH);
            int h = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT);
            if (w > 0 && h > 0 && w * h <= 1024 * 1024) {
                ByteBuffer px = BufferUtils.createByteBuffer(w * h * 4);
                GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
                GL11.glGetTexImage(GL11.GL_TEXTURE_2D, 0, GL12.GL_BGRA, GL11.GL_UNSIGNED_BYTE, px);
                double r = 0, g = 0, bl = 0, n = 0;
                for (int i = 0; i < w * h; i++) {
                    int a = px.get(i * 4 + 3) & 255;
                    if (a < 128) continue;
                    bl += Math.pow((px.get(i * 4) & 255) / 255.0, 2.2);
                    g += Math.pow((px.get(i * 4 + 1) & 255) / 255.0, 2.2);
                    r += Math.pow((px.get(i * 4 + 2) & 255) / 255.0, 2.2);
                    n++;
                }
                if (n > 0) out = new float[]{(float) (r / n), (float) (g / n), (float) (bl / n)};
            }
        } catch (Throwable ignored) {
        }
        albedoCache.put(tex, out);
        return out;
    }

    // ---- small matrix helpers (column-major 4x4, like OpenGL) ----
    private static double[] mul(double[] a, double[] b) {
        double[] r = new double[16];
        for (int c = 0; c < 4; c++) for (int row = 0; row < 4; row++) {
            double s = 0;
            for (int k = 0; k < 4; k++) s += a[k * 4 + row] * b[c * 4 + k];
            r[c * 4 + row] = s;
        }
        return r;
    }
    private static double[] translate(double x, double y, double z) {
        return new double[]{1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, x, y, z, 1};
    }
    private static double[] scaleM(double s) {
        return new double[]{s, 0, 0, 0, 0, s, 0, 0, 0, 0, s, 0, 0, 0, 0, 1};
    }
    private static double[] rotX(double a) { double c = Math.cos(a), s = Math.sin(a); return new double[]{1, 0, 0, 0, 0, c, s, 0, 0, -s, c, 0, 0, 0, 0, 1}; }
    private static double[] rotY(double a) { double c = Math.cos(a), s = Math.sin(a); return new double[]{c, 0, -s, 0, 0, 1, 0, 0, s, 0, c, 0, 0, 0, 0, 1}; }
    private static double[] rotZ(double a) { double c = Math.cos(a), s = Math.sin(a); return new double[]{c, s, 0, 0, -s, c, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1}; }

    /** Inverse of a row-major 3x3 matrix, or null if it's flat. */
    private static double[] invert3(double[] a) {
        double det = a[0] * (a[4] * a[8] - a[5] * a[7]) - a[1] * (a[3] * a[8] - a[5] * a[6]) + a[2] * (a[3] * a[7] - a[4] * a[6]);
        if (Math.abs(det) < 1e-12) return null;
        double id = 1.0 / det;
        return new double[]{
                (a[4] * a[8] - a[5] * a[7]) * id, (a[2] * a[7] - a[1] * a[8]) * id, (a[1] * a[5] - a[2] * a[4]) * id,
                (a[5] * a[6] - a[3] * a[8]) * id, (a[0] * a[8] - a[2] * a[6]) * id, (a[2] * a[3] - a[0] * a[5]) * id,
                (a[3] * a[7] - a[4] * a[6]) * id, (a[1] * a[6] - a[0] * a[7]) * id, (a[0] * a[4] - a[1] * a[3]) * id};
    }
}
