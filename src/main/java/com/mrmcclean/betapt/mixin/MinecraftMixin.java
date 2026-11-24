package com.mrmcclean.betapt.mixin;

import com.mrmcclean.betapt.gl.GlProbe;
import com.mrmcclean.betapt.test.AutoTest;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Hooks Minecraft.init() right after Display.create() has made the OpenGL context.
 *
 * We target the first line after window creation (the getRunDirectory() call)
 * rather than Display.create() itself, because init() calls Display.create() twice
 * (once normally, once in a retry path) and we only want to run once.
 */
@Mixin(Minecraft.class)
public class MinecraftMixin {
    @Inject(method = "init", at = @At("HEAD"))
    private void betapt$beforeWindowSetup(CallbackInfo ci) {
        if (com.mrmcclean.betapt.config.BetaPTConfig.borderless) {
            com.mrmcclean.betapt.render.Borderless.apply(((Minecraft) (Object) this).canvas);
        }
    }

    @Inject(
            method = "init",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;getRunDirectory()Ljava/io/File;")
    )
    private void betapt$afterDisplayCreate(CallbackInfo ci) {
        GlProbe.probe();
    }

    @Inject(method = "tick", at = @At("HEAD"))
    private void betapt$tick(CallbackInfo ci) {
        AutoTest.onTick((Minecraft) (Object) this);
        com.mrmcclean.betapt.test.ModTest.onTick((Minecraft) (Object) this);
    }

    /** A test runs behind other windows: Beta would open the game menu (pause) once it loses focus, and the test stops there. */
    @Inject(method = "pauseGame", at = @At("HEAD"), cancellable = true)
    private void betapt$noPauseInTests(CallbackInfo ci) {
        if (AutoTest.running() || com.mrmcclean.betapt.test.ModTest.running()) ci.cancel();
    }

    @Inject(method = "tick", at = @At("RETURN"))
    private void betapt$afterTick(CallbackInfo ci) {
        AutoTest.afterTick((Minecraft) (Object) this);
        com.mrmcclean.betapt.test.ModTest.afterTick((Minecraft) (Object) this);
    }

    /** Frame Generation: the finished frame goes out through Vulkan too, just before the window swaps (VkBridge.presentFrame). */
    @Inject(method = "run", at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/Display;update()V"))
    private void betapt$present(CallbackInfo ci) {
        com.mrmcclean.betapt.render.VkBridge.presentFrame((Minecraft) (Object) this);
    }
    /** The frame's lighting updates: a few milliseconds' worth, not up to 500 big ones (ClientLighting). */
    @Redirect(method = "run", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;doLightingUpdates()Z"))
    private boolean betapt$lighting(net.minecraft.world.World world) {
        return com.mrmcclean.betapt.render.ClientLighting.run(world);
    }
}
