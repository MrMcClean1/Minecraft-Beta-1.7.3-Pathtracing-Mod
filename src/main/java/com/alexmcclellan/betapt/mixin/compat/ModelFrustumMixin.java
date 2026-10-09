package com.alexmcclellan.betapt.mixin.compat;

import com.alexmcclellan.betapt.render.EntityCapture;
import net.minecraft.client.model.ModelPart;
import net.minecraft.client.render.Tessellator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * BuildCraft's chute is model boxes plus one tapered piece (ModelFrustum) drawn straight from its quads, which
 * ModelPartMixin doesn't see. In the dry capture pass it's reported as a box over its outline, with its spot on
 * the texture; in the real pass it's skipped like the model boxes (the path tracer draws it).
 */
@Pseudo
@Mixin(targets = "net.danygames2014.buildcraft.client.render.block.ModelFrustum", remap = false)
public class ModelFrustumMixin {
    @Unique private int betapt$u, betapt$v, betapt$w1, betapt$d1, betapt$w2, betapt$d2;
    @Unique private static java.lang.reflect.Field[] betapt$pos;

    @Inject(method = "<init>", at = @At("TAIL"), remap = false, require = 0)
    private void betapt$remember(ModelPart parent, int u, int v, float x, float y, float z, int w1, int d1, int w2, int d2, int h, float s, CallbackInfo ci) {
        betapt$u = u; betapt$v = v; betapt$w1 = w1; betapt$d1 = d1; betapt$w2 = w2; betapt$d2 = d2; // one end w1 x d1, the other w2 x d2
    }

    @Inject(method = "render", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void betapt$capture(Tessellator t, float scale, CallbackInfo ci) {
        if (EntityCapture.suppressModels) { ci.cancel(); return; }
        if (!EntityCapture.active) return;
        try {
            if (betapt$pos == null) {
                Class<?> c = ((Object) this).getClass();
                betapt$pos = new java.lang.reflect.Field[]{c.getField("posX1"), c.getField("posY1"), c.getField("posZ1"), c.getField("posX2"), c.getField("posY2"), c.getField("posZ2")};
            }
            float[] p = new float[6];
            for (int i = 0; i < 6; i++) p[i] = betapt$pos[i].getFloat(this);
            float x0 = Math.min(p[0], p[3]), y0 = Math.min(p[1], p[4]), z0 = Math.min(p[2], p[5]);
            float x1 = Math.max(p[0], p[3]), y1 = Math.max(p[1], p[4]), z1 = Math.max(p[2], p[5]);
            // tapered: three slices stepping from one end's size to the other's, centred like the frustum
            float cx = (x0 + x1) / 2, cz = (z0 + z1) / 2;
            int n = betapt$w1 == betapt$w2 && betapt$d1 == betapt$d2 ? 1 : 3;
            for (int i = 0; i < n; i++) {
                float f = (i + 0.5f) / n, w = betapt$w1 + (betapt$w2 - betapt$w1) * f, d = betapt$d1 + (betapt$d2 - betapt$d1) * f;
                if (w <= 0 || d <= 0) { w = x1 - x0; d = z1 - z0; }
                float ya = y0 + (y1 - y0) * i / n, yb = y0 + (y1 - y0) * (i + 1) / n;
                EntityCapture.addPart(cx - w / 2, ya, cz - d / 2, cx + w / 2, yb, cz + d / 2, scale, 0, 0, 0, 0, 0, 0, betapt$u, betapt$v,
                        Math.round(w), Math.max(1, Math.round(yb - ya)), Math.round(d), false);
            }
        } catch (Throwable ignored) {}
    }
}
