package com.mrmcclean.betapt.mixin;

import net.minecraft.inventory.Inventory;
import net.minecraft.screen.slot.Slot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** A slot's inventory and its index there (InventoryControlsMixin). */
@Mixin(Slot.class)
public interface SlotInvAccessor {
    @Accessor("inventory") Inventory betapt$inventory();
    @Accessor("index") int betapt$index();
}
