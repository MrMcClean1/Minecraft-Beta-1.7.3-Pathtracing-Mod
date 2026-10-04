package com.alexmcclellan.betapt.mixin;

import com.alexmcclellan.betapt.render.VoxelWorld;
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
 * Known gap: in multiplayer, whole chunks arrive from the server by writing straight
 * into the block arrays. Those are caught when the chunk object first appears, but
 * a later full-chunk resend would be missed. To be handled before multiplayer testing.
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
}
