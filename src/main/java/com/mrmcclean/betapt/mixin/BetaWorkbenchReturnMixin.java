package com.mrmcclean.betapt.mixin;

import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.inventory.CraftingInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.CraftingScreenHandler;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Clean-room vanilla fix (B173-10):
 * Returns leftover 3x3 crafting-grid items into the player's inventory first on workbench close,
 * dropping only overflow items that don't fit (prevents wall-clip loss and SMP floor theft).
 */
@Mixin(CraftingScreenHandler.class)
public abstract class BetaWorkbenchReturnMixin {
    @Shadow public CraftingInventory input;
    @Shadow private World world;

    @Inject(method = "onClosed", at = @At("HEAD"), cancellable = true)
    private void betapt$returnCraftingGridToInventory(PlayerEntity player, CallbackInfo ci) {
        if (this.world == null || this.world.isRemote || player == null || this.input == null) return;
        for (int i = 0; i < 9; i++) {
            ItemStack stack = this.input.getStack(i);
            if (stack != null) {
                this.input.setStack(i, null);
                if (!player.inventory.addStack(stack) && stack.count > 0) {
                    player.dropItem(stack, false);
                }
            }
        }
        ci.cancel();
    }
}
