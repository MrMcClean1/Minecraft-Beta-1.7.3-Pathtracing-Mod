package com.alexmcclellan.betapt.mixin;

import com.alexmcclellan.betapt.render.PathTracer;
import com.alexmcclellan.betapt.test.AutoTest;
import net.minecraft.client.Minecraft;
import net.minecraft.client.render.GameRenderer;
import org.lwjgl.input.Keyboard;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The core hook: swaps Beta's world rendering for the path tracer.
 *
 * renderFrame() first works out what the crosshair is pointing at (needed for mining
 * and placing blocks), then loops into the actual world drawing, starting with a
 * glViewport call. We let the crosshair logic run, then cancel at that glViewport,
 * so none of Beta's sky, terrain, entity or particle drawing happens.
 */
@Mixin(GameRenderer.class)
public class GameRendererMixin {
    @Shadow private Minecraft client;
    @Unique private static boolean betapt$toggleHeld;
    @Unique private static boolean betapt$cutawayHeld;
    @Unique private static boolean betapt$denoiseHeld;

    @Inject(
            method = "renderFrame",
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL11;glViewport(IIII)V", ordinal = 0),
            cancellable = true
    )
    private void betapt$replaceWorldRendering(float tickDelta, long time, CallbackInfo ci) {
        if (PathTracer.INSTANCE.active()) {
            PathTracer.INSTANCE.renderFrame(this.client, tickDelta);
            ci.cancel();
        }
    }

    @Inject(
            method = "onFrameUpdate",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/GameRenderer;renderFrame(FJ)V", shift = At.Shift.AFTER)
    )
    private void betapt$afterWorld(float tickDelta, CallbackInfo ci) {
        // F7 switches between the path tracer and vanilla rendering.
        boolean keysAllowed = this.client.currentScreen == null && !AutoTest.running();
        boolean down = keysAllowed && Keyboard.isKeyDown(Keyboard.KEY_F7);
        if (down && !betapt$toggleHeld) PathTracer.INSTANCE.enabled = !PathTracer.INSTANCE.enabled;
        betapt$toggleHeld = down;

        // F8 cycles the traced view and the two debug maps.
        boolean f8 = keysAllowed && Keyboard.isKeyDown(Keyboard.KEY_F8);
        if (f8 && !betapt$cutawayHeld) {
            PathTracer.View[] views = PathTracer.View.values();
            PathTracer.INSTANCE.view = views[(PathTracer.INSTANCE.view.ordinal() + 1) % views.length];
        }
        betapt$cutawayHeld = f8;

        // F9 turns the denoiser on and off (to compare with the raw grainy image).
        boolean f9 = keysAllowed && Keyboard.isKeyDown(Keyboard.KEY_F9);
        if (f9 && !betapt$denoiseHeld) PathTracer.INSTANCE.denoise = !PathTracer.INSTANCE.denoise;
        betapt$denoiseHeld = f9;

        AutoTest.afterWorld(this.client);
    }

    @Inject(method = "onFrameUpdate", at = @At("HEAD"))
    private void betapt$frameStart(float tickDelta, CallbackInfo ci) {
        PathTracer.INSTANCE.beginFrame(); // wait for the previous frame before the mouse is read
    }

    @Inject(method = "onFrameUpdate", at = @At("RETURN"))
    private void betapt$afterHud(float tickDelta, CallbackInfo ci) {
        AutoTest.afterHud(this.client);
        PathTracer.INSTANCE.endFrame();
    }
}
