package com.mrmcclean.betapt.mixin;

import net.minecraft.entity.Entity;
import net.minecraft.world.World;
import net.minecraft.world.dimension.PortalForcer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Clean-room vanilla fix (B173-07):
 * Widens Nether portal return search radius (160 blocks vs vanilla 128) and selects the
 * strictly closest active portal block on (x, z) so offset portals link back cleanly instead
 * of generating duplicate Overworld portals hundreds of blocks away.
 */
@Mixin(PortalForcer.class)
public abstract class BetaPortalFixMixin {
    @Inject(method = "teleportToValidPortal", at = @At("HEAD"), cancellable = true)
    private void betapt$exactNearestPortalLink(World world, Entity entity, CallbackInfoReturnable<Boolean> cir) {
        if (world == null || entity == null) return;
        int ex = (int) Math.floor(entity.x);
        int ez = (int) Math.floor(entity.z);
        final int radius = 160;
        double bestDistSq = Double.MAX_VALUE;
        int bestX = 0, bestY = -1, bestZ = 0;

        for (int cx = (ex - radius) >> 4; cx <= (ex + radius) >> 4; cx++) {
            for (int cz = (ez - radius) >> 4; cz <= (ez + radius) >> 4; cz++) {
                if (!world.isPosLoaded(cx << 4, 64, cz << 4)) continue;
                int x0 = Math.max(ex - radius, cx << 4);
                int x1 = Math.min(ex + radius, (cx << 4) + 15);
                int z0 = Math.max(ez - radius, cz << 4);
                int z1 = Math.min(ez + radius, (cz << 4) + 15);
                for (int x = x0; x <= x1; x++) {
                    double dx = (x + 0.5) - entity.x;
                    if (dx * dx >= bestDistSq) continue;
                    for (int z = z0; z <= z1; z++) {
                        double dz = (z + 0.5) - entity.z;
                        double horizSq = dx * dx + dz * dz;
                        if (horizSq >= bestDistSq) continue;
                        for (int y = 126; y >= 1; y--) {
                            if (world.getBlockId(x, y, z) == 90) {
                                int floorY = y;
                                while (floorY > 1 && world.getBlockId(x, floorY - 1, z) == 90) {
                                    floorY--;
                                }
                                double dy = (floorY + 0.5) - entity.y;
                                double distSq = horizSq + dy * dy * 0.25;
                                if (distSq < bestDistSq) {
                                    bestDistSq = distSq;
                                    bestX = x;
                                    bestY = floorY;
                                    bestZ = z;
                                }
                                break;
                            }
                        }
                    }
                }
            }
        }

        if (bestY >= 0) {
            entity.setPosition(bestX + 0.5, bestY + 0.1, bestZ + 0.5);
            entity.velocityX = 0.0;
            entity.velocityY = 0.0;
            entity.velocityZ = 0.0;
            cir.setReturnValue(true);
        }
    }
}
