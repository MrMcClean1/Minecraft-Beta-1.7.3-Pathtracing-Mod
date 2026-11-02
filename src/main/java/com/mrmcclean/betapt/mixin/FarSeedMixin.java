package com.mrmcclean.betapt.mixin;

import com.mrmcclean.betapt.render.FarGen;
import net.minecraft.world.World;
import net.minecraft.world.biome.source.BiomeSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** A biome source made for the far terrain takes its seed from FarGen (a server's seed isn't in the client's world). */
@Mixin(BiomeSource.class)
public abstract class FarSeedMixin {
    @Redirect(method = "<init>(Lnet/minecraft/world/World;)V", require = 0, at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;getSeed()J"))
    private long betapt$farSeed(World world) {
        Long s = FarGen.SEED.get();
        return s != null ? s : world.getSeed();
    }
}
