package com.alexmcclellan.betapt.render;

import net.minecraft.block.entity.BlockEntity;
import net.minecraft.block.material.Material;
import net.minecraft.world.BlockView;
import net.minecraft.world.biome.source.BiomeSource;

/**
 * A pretend world containing one block (at 0, 64, 0) with a chosen metadata and air
 * everywhere else. Some Beta blocks (grass, furnace, dispenser, chests, stairs) only
 * report their correct face textures when asked with a world, so BlockTable asks them
 * through this.
 */
final class SingleBlockView implements BlockView {
    int id, meta;

    private boolean isTheBlock(int x, int y, int z) {
        return x == 0 && y == 64 && z == 0;
    }

    @Override public int getBlockId(int x, int y, int z) { return isTheBlock(x, y, z) ? id : 0; }
    @Override public BlockEntity getBlockEntity(int x, int y, int z) { return null; }
    @Override public float getNaturalBrightness(int x, int y, int z, int blockLight) { return 1f; }
    @Override public float method_1782(int x, int y, int z) { return 1f; }
    @Override public int getBlockMeta(int x, int y, int z) { return isTheBlock(x, y, z) ? meta : 0; }
    @Override public Material getMaterial(int x, int y, int z) { return Material.AIR; }
    @Override public boolean method_1783(int x, int y, int z) { return false; }
    @Override public boolean shouldSuffocate(int x, int y, int z) { return false; }
    @Override public BiomeSource method_1781() { return null; }
}
