package com.alexmcclellan.betapt.render;

import com.alexmcclellan.betapt.BetaPT;
import net.minecraft.block.Block;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL43;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;

/**
 * Everything the shader needs to know about each block type, for all 256 IDs x 16
 * metadata values: what shape it is, which terrain.png tile each of its 6 faces uses,
 * whether those faces get the biome grass/leaf tint, and its box size if it isn't a
 * full cube. Built once from Beta's own Block classes, so modded or retextured blocks
 * follow automatically.
 *
 * Shapes the tracer understands in M3:
 *   CUBE   full block
 *   CROSS  two diagonal planes (flowers, tall grass, saplings, sugar cane, crops, fire, cobweb)
 *   BOX    a single box smaller than the block (slabs, snow, torches, fences as a post, ...)
 *   LIQUID water and lava, see-through with a lowered surface
 * Stairs, doors, fences with connections, beds and other multi-part shapes are rough
 * approximations until M6.
 */
public final class BlockTable {
    public static final int AIR = 0, CUBE = 1, CROSS = 2, BOX = 3, LIQUID = 4, SKIP = 5;
    // tint types: which biome colour multiplies the tinted faces
    public static final int TINT_NONE = 0, TINT_GRASS = 1, TINT_FOLIAGE = 2, TINT_SPRUCE = 3, TINT_BIRCH = 4;
    // flags
    public static final int FLAG_TRANSLUCENT = 1; // blend and keep going (water, ice)
    public static final int FLAG_BOX_UV = 2;      // texture follows the box, not the block (torches)

    private static final int ENTRIES = 256 * 16;
    private static final int INTS = 8; // info, 6 face textures, spare

    private int infoBuffer, boxBuffer;

    public int infoBuffer() { return infoBuffer; }
    public int boxBuffer() { return boxBuffer; }

    public void build() {
        SingleBlockView view = new SingleBlockView();
        IntBuffer info = BufferUtils.createIntBuffer(ENTRIES * INTS);
        FloatBuffer boxes = BufferUtils.createFloatBuffer(ENTRIES * 8);
        int counted = 0;
        for (int id = 0; id < 256; id++) {
            Block b = Block.BLOCKS[id];
            for (int meta = 0; meta < 16; meta++) {
                int shape = AIR, tint = TINT_NONE, tintMask = 0, flags = 0;
                int[] tex = new int[6];
                float[] box = {0, 0, 0, 1, 1, 1};
                if (b != null && id != 0) {
                    counted++;
                    int render = b.getRenderType();
                    shape = switch (render) {
                        case 0, 13, 14, 15, 16, 17, 10, 7, 8, 9, 2, 5, 11, 12 -> CUBE;
                        case 1, 3, 6 -> CROSS;
                        case 4 -> LIQUID;
                        default -> SKIP;
                    };
                    view.id = id;
                    view.meta = meta;
                    for (int side = 0; side < 6; side++) {
                        // Prefer the world-aware lookup: grass, furnaces, dispensers, chests and stairs
                        // only give the right face textures that way.
                        try {
                            tex[side] = b.getTextureId(view, 0, 64, 0, side) & 255;
                        } catch (Throwable t) {
                            try {
                                tex[side] = b.getTexture(side, meta) & 255;
                            } catch (Throwable t2) {
                                tex[side] = b.textureId & 255;
                            }
                        }
                    }
                    if (shape == CUBE) {
                        box = boundsFor(b, id, meta, render);
                        boolean full = box[0] == 0 && box[1] == 0 && box[2] == 0 && box[3] == 1 && box[4] == 1 && box[5] == 1;
                        if (!full) shape = BOX;
                    }
                    if (shape == LIQUID) {
                        int m = meta >= 8 ? 0 : meta;
                        box = new float[]{0, 0, 0, 1, 1f - (m + 1) / 9f, 1};
                        if (id == 8 || id == 9) flags |= FLAG_TRANSLUCENT;
                    }
                    if (id == 79) flags |= FLAG_TRANSLUCENT; // ice
                    if (render == 2) flags |= FLAG_BOX_UV;   // torches: texture centred on the stick

                    if (id == 2) { tint = TINT_GRASS; tintMask = 1 << 1; }                      // grass block, top only
                    if (id == 18) {                                                           // leaves
                        tint = (meta & 1) == 1 ? TINT_SPRUCE : (meta & 2) == 2 ? TINT_BIRCH : TINT_FOLIAGE;
                        tintMask = 63;
                    }
                    if (id == 31 && meta != 0) { tint = TINT_GRASS; tintMask = 63; }          // tall grass and fern
                }
                info.put(shape | tint << 4 | tintMask << 8 | flags << 16);
                info.put(tex);
                info.put(0);
                boxes.put(new float[]{box[0], box[1], box[2], 0, box[3], box[4], box[5], 0});
            }
        }
        info.flip();
        boxes.flip();
        infoBuffer = upload(info, null);
        boxBuffer = upload(null, boxes);
        BetaPT.LOGGER.info("Block table built for {} block types", counted / 16);
    }

    /** Box size for blocks that aren't full cubes. Most come from Beta's own bounds; a few depend on metadata. */
    private static float[] boundsFor(Block b, int id, int meta, int render) {
        switch (id) {
            case 78: { float h = 2 * (1 + (meta & 7)) / 16f; return new float[]{0, 0, 0, 1, h, 1}; } // snow layer
            case 44: return new float[]{0, 0, 0, 1, 0.5f, 1};                                       // slab
            case 60: return new float[]{0, 0, 0, 1, 15 / 16f, 1};                                   // farmland
            default: break;
        }
        switch (render) {
            case 2: {                                                                        // torch: stick against the wall it hangs on
                float w = 1 / 16f, h = 10 / 16f;
                return switch (meta & 7) {
                    case 1 -> new float[]{0.15f - w, 0.2f, 0.5f - w, 0.15f + w, 0.2f + h, 0.5f + w};
                    case 2 -> new float[]{0.85f - w, 0.2f, 0.5f - w, 0.85f + w, 0.2f + h, 0.5f + w};
                    case 3 -> new float[]{0.5f - w, 0.2f, 0.15f - w, 0.5f + w, 0.2f + h, 0.15f + w};
                    case 4 -> new float[]{0.5f - w, 0.2f, 0.85f - w, 0.5f + w, 0.2f + h, 0.85f + w};
                    default -> new float[]{0.5f - w, 0, 0.5f - w, 0.5f + w, h, 0.5f + w};
                };
            }
            case 5: case 9: return new float[]{0, 0, 0, 1, 1 / 16f, 1};                     // redstone wire, rails
            case 11: return new float[]{6 / 16f, 0, 6 / 16f, 10 / 16f, 1, 10 / 16f};        // fence post (no connections yet)
            case 13: return new float[]{1 / 16f, 0, 1 / 16f, 15 / 16f, 1, 15 / 16f};        // cactus
            case 14: return new float[]{0, 0, 0, 1, 9 / 16f, 1};                            // bed
            case 15: return new float[]{0, 0, 0, 1, 2 / 16f, 1};                            // repeater
            case 7: {                                                                        // door, same rule as DoorBlock.rotate
                float f = 3 / 16f;
                int r = (meta & 4) == 0 ? (meta - 1) & 3 : meta & 3;
                return switch (r) {
                    case 0 -> new float[]{0, 0, 0, 1, 1, f};
                    case 1 -> new float[]{1 - f, 0, 0, 1, 1, 1};
                    case 2 -> new float[]{0, 0, 1 - f, 1, 1, 1};
                    default -> new float[]{0, 0, 0, f, 1, 1};
                };
            }
            case 8: {                                                                        // ladder, same rule as LadderBlock
                float f = 2 / 16f;
                return switch (meta) {
                    case 2 -> new float[]{0, 0, 1 - f, 1, 1, 1};
                    case 3 -> new float[]{0, 0, 0, 1, 1, f};
                    case 4 -> new float[]{1 - f, 0, 0, 1, 1, 1};
                    case 5 -> new float[]{0, 0, 0, f, 1, 1};
                    default -> new float[]{0, 0, 0, 1, 1, 1};
                };
            }
            case 12: return new float[]{6 / 16f, 0, 6 / 16f, 10 / 16f, 8 / 16f, 10 / 16f};  // lever (rough)
            case 10: return new float[]{0, 0, 0, 1, 1, 1};                                  // stairs: full cube until M6
            default: break;
        }
        return new float[]{(float) b.minX, (float) b.minY, (float) b.minZ, (float) b.maxX, (float) b.maxY, (float) b.maxZ};
    }

    private static int upload(IntBuffer ints, FloatBuffer floats) {
        int buf = GL15.glGenBuffers();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, buf);
        if (ints != null) GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, ints, GL15.GL_STATIC_DRAW);
        else GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, floats, GL15.GL_STATIC_DRAW);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
        return buf;
    }
}
