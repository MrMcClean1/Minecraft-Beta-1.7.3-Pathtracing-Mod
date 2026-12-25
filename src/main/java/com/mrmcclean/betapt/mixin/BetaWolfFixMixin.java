package com.mrmcclean.betapt.mixin;

import net.minecraft.entity.passive.WolfEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Clean-room vanilla fix (B173-09):
 * Keeps tamed wolf tail-height health metadata synced in SMP and nudges tamed wolves out of
 * accidental lava teleports when safe air is immediately adjacent.
 */
@Mixin(WolfEntity.class)
public abstract class BetaWolfFixMixin {
    @Inject(method = "tick", at = @At("TAIL"))
    private void betapt$syncWolfHealthAndLavaSafety(CallbackInfo ci) {
        WolfEntity self = (WolfEntity) (Object) this;
        if (self.world == null || self.world.isRemote || !self.isTamed()) return;
        // Keep DataTracker slot 18 (health) synced for SMP clients
        try {
            self.getDataTracker().set(18, Integer.valueOf(self.health));
        } catch (Throwable ignored) {}
        // Guard accidental lava warp: hop onto nearest safe dry block within 1 block
        int bx = (int) Math.floor(self.x);
        int by = Math.max(1, Math.min(125, (int) Math.floor(self.y)));
        int bz = (int) Math.floor(self.z);
        int id = self.world.getBlockId(bx, by, bz);
        if (id == 10 || id == 11) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dz == 0) continue;
                    int nid = self.world.getBlockId(bx + dx, by, bz + dz);
                    int below = self.world.getBlockId(bx + dx, by - 1, bz + dz);
                    if (nid == 0 && below != 0 && below != 10 && below != 11) {
                        self.setPosition(bx + dx + 0.5, by + 0.1, bz + dz + 0.5);
                        self.fireTicks = 0;
                        return;
                    }
                }
            }
        }
    }
}
