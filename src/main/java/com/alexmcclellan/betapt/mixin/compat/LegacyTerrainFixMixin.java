package com.alexmcclellan.betapt.mixin.compat;

import com.alexmcclellan.betapt.BetaPT;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Modpack fix, not rendering: Twilight Forest loaded as empty sky with a few floating trees.
 *
 * A ModLoader generator makes its chunk around an empty block array and fills the array afterwards. Apron's
 * ShockAhPI layer keeps that array and copies it into StationAPI's chunk when the chunk's height map is first
 * worked out, but only on one of the two height-map methods. Twilight Forest calls the other one, so the
 * blocks were never copied. Copy them at the start of that one too (once; the array is then dropped).
 */
@Pseudo
@Mixin(targets = "net.modificationstation.stationapi.impl.world.chunk.FlattenedChunk", remap = false)
public abstract class LegacyTerrainFixMixin {
    private static java.lang.reflect.Field betapt$tiles;
    private static java.lang.reflect.Method betapt$fromLegacy;
    private static boolean betapt$looked, betapt$logged;

    @Inject(method = "method_873", at = @At("HEAD"), require = 0, remap = false)
    private void betapt$copyLegacyTiles(CallbackInfo ci) {
        betapt$find();
        if (betapt$tiles == null) return; // no ShockAhPI layer: nothing to do
        try {
            byte[] tiles = (byte[]) betapt$tiles.get(this);
            if (tiles == null) return;
            betapt$tiles.set(this, null);
            betapt$fromLegacy.invoke(this, (Object) tiles);
            if (!betapt$logged) {
                betapt$logged = true;
                int n = 0, got = 0;
                net.minecraft.world.chunk.Chunk c = (net.minecraft.world.chunk.Chunk) (Object) this;
                for (int i = 0; i < tiles.length; i++) if (tiles[i] != 0) { n++; if (c.getBlockId(i >> 11 & 15, i & 127, i >> 7 & 15) != 0) got++; }
                BetaPT.LOGGER.info("Copied a ModLoader generator's blocks into a StationAPI chunk (Twilight Forest terrain fix): {} blocks, {} readable", n, got);
            }
        } catch (Throwable t) {
            BetaPT.LOGGER.error("Twilight Forest terrain fix failed", t);
            betapt$tiles = null;
        }
    }

    /** After ShockAhPI has copied the blocks on the other height-map method, drop the array so it's never copied twice. */
    @Inject(method = "method_892", at = @At("TAIL"), require = 0, remap = false)
    private void betapt$dropLegacyTiles(CallbackInfo ci) {
        betapt$find();
        if (betapt$tiles == null) return;
        try { betapt$tiles.set(this, null); } catch (Throwable ignored) {}
    }

    private void betapt$find() {
        if (!betapt$looked) {
            betapt$looked = true;
            try {
                for (java.lang.reflect.Field f : Class.forName("net.modificationstation.stationapi.impl.world.chunk.FlattenedChunk").getDeclaredFields())
                    if (f.getType() == byte[].class && f.getName().contains("cachedTiles")) { f.setAccessible(true); betapt$tiles = f; }
                if (betapt$tiles != null) betapt$fromLegacy = betapt$tiles.getDeclaringClass().getMethod("fromLegacy", byte[].class);
            } catch (Throwable t) { betapt$tiles = null; }
        }
    }
}
