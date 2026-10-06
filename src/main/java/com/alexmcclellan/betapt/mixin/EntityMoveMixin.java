package com.alexmcclellan.betapt.mixin;

import net.minecraft.client.network.MultiplayerClientPlayerEntity;
import net.minecraft.entity.Entity;
import net.minecraft.world.World;
import net.minecraft.world.chunk.EmptyChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * On a server, your own player can tick before the server has sent the ground under you: Beta's client then
 * treats it as air and you fall into the terrain (worse with StationAPI, whose chunk packets are bigger).
 * Until the chunk you stand in has arrived, you stay where you are.
 */
@Mixin(Entity.class)
public abstract class EntityMoveMixin {
    @Shadow public World world;
    @Shadow public double x, z, velocityX, velocityY, velocityZ;

    private static World betapt$world;
    private static boolean betapt$groundSeen;
    private static long betapt$since;

    @Inject(method = "move", at = @At("HEAD"), cancellable = true, require = 0)
    private void betapt$waitForGround(double dx, double dy, double dz, CallbackInfo ci) {
        if (!((Object) this instanceof MultiplayerClientPlayerEntity) || world == null || !world.isRemote) return;
        if (world != betapt$world) { betapt$world = world; betapt$groundSeen = false; betapt$since = System.nanoTime(); }
        if (betapt$groundSeen) return; // only right after joining (or changing dimension): never over real gaps later
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
        boolean arrived = !(world.getChunk(bx >> 4, bz >> 4) instanceof EmptyChunk);
        if (arrived) for (int y = 0; y < 128 && !betapt$groundSeen; y++) if (world.getBlockId(bx, y, bz) != 0) betapt$groundSeen = true;
        if (!betapt$groundSeen && System.nanoTime() - betapt$since < 15_000_000_000L) {
            velocityX = velocityY = velocityZ = 0;
            ci.cancel();
        } else betapt$groundSeen = true;
    }
}
