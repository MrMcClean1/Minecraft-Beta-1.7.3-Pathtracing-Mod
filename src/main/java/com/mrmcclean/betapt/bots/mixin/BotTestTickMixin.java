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
    private void classicbots$test(CallbackInfo ci) {
        Minecraft mc = (Minecraft) (Object) this;
        if (BotTest.ON) BotTest.tick(mc);
        if (com.mrmcclean.betapt.inv.InvTest.ON) com.mrmcclean.betapt.inv.InvTest.tick(mc);
        com.mrmcclean.betapt.bots.VoiceChat.tick(mc.world != null && mc.currentScreen == null, mc.player, net.fabricmc.loader.api.FabricLoader.getInstance().getGameDir().toFile()); // optional voice chat
        // the chat key in single player: Beta only opens chat in multiplayer (what's typed is shown, and the bots hear it)
        boolean down = mc.world != null && !mc.world.isRemote && mc.currentScreen == null && org.lwjgl.input.Keyboard.isKeyDown(mc.options.chatKey.code);
        if (down && !classicbots$chatDown) mc.setScreen(new net.minecraft.client.gui.screen.ChatScreen());
        classicbots$chatDown = down;
    }

    private boolean classicbots$chatDown;

    /** A test runs behind other windows: Beta would pause single player (the game menu) the moment it loses focus, and the bots stand still. */
    @Inject(method = "pauseGame", at = @At("HEAD"), cancellable = true)
    private void classicbots$noPause(CallbackInfo ci) { if (BotTest.ON || com.mrmcclean.betapt.inv.InvTest.ON) ci.cancel(); }
}
