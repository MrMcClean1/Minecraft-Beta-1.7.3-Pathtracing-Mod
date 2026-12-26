package com.mrmcclean.betapt.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.widget.ButtonWidget;
import org.lwjgl.opengl.GL11;

/**
 * Beta b1.7.3 responsive button widget: renders crisp 4-quadrant sliced textures at ANY width/height
 * (12..20px tall) with vertically centered labels so compact layouts never overlap.
 */
public class PtButton extends ButtonWidget {
    public PtButton(int id, int x, int y, String text) { super(id, x, y, text); }
    public PtButton(int id, int x, int y, int width, int height, String text) { super(id, x, y, width, height, text); }
    public int bw() { return this.width; }
    public int bh() { return this.height; }

    @Override
    public void render(Minecraft mc, int mouseX, int mouseY) {
        if (!this.visible) return;
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, mc.textureManager.getTextureId("/gui/gui.png"));
        GL11.glColor4f(1f, 1f, 1f, 1f);
        boolean hovered = mouseX >= this.x && mouseY >= this.y && mouseX < this.x + this.width && mouseY < this.y + this.height;
        int state = this.getYImage(hovered);
        int v = 46 + state * 20;
        int wL = this.width / 2;
        int wR = this.width - wL;
        int hT = this.height / 2;
        int hB = this.height - hT;
        this.drawTexture(this.x, this.y, 0, v, wL, hT);
        this.drawTexture(this.x + wL, this.y, 200 - wR, v, wR, hT);
        this.drawTexture(this.x, this.y + hT, 0, v + 20 - hB, wL, hB);
        this.drawTexture(this.x + wL, this.y + hT, 200 - wR, v + 20 - hB, wR, hB);
        this.renderBackground(mc, mouseX, mouseY);
        int col = !this.active ? 0xFFA0A0A0 : (hovered ? 0xFFFFFFA0 : 0xFFE0E0E0);
        this.drawCenteredTextWithShadow(mc.textRenderer, this.text, this.x + this.width / 2, this.y + (this.height - 8) / 2, col);
    }
}
