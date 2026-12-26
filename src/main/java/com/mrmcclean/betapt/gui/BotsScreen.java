package com.mrmcclean.betapt.gui;

import com.mrmcclean.betapt.bots.ActiveBots;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;

/**
 * Options > Video Settings > Bots...: the bot list on Tab, and what bots put into a hut or house they build. Saved
 * straight away (config/classicbots.properties).
 */
public class BotsScreen extends Screen {
    private final Screen parent;

    public BotsScreen(Screen parent) { this.parent = parent; }

    private static final int COUNT = 16;
    private UiLayout layout;

    @Override
    @SuppressWarnings("unchecked")
    public void init() {
        int rows = (COUNT + 1) / 2 + 1;
        UiLayout l = this.layout = new UiLayout(this.width, this.height, rows, true, false);
        int bh = l.btnH;
        this.buttons.clear();
        for (int id = 1; id <= COUNT; id++) {
            int col = (id - 1) % 2;
            int row = (id - 1) / 2;
            this.buttons.add(new PtButton(id, l.colX(col, 2), l.rowY(row), l.colW(col, 2), bh, text(id)));
        }
        int dw = l.centerW(200);
        this.buttons.add(new PtButton(200, l.centerX(dw), l.rowY(rows - 1), dw, bh, "Done"));
    }

    private static String onOff(boolean b) { return b ? "ON" : "OFF"; }

    private static String pvpLabel() {
        String m = ActiveBots.text("pvpMode");
        return "bots".equals(m) ? "Bot vs Bot" : "all".equals(m) ? "All (FFA)" : "OFF";
    }

    private static String text(int id) {
        return switch (id) {
            case 1 -> "Bot list (Tab): " + onOff(ActiveBots.flag("tabList"));
            case 2 -> "Doors in houses: " + onOff(ActiveBots.flag("houseDoor"));
            case 3 -> "Torches: " + onOff(ActiveBots.flag("houseTorches"));
            case 4 -> "Chests: " + onOff(ActiveBots.flag("houseChest"));
            case 5 -> "Furnaces: " + onOff(ActiveBots.flag("houseFurnace"));
            case 6 -> "Beds: " + onOff(ActiveBots.flag("houseBed"));
            case 7 -> "Bot towns: " + onOff(ActiveBots.flag("towns"));
            case 8 -> "Machine help: " + onOff(ActiveBots.flag("machineDoctor"));
            case 9 -> "Voice chat (V): " + onOff(ActiveBots.flag("voiceChat"));
            case 10 -> "Progression guide: " + onOff(ActiveBots.flag("progressionGuide"));
            case 11 -> "Names over bots: " + onOff(ActiveBots.flag("nametags"));
            case 12 -> "Bots (all of it): " + onOff(ActiveBots.flag("enabled"));
            case 13 -> "Bot chat: " + ActiveBots.text("botChat");
            case 14 -> "Player invulnerable: " + onOff(ActiveBots.flag("invulnerable"));
            case 15 -> "Bot timber: " + onOff(ActiveBots.flag("timber"));
            case 16 -> "PvP: " + pvpLabel();
            default -> "";
        };
    }

    @Override
    protected void buttonClicked(ButtonWidget b) {
        switch (b.id) {
            case 1 -> ActiveBots.toggle("tabList");
            case 2 -> ActiveBots.toggle("houseDoor");
            case 3 -> ActiveBots.toggle("houseTorches");
            case 4 -> ActiveBots.toggle("houseChest");
            case 5 -> ActiveBots.toggle("houseFurnace");
            case 6 -> ActiveBots.toggle("houseBed");
            case 7 -> ActiveBots.toggle("towns");
            case 8 -> ActiveBots.toggle("machineDoctor");
            case 9 -> ActiveBots.toggle("voiceChat");
            case 10 -> ActiveBots.toggle("progressionGuide");
            case 11 -> ActiveBots.toggle("nametags");
            case 12 -> ActiveBots.toggle("enabled");
            case 14 -> ActiveBots.toggle("invulnerable");
            case 15 -> ActiveBots.toggle("timber");
            case 13 -> { String c = ActiveBots.text("botChat"); ActiveBots.setText("botChat", c.equals("all") ? "replies" : c.equals("replies") ? "off" : "all"); }
            case 16 -> { String m = ActiveBots.text("pvpMode"); ActiveBots.setText("pvpMode", "off".equals(m) ? "bots" : "bots".equals(m) ? "all" : "off"); }
            case 200 -> { this.minecraft.setScreen(this.parent); return; }
            default -> { return; }
        }
        b.text = text(b.id);
    }

    @Override
    public void render(int mouseX, int mouseY, float delta) {
        this.renderBackground();
        int rows = (COUNT + 1) / 2 + 1;
        UiLayout l = this.layout != null ? this.layout : new UiLayout(this.width, this.height, rows, true, false);
        int below = l.rowY(rows - 1) + l.btnH + 4;
        this.drawCenteredTextWithShadow(this.textRenderer, "Bots", this.width / 2, l.titleY, 0xFFFFFF);
        if (below + 8 <= this.height) this.drawCenteredTextWithShadow(this.textRenderer, "Doors to beds: what a bot puts into a house it builds. Tab: hold it to see your bots.", this.width / 2, below, 0xA0A0A0);
        if (below + 18 <= this.height) this.drawCenteredTextWithShadow(this.textRenderer, "Towns, the guide (\"what next?\") and invulnerable are on; furnace help and voice (hold V) are optional.", this.width / 2, below + 10, 0xA0A0A0);
        super.render(mouseX, mouseY, delta);
    }
}