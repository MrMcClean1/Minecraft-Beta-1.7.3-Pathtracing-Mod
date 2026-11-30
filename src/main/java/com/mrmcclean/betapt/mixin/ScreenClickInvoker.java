package com.mrmcclean.betapt.mixin;

import net.minecraft.client.gui.screen.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** A screen's own mouse click, for the inventory controls test (a click as the game gets it). */
@Mixin(Screen.class)
public interface ScreenClickInvoker {
    @Invoker("mouseClicked") void betapt$mouseClicked(int x, int y, int button);
}
