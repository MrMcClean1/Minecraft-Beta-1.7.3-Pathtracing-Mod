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
        File dir = resolveResourcesDir(this.resourcesDirectory);
        if (dir != null && dir.isDirectory()) {
            this.loadFromDirectory(dir, "");
        }
        ci.cancel();
    }

    private static File resolveResourcesDir(File fallback) {
        String override = System.getProperty("pt.resourcesDir");
        if (override == null || override.trim().isEmpty()) override = System.getenv("MINECRAFT_RESOURCES_DIR");
        if (override != null && !override.trim().isEmpty()) {
            File custom = new File(override.trim());
            if (custom.isDirectory()) return custom;
        }
        return fallback;
    }
}
