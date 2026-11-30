package com.mrmcclean.betapt.mixin;

import net.minecraft.block.entity.FurnaceBlockEntity;
import net.minecraft.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** How long an item burns in a furnace (InvControls: shift-click fuel into the fuel slot). */
@Mixin(FurnaceBlockEntity.class)
public interface FurnaceFuelInvoker {
    @Invoker("getFuelTime") int betapt$getFuelTime(ItemStack s);
}
