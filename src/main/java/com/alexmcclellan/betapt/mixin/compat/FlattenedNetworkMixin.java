package com.alexmcclellan.betapt.mixin.compat;

import com.alexmcclellan.betapt.render.VoxelWorld;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A chunk section from a StationAPI server doesn't tell Beta's renderer anything: re-read that chunk. */
@Pseudo
@Mixin(targets = "net.modificationstation.stationapi.impl.client.network.FlattenedClientPlayNetworkHandler", remap = false)
public abstract class FlattenedNetworkMixin {
    @Inject(method = "onChunkSection", at = @At("RETURN"), require = 0, remap = false)
    private void betapt$section(@Coerce Object packet, CallbackInfo ci) {
        try {
            Class<?> c = packet.getClass();
            VoxelWorld.markDirtyChunk(c.getField("chunkX").getInt(packet), c.getField("chunkZ").getInt(packet));
        } catch (ReflectiveOperationException ignored) {
        }
    }
}
