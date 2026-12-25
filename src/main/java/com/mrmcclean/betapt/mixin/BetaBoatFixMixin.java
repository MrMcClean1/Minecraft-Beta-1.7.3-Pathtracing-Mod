package com.mrmcclean.betapt.mixin;

import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.vehicle.BoatEntity;
import net.minecraft.item.Item;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Clean-room vanilla fix (B173-05):
 * - Prevents Beta boats from shattering on gentle shoreline taps.
 * - Drops a full boat item when broken by a player.
 * - Nudges dismounting players onto a safe non-suffocating spot above the boat.
 */
@Mixin(BoatEntity.class)
public abstract class BetaBoatFixMixin {
    @Shadow public int damageWobbleStrength;

    @Inject(method = "damage", at = @At("HEAD"), cancellable = true)
    private void betapt$sturdyBoatDamage(Entity source, int amount, CallbackInfoReturnable<Boolean> cir) {
        BoatEntity self = (BoatEntity) (Object) this;
        if (self.world == null || self.world.isRemote || self.dead) return;
        if (source == null && amount <= 2) {
            cir.setReturnValue(false);
            return;
        }
        if (source != null && (this.damageWobbleStrength + amount * 10) > 40) {
            self.dropItem(Item.BOAT.id, 1, 0.0F);
            self.markDead();
            cir.setReturnValue(true);
        }
    }

    @Inject(method = "interact", at = @At("RETURN"))
    private void betapt$safeBoatDismount(PlayerEntity player, CallbackInfoReturnable<Boolean> cir) {
        BoatEntity self = (BoatEntity) (Object) this;
        if (self.world == null || self.world.isRemote || player == null) return;
        // If player just dismounted (no longer passenger), lift slightly if clipping into shore block
        if (self.passenger == null && player.isInsideWall()) {
            player.setPosition(self.x, self.y + 1.25, self.z);
        }
    }
}
