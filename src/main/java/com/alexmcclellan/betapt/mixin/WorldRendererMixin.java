package com.alexmcclellan.betapt.mixin;

import com.alexmcclellan.betapt.render.VoxelWorld;
import net.minecraft.client.render.WorldRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Beta tells its renderer about every block change and every region the server sends. Listening here too
 * keeps the tracer's copy of the world current even when a mod (StationAPI) stores chunks its own way and
 * never goes through the Chunk methods ChunkMixin watches.
 */
@Mixin(WorldRenderer.class)
public class WorldRendererMixin {
    @Inject(method = "blockUpdate", at = @At("HEAD"), require = 0)
    private void betapt$block(int x, int y, int z, CallbackInfo ci) {
        VoxelWorld.markDirty(x, z, x, z);
    }

    @Inject(method = "setBlocksDirty", at = @At("HEAD"), require = 0)
    private void betapt$region(int minX, int minY, int minZ, int maxX, int maxY, int maxZ, CallbackInfo ci) {
        VoxelWorld.markDirty(minX, minZ, maxX, maxZ);
    }
}
