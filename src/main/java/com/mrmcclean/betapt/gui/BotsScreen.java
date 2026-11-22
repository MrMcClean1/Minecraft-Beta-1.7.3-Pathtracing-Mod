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

    @Override
    @SuppressWarnings("unchecked")
    public void init() {
        int left = this.width / 2 - 155, right = this.width / 2 + 5, top = this.height / 6;
        this.buttons.clear();
        this.buttons.add(new ButtonWidget(1, left, top, 150, 20, text(1)));
        this.buttons.add(new ButtonWidget(2, right, top, 150, 20, text(2)));
        this.buttons.add(new ButtonWidget(3, left, top + 24, 150, 20, text(3)));
        this.buttons.add(new ButtonWidget(4, right, top + 24, 150, 20, text(4)));
        this.buttons.add(new ButtonWidget(5, left, top + 48, 150, 20, text(5)));
        this.buttons.add(new ButtonWidget(6, right, top + 48, 150, 20, text(6)));
        // optional features, off until switched on here (or with /bot town|doctor|voice on)
        this.buttons.add(new ButtonWidget(7, left, top + 96, 150, 20, text(7)));
        this.buttons.add(new ButtonWidget(8, right, top + 96, 150, 20, text(8)));
        this.buttons.add(new ButtonWidget(9, left, top + 120, 150, 20, text(9)));
        this.buttons.add(new ButtonWidget(10, right, top + 120, 150, 20, text(10)));
        this.buttons.add(new ButtonWidget(11, left, top + 144, 150, 20, text(11)));
        this.buttons.add(new ButtonWidget(12, right, top + 144, 150, 20, text(12)));
        this.buttons.add(new ButtonWidget(13, left, top + 168, 150, 20, text(13)));
        this.buttons.add(new ButtonWidget(200, this.width / 2 - 100, top + 196, 200, 20, "Done"));
    }

    private static String onOff(boolean b) { return b ? "ON" : "OFF"; }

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
            case 13 -> { String c = ActiveBots.text("botChat"); ActiveBots.setText("botChat", c.equals("all") ? "replies" : c.equals("replies") ? "off" : "all"); }
            case 200 -> { this.minecraft.setScreen(this.parent); return; }
            default -> { return; }
        }
        b.text = text(b.id);
    }

    @Override
    public void render(int mouseX, int mouseY, float delta) {
        this.renderBackground();
        int top = this.height / 6;
        if (top - 20 >= 2) this.drawCenteredTextWithShadow(this.textRenderer, "Bots", this.width / 2, top - 20, 0xFFFFFF);
        this.drawCenteredTextWithShadow(this.textRenderer, "What a bot puts into a hut or house it builds. Tab: hold it to see your bots.", this.width / 2, top + 76, 0xA0A0A0);
        this.drawCenteredTextWithShadow(this.textRenderer, "Towns (/bot town start) and the guide (\"what next?\") are on; furnace help and voice (hold V) are optional.", this.width / 2, top + 84, 0xA0A0A0);
        super.render(mouseX, mouseY, delta);
    }
}