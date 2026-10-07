package com.alexmcclellan.betapt.mixin;

import net.minecraft.client.render.Tessellator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Lets BlockCapture throw away what it rendered instead of drawing it. */
@Mixin(Tessellator.class)
public interface TessellatorAccessor {
    @Accessor("drawing") boolean betapt$isDrawing();
    @Accessor("drawing") void betapt$setDrawing(boolean value);
    @Invoker("reset") void betapt$reset();
    @Accessor("buffer") int[] betapt$buffer();
    @Accessor("vertexCount") int betapt$vertexCount();
    @Accessor("xOffset") double betapt$xOffset();
    @Accessor("yOffset") double betapt$yOffset();
    @Accessor("zOffset") double betapt$zOffset();
}
