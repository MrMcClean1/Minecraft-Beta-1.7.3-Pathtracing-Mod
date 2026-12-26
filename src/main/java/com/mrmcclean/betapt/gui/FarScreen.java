package com.mrmcclean.betapt.gui;

import com.mrmcclean.betapt.render.FarTerrain;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;

/** Path Tracer > Effects > Far terrain...: its switches, saved straight away (config/betapt-far.properties). */
public class FarScreen extends Screen {
    private final Screen parent;

    public FarScreen(Screen parent) { this.parent = parent; }

    private UiLayout layout;

    @Override
    @SuppressWarnings("unchecked")
    public void init() {
        UiLayout l = this.layout = new UiLayout(this.width, this.height, 5, true, true);
        int bh = l.btnH;
        this.buttons.clear();
        for (int id = 1; id <= 8; id++) {
            int col = (id - 1) % 2;
            int row = (id - 1) / 2;
            this.buttons.add(new PtButton(id, l.colX(col, 2), l.rowY(row), l.colW(col, 2), bh, text(id)));
        }
        int dw = l.centerW(200);
        this.buttons.add(new PtButton(200, l.centerX(dw), l.rowY(4), dw, bh, "Done"));
    }

    private static String onOff(boolean b) { return b ? "ON" : "OFF"; }

    private static String text(int id) {
        return switch (id) {
            case 1 -> "Far terrain: " + onOff(FarTerrain.enabled);
            case 2 -> "Distance: " + FarTerrain.distance;
            case 3 -> "Haze: " + (FarTerrain.haze == 0 ? "Off" : FarTerrain.haze == 1 ? "Light" : "Normal");
            case 4 -> "Shape: " + (FarTerrain.blocky ? "Blocky" : "Smooth");
            case 5 -> "Texture: " + onOff(FarTerrain.texture);
            case 6 -> "Shadows: " + onOff(FarTerrain.shadows);
            case 7 -> "Water: " + (FarTerrain.water ? "Reflective" : "Flat");
            case 8 -> "Unvisited: " + (FarTerrain.generate ? "Generated" : "Hidden");
            default -> "";
        };
    }

    private static final String[] HELP = {
            "",
            "Land past the path tracer's range, drawn over the sky.",
            "Blocks out. 2000: 4x the land to make, 64 MB of video memory.",
            "Off and Light keep far land clear; Normal fades it into the fog.",
            "Blocky: flat block tops and walls. Smooth: slopes.",
            "Each block speckled a little, like its texture.",
            "Hills shade the land behind them from the sun.",
            "Reflective: far water shows the sky and the sun's glint.",
            "Generated: land not visited, from the seed (no trees).",
    };

    @Override
    protected void buttonClicked(ButtonWidget b) {
        switch (b.id) {
            case 1 -> FarTerrain.enabled = !FarTerrain.enabled;
            case 2 -> FarTerrain.distance = FarTerrain.distance >= 2000 ? 500 : FarTerrain.distance * 2;
            case 3 -> FarTerrain.haze = (FarTerrain.haze + 2) % 3; // Light -> Off -> Normal -> Light
            case 4 -> FarTerrain.blocky = !FarTerrain.blocky;
            case 5 -> FarTerrain.texture = !FarTerrain.texture;
            case 6 -> FarTerrain.shadows = !FarTerrain.shadows;
            case 7 -> FarTerrain.water = !FarTerrain.water;
            case 8 -> FarTerrain.generate = !FarTerrain.generate;
            case 200 -> { this.minecraft.setScreen(this.parent); return; }
            default -> { return; }
        }
        FarTerrain.save();
        b.text = text(b.id);
    }

    @Override
    public void render(int mouseX, int mouseY, float delta) {
        this.renderBackground();
        UiLayout l = this.layout != null ? this.layout : new UiLayout(this.width, this.height, 5, true, true);
        this.drawCenteredTextWithShadow(this.textRenderer, "Far Terrain", this.width / 2, l.titleY, 0xFFFFFF);
        int hovered = 0;
        for (Object o : this.buttons) {
            ButtonWidget w = (ButtonWidget) o;
            int bw = (w instanceof PtButton pb) ? pb.bw() : 150;
            int bh = (w instanceof PtButton pb) ? pb.bh() : 20;
            if (w.id >= 1 && w.id <= 8 && mouseX >= w.x && mouseY >= w.y && mouseX < w.x + bw && mouseY < w.y + bh) hovered = w.id;
        }
        this.drawCenteredTextWithShadow(this.textRenderer, hovered > 0 ? HELP[hovered] : "Now: " + FarTerrain.status, this.width / 2, l.footerY, 0xA0A0A0);
        super.render(mouseX, mouseY, delta);
    }
}
