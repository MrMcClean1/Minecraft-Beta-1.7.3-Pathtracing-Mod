package com.mrmcclean.betapt.mixin;

import net.minecraft.block.Block;
import net.minecraft.item.AxeItem;
import net.minecraft.item.ItemStack;
import net.minecraft.item.PickaxeItem;
import net.minecraft.item.ToolItem;
import net.minecraft.item.ToolMaterial;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Clean-room vanilla fix (B173-02):
 * Expands Beta 1.7.3 Pickaxe and Axe effectiveness to crafted stone/metal/wood blocks
 * (furnaces, stairs, bricks, redstone ore, spawners, dispensers, rails, iron doors;
 * workbenches, chests, bookshelves, doors, ladders, signs, fences, jukeboxes, note blocks).
 * Strictly leaves all Redstone / BUD / QC / piston / repeater logic 100% untouched.
 */
@Mixin(ToolItem.class)
public abstract class BetaToolFixMixin {
    @Shadow private float miningSpeed;
    @Shadow protected ToolMaterial toolMaterial;

    @Inject(method = "getMiningSpeedMultiplier", at = @At("HEAD"), cancellable = true)
    private void betapt$fixToolEffectiveness(ItemStack stack, Block block, CallbackInfoReturnable<Float> cir) {
        if (block == null) return;
        int id = block.id;
        Object self = this;
        if (self instanceof PickaxeItem) {
            if (id == 23 || id == 27 || id == 28 || id == 45 || id == 52 || id == 61 || id == 62
                    || id == 66 || id == 67 || id == 71 || id == 73 || id == 74) {
                cir.setReturnValue(this.miningSpeed);
            } else if (id == 49 && this.toolMaterial != null && this.toolMaterial.getMiningLevel() >= 3) {
                cir.setReturnValue(this.miningSpeed);
            }
        } else if (self instanceof AxeItem) {
            if (id == 25 || id == 47 || id == 53 || id == 54 || id == 58 || id == 63
                    || id == 64 || id == 65 || id == 68 || id == 84 || id == 85) {
                cir.setReturnValue(this.miningSpeed);
            }
        }
    }
}
