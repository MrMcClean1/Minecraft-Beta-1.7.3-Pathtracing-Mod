package com.alexmcclellan.betapt.mixin.compat;

import com.alexmcclellan.betapt.render.HeldLight;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** StationAPI's first-person item renderer (it replaces Beta's): the same traced hand lighting as HeldItemRendererMixin.
 *  Names are the runtime (intermediary) ones because StationAPI isn't on the compile classpath. */
@Pseudo
@Mixin(targets = "net.modificationstation.stationapi.impl.client.arsenic.renderer.render.ArsenicOverlayRenderer", remap = false)
public abstract class ArsenicOverlayRendererMixin {
    @Redirect(method = "renderItem(F)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/class_18;method_1782(III)F"), require = 0, remap = false)
    private float betapt$brightness(World world, int x, int y, int z) {
        return HeldLight.brightness(world, x, y, z);
    }

    @Redirect(method = "renderItem(F)V", at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL11;glColor4f(FFFF)V"), require = 0, remap = false)
    private void betapt$colour(float r, float g, float b, float a) {
        HeldLight.colour(r, g, b, a);
    }
}
