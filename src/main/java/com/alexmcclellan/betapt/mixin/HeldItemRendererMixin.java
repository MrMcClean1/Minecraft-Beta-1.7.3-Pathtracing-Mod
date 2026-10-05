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
    private static boolean traced() {
        PathTracer pt = PathTracer.INSTANCE;
        return pt.active() && pt.pathView() && pt.handLightValid;
    }

    // Beta's own light level at your feet: replaced by 1, the traced colour is applied below instead
    @Redirect(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;method_1782(III)F"))
    private float betapt$brightness(World world, int x, int y, int z) {
        return traced() ? 1f : world.method_1782(x, y, z);
    }

    @Redirect(method = "render", at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL11;glColor4f(FFFF)V", remap = false))
    private void betapt$colour(float r, float g, float b, float a) {
        if (traced()) {
            float[] l = PathTracer.INSTANCE.handLight;
            GL11.glColor4f(r * l[0], g * l[1], b * l[2], a);
        } else GL11.glColor4f(r, g, b, a);
    }
}
