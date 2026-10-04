package com.alexmcclellan.betapt.mixin;

import net.minecraft.entity.mob.CreeperEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Lets the autotest hold a creeper part-way through its fuse, so its white flash can be photographed. */
@Mixin(CreeperEntity.class)
public interface CreeperAccessor {
    @Accessor("fuseTime")
    void betapt$setFuseTime(int value);

    @Accessor("lastFuseTime")
    void betapt$setLastFuseTime(int value);
}
