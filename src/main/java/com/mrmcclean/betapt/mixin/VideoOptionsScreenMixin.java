package com.mrmcclean.betapt.mixin;

import com.mrmcclean.betapt.gui.PathTracerOptionsScreen;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.option.VideoOptionsScreen;
import net.minecraft.client.gui.widget.ButtonWidget;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Adds a "Path Tracer..." button to Beta's Video Settings, just above Done. */
@Mixin(VideoOptionsScreen.class)
public abstract class VideoOptionsScreenMixin extends Screen {
    private static final int BUTTON_ID = 301, BOTS_ID = 302;

    @Inject(method = "init", at = @At("TAIL"))
    @SuppressWarnings("unchecked")
    private void betapt$addButton(CallbackInfo ci) {
        // the tracer's settings and the bots' side by side, kept apart
        this.buttons.add(new ButtonWidget(BUTTON_ID, this.width / 2 - 155, this.height / 6 + 144, 150, 20, "Path Tracer..."));
        this.buttons.add(new ButtonWidget(BOTS_ID, this.width / 2 + 5, this.height / 6 + 144, 150, 20, "Bots..."));
    }

    @Inject(method = "buttonClicked", at = @At("HEAD"), cancellable = true)
    private void betapt$click(ButtonWidget button, CallbackInfo ci) {
        if (button.active && button.id == BUTTON_ID) {
            this.minecraft.setScreen(new PathTracerOptionsScreen(this));
            ci.cancel();
        } else if (button.active && button.id == BOTS_ID) {
            this.minecraft.setScreen(new com.mrmcclean.betapt.gui.BotsScreen(this));
            ci.cancel();
        }
    }
}
