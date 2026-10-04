package com.alexmcclellan.betapt.vk;

/**
 * One chunk (16 x 128 x 16) to triangles for the hardware tracer: a square for every full-cube
 * block face that isn't hidden behind another full cube. Faces of blocks with see-through
 * texture pixels (leaves, glass) go in a second list, which the tracer tests pixel by pixel.
 *
 * Each triangle also carries what the shader needs to colour it: block id, which face (Beta's
 * numbering), the texture tile, and the biome tint for grass tops and leaves.
 */
final class ChunkMesher {
    float[] verts;      // chunk-local x, y, z per corner, 4 corners per face; opaque faces first
    int[] indices;      // 6 per face
    int[] info;         // 2 per triangle (see vkpath.comp TriInfo)
    int opaqueFaces, cutoutFaces;

    static final int CUBE = 1;
    private static final int[][] DIR = {{-1, 0, 0}, {1, 0, 0}, {0, -1, 0}, {0, 1, 0}, {0, 0, -1}, {0, 0, 1}};
    private static final int[] BETA_FACE = {4, 5, 0, 1, 2, 3};
    private static final int[][][] CORNERS = {
            {{0, 0, 0}, {0, 0, 1}, {0, 1, 1}, {0, 1, 0}},
            {{1, 0, 0}, {1, 1, 0}, {1, 1, 1}, {1, 0, 1}},
            {{0, 0, 0}, {1, 0, 0}, {1, 0, 1}, {0, 0, 1}},
            {{0, 1, 0}, {0, 1, 1}, {1, 1, 1}, {1, 1, 0}},
            {{0, 0, 0}, {0, 1, 0}, {1, 1, 0}, {1, 0, 0}},
            {{0, 0, 1}, {1, 0, 1}, {1, 1, 1}, {0, 1, 1}},
    };

    static boolean cutout(int id) { return id == 18 || id == 20 || id == 52 || id == 79; } // leaves, glass, spawner, ice

    /**
     * ids, meta: Beta's chunk arrays (index x << 11 | z << 7 | y; meta 4 bits per block).
     * grass, foliage: 0xRRGGBB per column, index x * 16 + z. blockInfo: BlockTable's table, 8 ints per (id, meta).
     */
    ChunkMesher(byte[] ids, byte[] meta, int[] grass, int[] foliage, int[] blockInfo) {
        for (int pass = 0; pass < 2; pass++) {
            int op = 0, cu = 0;
            for (int x = 0; x < 16; x++)
                for (int z = 0; z < 16; z++)
                    for (int y = 0; y < 128; y++) {
                        int i = x << 11 | z << 7 | y;
                        int id = ids[i] & 255;
                        if (id == 0) continue;
                        int m = (i & 1) == 0 ? meta[i >> 1] & 15 : (meta[i >> 1] >> 4) & 15;
                        int entry = id * 16 + m;
                        int word = blockInfo[entry * 8];
                        if ((word & 15) != CUBE) continue;
                        boolean cut = cutout(id);
                        for (int d = 0; d < 6; d++) {
                            int nx = x + DIR[d][0], ny = y + DIR[d][1], nz = z + DIR[d][2];
                            if (ny < 0) continue;
                            if (nx >= 0 && nz >= 0 && nx < 16 && nz < 16 && ny < 128) {
                                int ni = nx << 11 | nz << 7 | ny;
                                int nid = ids[ni] & 255;
                                if (nid != 0 && !cutout(nid)) {
                                    int nm = (ni & 1) == 0 ? meta[ni >> 1] & 15 : (meta[ni >> 1] >> 4) & 15;
                                    if ((blockInfo[(nid * 16 + nm) * 8] & 15) == CUBE) continue; // hidden behind a full cube
                                }
                            }
                            if (pass == 1) {
                                int f = cut ? opaqueFaces + cu : op;
                                int face = BETA_FACE[d];
                                int tile = blockInfo[entry * 8 + 1 + face] & 255;
                                if (id == 2 && face >= 2 && y < 127) {
                                    int above = ids[i + 1] & 255;
                                    if (above == 78 || above == 80) tile = 68; // snowy grass side
                                }
                                int tintType = (word >> 4) & 15, tintMask = (word >> 8) & 63;
                                int tint = 0;
                                if ((tintMask & (1 << face)) != 0) {
                                    int rgb = switch (tintType) {
                                        case 1 -> grass[x * 16 + z];
                                        case 2 -> foliage[x * 16 + z];
                                        case 3 -> 0x619961;
                                        case 4 -> 0x80A755;
                                        default -> 0xFFFFFF;
                                    };
                                    tint = (rgb & 0xFFFFFF) | 1 << 24;
                                }
                                int v = f * 4;
                                for (int c = 0; c < 4; c++) {
                                    verts[(v + c) * 3] = x + CORNERS[d][c][0];
                                    verts[(v + c) * 3 + 1] = y + CORNERS[d][c][1];
                                    verts[(v + c) * 3 + 2] = z + CORNERS[d][c][2];
                                }
                                int k = f * 6;
                                indices[k] = v; indices[k + 1] = v + 1; indices[k + 2] = v + 2;
                                indices[k + 3] = v; indices[k + 4] = v + 2; indices[k + 5] = v + 3;
                                int w0 = id | face << 8 | tile << 11;
                                info[f * 4] = w0; info[f * 4 + 1] = tint; info[f * 4 + 2] = w0; info[f * 4 + 3] = tint;
                            }
                            if (cut) cu++; else op++;
                        }
                    }
            if (pass == 0) {
                opaqueFaces = op;
                cutoutFaces = cu;
                int faces = Math.max(1, op + cu);
                verts = new float[faces * 12];
                indices = new int[faces * 6];
                info = new int[faces * 4];
            }
        }
    }
}
