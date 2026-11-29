package com.mrmcclean.betapt.bots.mixin;

import com.mrmcclean.betapt.bots.BotKeep;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Set;

/** Keeps the bots' chunks loaded and ticking (BotKeep). */
@Mixin(World.class)
public abstract class BotKeepMixin {
    @Shadow private Set activeChunks;

    @Inject(method = "tick()V", at = @At("TAIL"))
    private void classicbots$keep(CallbackInfo ci) {
        BotKeep.tick((World) (Object) this);
    }

    @Inject(method = "manageChunkUpdatesAndEvents", at = @At(value = "FIELD", target = "Lnet/minecraft/world/World;ambientSoundCounter:I", ordinal = 0))
    private void classicbots$active(CallbackInfo ci) {
        BotKeep.addActive((World) (Object) this, activeChunks);
    }
}
