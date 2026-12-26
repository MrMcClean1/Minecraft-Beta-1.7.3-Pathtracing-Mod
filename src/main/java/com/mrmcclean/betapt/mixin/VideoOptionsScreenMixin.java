package com.mrmcclean.betapt.mixin;

import com.mrmcclean.betapt.gui.PathTracerOptionsScreen;
import com.mrmcclean.betapt.gui.PtButton;
import com.mrmcclean.betapt.gui.UiLayout;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.option.VideoOptionsScreen;
import net.minecraft.client.gui.widget.ButtonWidget;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Dynamically adds Path Tracer... and Bots... to Beta's Video Settings using responsive 2-column
 * placement between existing option buttons and Done (zero hardcoded coords or overlaps).
 */
@Mixin(VideoOptionsScreen.class)
public abstract class VideoOptionsScreenMixin extends Screen {
    private static final int BUTTON_ID = 301, BOTS_ID = 302;

    @Inject(method = "init", at = @At("TAIL"))
    @SuppressWarnings("unchecked")
    private void betapt$addButton(CallbackInfo ci) {
        int doneIdx = -1;
        int maxOptBottom = 0;
        for (int i = 0; i < this.buttons.size(); i++) {
            ButtonWidget b = (ButtonWidget) this.buttons.get(i);
            if (b.id == 200 || "Done".equals(b.text)) {
                doneIdx = i;
            } else {
                int bh = (b instanceof PtButton pb) ? pb.bh() : 20;
                if (b.y + bh > maxOptBottom) maxOptBottom = b.y + bh;
            }
        }
        UiLayout l = new UiLayout(this.width, this.height, 8, true, false);
        int doneY = doneIdx >= 0 ? ((ButtonWidget) this.buttons.get(doneIdx)).y : (this.height - 24);
        int rowY = maxOptBottom > 0 ? (maxOptBottom + 4) : (doneY - 24);
        int avail = Math.max(14, doneY - rowY - 4);
        int bh = Math.max(14, Math.min(20, avail));
        if (doneIdx >= 0 && rowY + bh + 2 > doneY) {
            int newDoneY = Math.min(this.height - bh - 2, rowY + bh + 4);
            ButtonWidget oldDone = (ButtonWidget) this.buttons.get(doneIdx);
            int dw = l.centerW(200);
            this.buttons.set(doneIdx, new PtButton(oldDone.id, l.centerX(dw), newDoneY, dw, bh, oldDone.text));
        } else if (doneIdx >= 0 && doneY - (rowY + bh) > 8) {
            // Center the new row cleanly in the gap between options and Done
            rowY = maxOptBottom + (doneY - maxOptBottom - bh) / 2;
        }
        this.buttons.add(new PtButton(BUTTON_ID, l.colX(0, 2), rowY, l.colW(0, 2), bh, "Path Tracer..."));
        this.buttons.add(new PtButton(BOTS_ID, l.colX(1, 2), rowY, l.colW(1, 2), bh, "Bots..."));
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
