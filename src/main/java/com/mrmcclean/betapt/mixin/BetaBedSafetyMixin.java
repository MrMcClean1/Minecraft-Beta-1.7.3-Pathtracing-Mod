package com.mrmcclean.betapt.mixin;

import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.world.NaturalSpawner;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

/**
 * Clean-room vanilla fix (B173-06):
 * Fixes Beta 1.7.3's bed "nightmare" monster spawn inside well-lit enclosed houses
 * (where beds touching an exterior wall or double-door falsely spawned mobs on the player).
 */
@Mixin(NaturalSpawner.class)
public abstract class BetaBedSafetyMixin {
    @Inject(method = "spawnMonstersAndWakePlayers", at = @At("HEAD"), cancellable = true)
    private static void betapt$respectLitEnclosedBeds(World world, List players, CallbackInfoReturnable<Boolean> cir) {
        if (world == null || players == null || players.isEmpty()) return;
        boolean anyExposed = false;
        for (Object obj : players) {
            if (!(obj instanceof PlayerEntity)) continue;
            PlayerEntity p = (PlayerEntity) obj;
            int bx = (int) Math.floor(p.x);
            int by = Math.max(1, Math.min(125, (int) Math.floor(p.y)));
            int bz = (int) Math.floor(p.z);
            int light = world.getLightLevel(bx, by + 1, bz);
            boolean hasRoof = false;
            for (int dy = 1; dy <= 10 && (by + dy) < 127; dy++) {
                if (world.getBlockId(bx, by + dy, bz) != 0) {
                    hasRoof = true;
                    break;
                }
            }
            if (light < 7 || !hasRoof) {
                anyExposed = true;
                break;
            }
        }
        if (!anyExposed) {
            cir.setReturnValue(false);
        }
    }
}
