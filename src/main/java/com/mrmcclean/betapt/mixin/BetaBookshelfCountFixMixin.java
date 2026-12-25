package com.mrmcclean.betapt.mixin;

import net.minecraft.block.BookshelfBlock;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Random;

/**
 * Clean-room vanilla fix (B173-03): Ensures BookshelfBlock's own override returns 3 books.
 */
@Mixin(BookshelfBlock.class)
public abstract class BetaBookshelfCountFixMixin {
    @Inject(method = "getDroppedItemCount", at = @At("HEAD"), cancellable = true)
    private void betapt$bookshelfThreeBooks(Random random, CallbackInfoReturnable<Integer> cir) {
        cir.setReturnValue(3);
    }
}
