package com.mrmcclean.betapt.mixin;

import net.minecraft.block.FenceBlock;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Clean-room vanilla fix (B173-08):
 * Allows placing fences directly on any block face without temporary dirt scaffolding.
 */
@Mixin(FenceBlock.class)
public abstract class BetaFencePlaceFixMixin {
    @Inject(method = "canPlaceAt", at = @At("HEAD"), cancellable = true)
    private void betapt$allowDirectFencePlacement(World world, int x, int y, int z, CallbackInfoReturnable<Boolean> cir) {
        if (world != null && y >= 1 && y < 127) {
            cir.setReturnValue(true);
        }
    }
}
