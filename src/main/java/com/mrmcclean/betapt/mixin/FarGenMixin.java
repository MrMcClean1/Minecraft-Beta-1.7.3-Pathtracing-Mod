package com.mrmcclean.betapt.mixin;

import com.mrmcclean.betapt.render.FarGen;
import net.minecraft.world.World;
import net.minecraft.world.biome.source.BiomeSource;
import net.minecraft.world.gen.chunk.OverworldChunkGenerator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** The far terrain's own generator (FarGen) uses its own biome source, not the world's (the game is using that one). */
@Mixin(OverworldChunkGenerator.class)
public abstract class FarGenMixin {
    @Redirect(method = "*", require = 0, at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;method_1781()Lnet/minecraft/world/biome/source/BiomeSource;"))
    private BiomeSource betapt$farBiomes(World world) {
        BiomeSource b = FarGen.BIOMES.get();
        return b != null ? b : world.method_1781();
    }
}
