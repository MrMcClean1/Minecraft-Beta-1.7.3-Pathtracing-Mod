package com.mrmcclean.betapt.mixin;

import com.mrmcclean.betapt.render.PathTracer;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Particles (smoke, splashes, block bits, bubbles...) take their brightness from the traced light
 * where they are instead of Beta's light level. Glowing ones (flame, lava, portal) have their own
 * brightness method and stay full bright, as in Beta.
 */
@Mixin(Entity.class)
public abstract class EntityLightMixin {
    @Inject(method = "getBrightnessAtEyes", at = @At("HEAD"), cancellable = true)
    private void betapt$particleLight(float tickDelta, CallbackInfoReturnable<Float> cir) {
        Entity e = (Entity) (Object) this;
        if ((Object) this instanceof net.minecraft.client.particle.Particle) {
            PathTracer pt = PathTracer.INSTANCE;
            if (pt.particleLightActive()) {
                float b = pt.lightAt(e.x, e.y, e.z);
                if (b >= 0) {
                    cir.setReturnValue(b);
                    return;
                }
            }
        }
        // B173-01: Prevent pitch-black entity brightness inside slabs, stairs, or chunk borders
        if (e.world != null) {
            int bx = (int) Math.floor(e.x);
            int by = Math.max(0, Math.min(127, (int) Math.floor(e.y + e.standingEyeHeight * 0.5)));
            int bz = (int) Math.floor(e.z);
            int id = e.world.getBlockId(bx, by, bz);
            if (id == 44 || id == 53 || id == 67) {
                float above = e.world.getNaturalBrightness(bx, Math.min(127, by + 1), bz, 0);
                if (above > 0.05f) cir.setReturnValue(above);
            }
        }
    }
}
