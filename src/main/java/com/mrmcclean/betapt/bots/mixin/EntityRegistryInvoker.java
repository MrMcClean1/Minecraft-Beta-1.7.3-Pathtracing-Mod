package com.mrmcclean.betapt.bots.mixin;

import net.minecraft.entity.EntityRegistry;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(EntityRegistry.class)
public interface EntityRegistryInvoker {
    @Invoker("register")
    static void classicbots$register(Class<?> c, String id, int rawId) { throw new AssertionError(); }
}
