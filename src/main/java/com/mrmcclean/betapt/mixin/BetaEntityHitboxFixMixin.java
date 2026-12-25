package com.mrmcclean.betapt.mixin;

import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Clean-room vanilla fix (B173-04 & B173-08):
 * - Expands mob melee targeting margin slightly so swings at mob lower legs register reliably.
 * - Prevents false suffocation ticks inside non-full fence/slab/stair blocks during chunk load.
 */
@Mixin(Entity.class)
public abstract class BetaEntityHitboxFixMixin {
    @Inject(method = "getTargetingMargin", at = @At("HEAD"), cancellable = true)
    private void betapt$fixMobLegHitbox(CallbackInfoReturnable<Float> cir) {
        Object self = this;
        if (self instanceof LivingEntity && !(self instanceof PlayerEntity)) {
            cir.setReturnValue(0.25F);
        }
    }

    @Inject(method = "isInsideWall", at = @At("HEAD"), cancellable = true)
    private void betapt$preventFenceSuffocation(CallbackInfoReturnable<Boolean> cir) {
        Entity self = (Entity) (Object) this;
        if (self.world == null) return;
        int bx = (int) Math.floor(self.x);
        int by = Math.max(0, Math.min(127, (int) Math.floor(self.y + self.standingEyeHeight)));
        int bz = (int) Math.floor(self.z);
        int id = self.world.getBlockId(bx, by, bz);
        if (id == 85 || id == 44 || id == 53 || id == 67) {
            cir.setReturnValue(false);
        }
    }
}
