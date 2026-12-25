package com.mrmcclean.betapt.mixin;

import com.mrmcclean.betapt.render.VoxelWorld;
import net.minecraft.world.chunk.Chunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Every block change in singleplayer goes through one of these three Chunk methods.
 * We flag the chunk so VoxelWorld re-uploads it on the next frame.
 *
 * In multiplayer, whole chunks (and big regions after explosions) arrive from the
 * server through loadFromPacket, which writes straight into the block arrays without
 * going through setBlock, so that is hooked as well.
 */
@Mixin(Chunk.class)
public class ChunkMixin {
    @Inject(method = "setBlock(IIIII)Z", at = @At("HEAD"))
    private void betapt$setBlockMeta(int x, int y, int z, int id, int meta, CallbackInfoReturnable<Boolean> cir) {
        VoxelWorld.markDirty((Chunk) (Object) this);
    }

    @Inject(method = "setBlock(IIII)Z", at = @At("HEAD"))
    private void betapt$setBlock(int x, int y, int z, int id, CallbackInfoReturnable<Boolean> cir) {
        VoxelWorld.markDirty((Chunk) (Object) this);
    }

    @Inject(method = "setBlockMeta", at = @At("HEAD"))
    private void betapt$setMeta(int x, int y, int z, int meta, CallbackInfo ci) {
        VoxelWorld.markDirty((Chunk) (Object) this);
    }

    @Inject(method = "loadFromPacket", at = @At("RETURN"))
    private void betapt$fromServer(byte[] bytes, int minX, int minY, int minZ, int maxX, int maxY, int maxZ, int offset,
                                   CallbackInfoReturnable<Integer> cir) {
        Chunk self = (Chunk) (Object) this;
        // B173-01: Refresh heightmap on SMP chunk packet receipt to eliminate dark shadow columns
        self.populateHeightMapOnly();
        VoxelWorld.markDirty(self);
    }

    @Inject(method = "unload", at = @At("HEAD"))
    private void betapt$onUnload(CallbackInfo ci) {
        VoxelWorld.markDirty((Chunk) (Object) this);
    }
}
