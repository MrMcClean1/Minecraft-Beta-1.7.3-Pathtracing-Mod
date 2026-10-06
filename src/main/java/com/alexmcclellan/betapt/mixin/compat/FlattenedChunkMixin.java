package com.alexmcclellan.betapt.mixin.compat;

import com.alexmcclellan.betapt.render.VoxelWorld;
import net.minecraft.world.chunk.Chunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** StationAPI's chunks replace Beta's block setters (ChunkMixin never sees them): flag the chunk the same way. */
@Pseudo
@Mixin(targets = "net.modificationstation.stationapi.impl.world.chunk.FlattenedChunk", remap = false)
public abstract class FlattenedChunkMixin {
    @Inject(method = {"method_860", "method_861", "setBlockState"}, at = @At("HEAD"), require = 0, remap = false)
    private void betapt$set(CallbackInfoReturnable<Object> cir) {
        VoxelWorld.markDirty((Chunk) (Object) this);
    }

    @Inject(method = "method_876", at = @At("HEAD"), require = 0, remap = false)
    private void betapt$meta(CallbackInfo ci) {
        VoxelWorld.markDirty((Chunk) (Object) this);
    }
}
