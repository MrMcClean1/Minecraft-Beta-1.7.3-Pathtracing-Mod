package com.mrmcclean.betapt.bots.mixin;

import com.mrmcclean.betapt.bots.BotTest;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public class BotTestTickMixin {
    @Inject(method = "tick", at = @At("TAIL"))
    private void classicbots$test(CallbackInfo ci) { if (BotTest.ON) BotTest.tick((Minecraft) (Object) this); }

    /** A test runs behind other windows: Beta would pause single player (the game menu) the moment it loses focus, and the bots stand still. */
    @Inject(method = "pauseGame", at = @At("HEAD"), cancellable = true)
    private void classicbots$noPause(CallbackInfo ci) { if (BotTest.ON) ci.cancel(); }
}
