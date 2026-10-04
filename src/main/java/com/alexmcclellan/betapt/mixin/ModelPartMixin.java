package com.alexmcclellan.betapt.mixin;

import com.alexmcclellan.betapt.render.EntityCapture;
import net.minecraft.client.model.ModelPart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * M6: remembers each model box's size when it's built; reports the box to EntityCapture
 * when the dry capture pass draws it (with the current animation pose); and skips Beta's
 * own drawing of it in the real pass, because the path tracer draws it instead.
 */
@Mixin(ModelPart.class)
public class ModelPartMixin {
    @Shadow public float pivotX, pivotY, pivotZ, pitch, yaw, roll;
    @Shadow public boolean visible, hidden, mirror;
    @Shadow private int u, v;
    @Unique private float betapt$x0, betapt$y0, betapt$z0, betapt$x1, betapt$y1, betapt$z1;
    @Unique private int betapt$sx, betapt$sy, betapt$sz;
    @Unique private boolean betapt$hasBox;

    @Inject(method = "addCuboid(FFFIIIF)V", at = @At("HEAD"))
    private void betapt$rememberBox(float x, float y, float z, int sx, int sy, int sz, float dilation, CallbackInfo ci) {
        betapt$x0 = x - dilation; betapt$y0 = y - dilation; betapt$z0 = z - dilation;
        betapt$x1 = x + sx + dilation; betapt$y1 = y + sy + dilation; betapt$z1 = z + sz + dilation;
        betapt$sx = sx; betapt$sy = sy; betapt$sz = sz;
        betapt$hasBox = true;
    }

    @Inject(method = "render(F)V", at = @At("HEAD"), cancellable = true)
    private void betapt$capture(float scale, CallbackInfo ci) {
        if (EntityCapture.suppressModels && betapt$hasBox) { ci.cancel(); return; } // the path tracer draws it
        if (!EntityCapture.active || hidden || !visible || !betapt$hasBox) return;
        EntityCapture.addPart(betapt$x0, betapt$y0, betapt$z0, betapt$x1, betapt$y1, betapt$z1, scale,
                pivotX, pivotY, pivotZ, pitch, yaw, roll, u, v, betapt$sx, betapt$sy, betapt$sz, mirror);
    }
}
