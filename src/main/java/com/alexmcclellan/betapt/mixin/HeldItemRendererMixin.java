package com.alexmcclellan.betapt.mixin;

import com.alexmcclellan.betapt.render.PathTracer;
import net.minecraft.client.render.item.HeldItemRenderer;
import net.minecraft.world.World;
import org.lwjgl.opengl.GL11;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Beta still draws your first-person hand and held item (sharp, and never poking into walls),
 * but with the path tracer on, their brightness and colour come from the traced light where the
 * hand is (PathTracer.handLight): dark in shadow, warm next to lava, bright with a torch in hand.
 */
@Mixin(HeldItemRenderer.class)
public abstract class HeldItemRendererMixin {
    @org.spongepowered.asm.mixin.Shadow private net.minecraft.client.Minecraft minecraft;

    // Hand traced: while its boxes are being recorded, the held item is handed over as a box instead of drawn
    @org.spongepowered.asm.mixin.injection.Inject(method = "renderItem", at = @At("HEAD"), cancellable = true)
    private void betapt$item(net.minecraft.entity.LivingEntity entity, net.minecraft.item.ItemStack stack,
                             org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        if (!com.alexmcclellan.betapt.render.EntityCapture.capturingHand) return;
        com.alexmcclellan.betapt.render.EntityCapture.captureHeldItem(stack, this.minecraft);
        ci.cancel();
    }

    private static boolean traced() {
        PathTracer pt = PathTracer.INSTANCE;
        return pt.active() && pt.pathView() && pt.handLightValid;
    }

    // Beta's own light level at your feet: replaced by 1, the traced colour is applied below instead
    @Redirect(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;method_1782(III)F"))
    private float betapt$brightness(World world, int x, int y, int z) {
        return traced() || com.alexmcclellan.betapt.render.EntityCapture.active ? 1f : world.method_1782(x, y, z);
    }

    @Redirect(method = "render", at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL11;glColor4f(FFFF)V", remap = false))
    private void betapt$colour(float r, float g, float b, float a) {
        if (traced() && !com.alexmcclellan.betapt.render.EntityCapture.active) {
            float[] l = PathTracer.INSTANCE.handLight;
            GL11.glColor4f(r * l[0], g * l[1], b * l[2], a);
        } else GL11.glColor4f(r, g, b, a);
    }
}
