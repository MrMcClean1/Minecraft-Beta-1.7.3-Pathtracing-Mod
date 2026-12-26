package com.mrmcclean.betapt.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.widget.ButtonWidget;
import org.lwjgl.opengl.GL11;

import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Beta b1.7.3 responsive slider widget supporting arbitrary width/height via 4-quadrant texture slicing.
 */
public class PtSlider extends ButtonWidget {
    public float value;           // 0..1
    private boolean dragging;
    private final float steps;    // snap to this many steps (0 = smooth)
    private final Function<Float, String> label;
    private final Consumer<Float> onChange;

    public PtSlider(int id, int x, int y, float value, float steps, Function<Float, String> label, Consumer<Float> onChange) {
        this(id, x, y, 150, 20, value, steps, label, onChange);
    }

    public PtSlider(int id, int x, int y, int width, int height, float value, float steps, Function<Float, String> label, Consumer<Float> onChange) {
        super(id, x, y, width, height, "");
        this.value = value;
        this.steps = steps;
        this.label = label;
        this.onChange = onChange;
        this.text = label.apply(value);
    }

    private void setFromMouse(int mouseX) {
        float v = (mouseX - (this.x + 4)) / (float) Math.max(1, this.width - 8);
        v = Math.max(0f, Math.min(1f, v));
        if (steps > 0) v = Math.round(v * steps) / steps;
        if (v != value) {
            value = v;
            onChange.accept(v);
        }
        this.text = label.apply(value);
    }

    @Override
    protected int getYImage(boolean hovered) { return 0; }

    @Override
    public void render(Minecraft mc, int mouseX, int mouseY) {
        if (!this.visible) return;
        if (dragging) setFromMouse(mouseX);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, mc.textureManager.getTextureId("/gui/gui.png"));
        GL11.glColor4f(1f, 1f, 1f, 1f);
        int wL = this.width / 2;
        int wR = this.width - wL;
        int hT = this.height / 2;
        int hB = this.height - hT;
        this.drawTexture(this.x, this.y, 0, 46, wL, hT);
        this.drawTexture(this.x + wL, this.y, 200 - wR, 46, wR, hT);
        this.drawTexture(this.x, this.y + hT, 0, 46 + 20 - hB, wL, hB);
        this.drawTexture(this.x + wL, this.y + hT, 200 - wR, 46 + 20 - hB, wR, hB);
        int knob = this.x + (int) (value * Math.max(0, this.width - 8));
        this.drawTexture(knob, this.y, 0, 66, 4, hT);
        this.drawTexture(knob + 4, this.y, 196, 66, 4, hT);
        this.drawTexture(knob, this.y + hT, 0, 66 + 20 - hB, 4, hB);
        this.drawTexture(knob + 4, this.y + hT, 196, 66 + 20 - hB, 4, hB);
        boolean hovered = mouseX >= this.x && mouseY >= this.y && mouseX < this.x + this.width && mouseY < this.y + this.height;
        int col = !this.active ? 0xFFA0A0A0 : (hovered ? 0xFFFFFFA0 : 0xFFE0E0E0);
        this.drawCenteredTextWithShadow(mc.textRenderer, this.text, this.x + this.width / 2, this.y + (this.height - 8) / 2, col);
    }

    @Override
    public boolean isMouseOver(Minecraft mc, int mouseX, int mouseY) {
        if (super.isMouseOver(mc, mouseX, mouseY)) {
            setFromMouse(mouseX);
            dragging = true;
            return true;
        }
        return false;
    }

    @Override
    public void mouseReleased(int mouseX, int mouseY) { dragging = false; }
}
