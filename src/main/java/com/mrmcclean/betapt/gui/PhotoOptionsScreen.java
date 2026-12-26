package com.mrmcclean.betapt.gui;

import com.mrmcclean.betapt.render.PhotoMode;
import com.mrmcclean.betapt.render.TimeLapse;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.screen.Screen;

/**
 * Path Tracer > Effects > Photo, time-lapse... : photo mode's switch and the settings its stills use, then the
 * time-lapse recorder's (its pictures use the same samples, lens and so on). Saved with the main page's Done (and when
 * photo mode closes).
 */
public class PhotoOptionsScreen extends Screen {
    private final Screen parent;
    static final int[] FRAME_STEPS = {24, 48, 72, 96, 120, 180, 240, 360, 480, 600};

    public PhotoOptionsScreen(Screen parent) { this.parent = parent; }

    private UiLayout layout;

    @Override
    @SuppressWarnings("unchecked")
    public void init() {
        TimeLapse.ensureLoaded();
        UiLayout l = this.layout = new UiLayout(this.width, this.height, 8, true, false);
        int c0x = l.colX(0, 2), c0w = l.colW(0, 2);
        int c1x = l.colX(1, 2), c1w = l.colW(1, 2);
        int bh = l.btnH;
        this.buttons.clear();
        this.buttons.add(new PtButton(1, c0x, l.rowY(0), c0w, bh, photoText()));
        this.buttons.add(PhotoScreen.samplesSlider(2, c1x, l.rowY(0), c1w, bh));
        this.buttons.add(PhotoScreen.apertureSlider(3, c0x, l.rowY(1), c0w, bh));
        this.buttons.add(PhotoScreen.sunSlider(4, c1x, l.rowY(1), c1w, bh));
        this.buttons.add(new PtButton(5, c0x, l.rowY(3), c0w, bh, timeLapseText()));
        int last = FRAME_STEPS.length - 1, step = 0;
        for (int i = 0; i < FRAME_STEPS.length; i++) if (Math.abs(FRAME_STEPS[i] - TimeLapse.frames) < Math.abs(FRAME_STEPS[step] - TimeLapse.frames)) step = i;
        this.buttons.add(new PtSlider(6, c1x, l.rowY(3), c1w, bh, step / (float) last, last,
                v -> "Pictures: " + FRAME_STEPS[Math.round(v * last)] + " (" + FRAME_STEPS[Math.round(v * last)] / Math.max(1, TimeLapse.fps) + " s)",
                v -> TimeLapse.frames = FRAME_STEPS[Math.round(v * last)]));
        this.buttons.add(new PtButton(7, c0x, l.rowY(4), c0w, bh, keysText()));
        this.buttons.add(new PtButton(8, c1x, l.rowY(4), c1w, bh, videoText()));
        int rw = l.centerW(200);
        ButtonWidget record = new PtButton(9, l.centerX(rw), l.rowY(5), rw, bh, "Record time-lapse");
        record.active = TimeLapse.enabled && TimeLapse.keys.size() >= 2 && this.minecraft.world != null;
        this.buttons.add(record);
        this.buttons.add(new PtButton(200, l.centerX(rw), l.rowY(7), rw, bh, "Done"));
    }

    private static String photoText() { return "Photo mode: " + (PhotoMode.enabled ? "ON" : "OFF"); }
    private static String timeLapseText() { return "Time-lapse: " + (TimeLapse.enabled ? "ON" : "OFF"); }
    private static String keysText() { return "Keyframes: " + TimeLapse.keys.size() + (TimeLapse.keys.isEmpty() ? "" : " (clear)"); }
    private static String videoText() { return "Video (ffmpeg): " + (TimeLapse.video ? "ON" : "OFF"); }

    @Override
    protected void buttonClicked(ButtonWidget b) {
        switch (b.id) {
            case 1 -> { PhotoMode.enabled = !PhotoMode.enabled; b.text = photoText(); }
            case 5 -> { TimeLapse.enabled = !TimeLapse.enabled; init(); }
            case 7 -> { TimeLapse.clearKeys(); init(); }
            case 8 -> { TimeLapse.video = !TimeLapse.video; b.text = videoText(); }
            case 9 -> { com.mrmcclean.betapt.config.PtSettings.save(); this.minecraft.setScreen(null); TimeLapse.start(this.minecraft); }
            case 200 -> this.minecraft.setScreen(parent);
            default -> { }
        }
    }

    @Override
    public void render(int mouseX, int mouseY, float delta) {
        this.renderBackground();
        UiLayout l = this.layout != null ? this.layout : new UiLayout(this.width, this.height, 8, true, false);
        this.drawCenteredTextWithShadow(this.textRenderer, "Photo and Time-lapse", this.width / 2, l.titleY, 0xFFFFFF);
        String key = org.lwjgl.input.Keyboard.getKeyName(com.mrmcclean.betapt.config.BetaPTKeys.PHOTO.code);
        this.drawCenteredTextWithShadow(this.textRenderer, "Photo key: " + key + ". Stills go to screenshots/, focused where the crosshair points.",
                this.width / 2, l.rowY(2) + Math.max(0, (l.btnH - 8) / 2), 0xA0A0A0);
        String kf = org.lwjgl.input.Keyboard.getKeyName(com.mrmcclean.betapt.config.BetaPTKeys.KEYFRAME.code);
        String tl = TimeLapse.status.isEmpty() ? "Keyframe key: " + kf + " (where you stand, where you look, the time of day)." : TimeLapse.status;
        this.drawCenteredTextWithShadow(this.textRenderer, tl, this.width / 2, l.rowY(6) + Math.max(0, (l.btnH - 8) / 2), 0xA0A0A0);
        super.render(mouseX, mouseY, delta);
    }
}
