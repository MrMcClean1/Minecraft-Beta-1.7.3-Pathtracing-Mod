package com.mrmcclean.betapt.bots.mixin;

import com.mrmcclean.betapt.bots.Bots;
import net.minecraft.entity.player.ClientPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Single player: Beta drops chat on the floor; show it and let the bots hear it (and /bot commands). */
@Mixin(ClientPlayerEntity.class)
public class BotChatClientMixin {
    @Inject(method = "sendChatMessage", at = @At("HEAD"))
    private void classicbots$chat(String message, CallbackInfo ci) {
        ClientPlayerEntity self = (ClientPlayerEntity) (Object) this;
        Bots.init();
        if (com.mrmcclean.betapt.bots.BotConfig.enabled && !message.trim().toLowerCase().startsWith("/bot")) Bots.broadcast(self.world, "<" + self.name + "> " + message);
        Bots.chat(self, message);
    }
}
