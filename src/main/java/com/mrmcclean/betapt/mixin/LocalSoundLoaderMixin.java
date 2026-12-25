package com.mrmcclean.betapt.mixin;

import net.minecraft.client.resource.ResourceDownloadThread;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.io.File;

/**
 * Audio Fix (Beta b1.7.3):
 * Loads all local sounds & music from .minecraft/resources/ immediately on boot instead of
 * stalling/failing against dead s3.amazonaws.com/MinecraftResources/.
 */
@Mixin(ResourceDownloadThread.class)
public abstract class LocalSoundLoaderMixin {
    @Shadow public File resourcesDirectory;
    @Shadow private void loadFromDirectory(File dir, String prefix) {}

    @Inject(method = "run", at = @At("HEAD"), cancellable = true)
    private void betapt$loadLocalResources(CallbackInfo ci) {
        if (this.resourcesDirectory != null && this.resourcesDirectory.isDirectory()) {
            this.loadFromDirectory(this.resourcesDirectory, "");
        }
        ci.cancel();
    }
}
