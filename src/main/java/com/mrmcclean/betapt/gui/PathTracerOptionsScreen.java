package com.mrmcclean.betapt.gui;

import com.mrmcclean.betapt.config.PtSettings;
import com.mrmcclean.betapt.render.PathTracer;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;

/**
 * Options > Video Settings > Path Tracer... : the mod's own settings page, styled like
 * Beta's. Changes apply immediately (watch the world behind the menu) and are saved to
 * .minecraft/config/betapt-settings.properties when you press Done.
 */
public class PathTracerOptionsScreen extends Screen {
    private final Screen parent;

    public PathTracerOptionsScreen(Screen parent) {
        this.parent = parent;
    }

    private UiLayout layout;

    @Override
    @SuppressWarnings("unchecked")
    public void init() {
        PathTracer pt = PathTracer.INSTANCE;
        boolean hasFooter = !PtSettings.otherDimensionsWithOwnSettings().isEmpty();
        UiLayout l = this.layout = new UiLayout(this.width, this.height, 9, true, hasFooter);
        int c0x = l.colX(0, 2), c0w = l.colW(0, 2);
        int c1x = l.colX(1, 2), c1w = l.colW(1, 2);
        int bh = l.btnH;
        this.buttons.clear();
        int dimW = l.centerW(220);
        ButtonWidget dimButton = new PtButton(19, l.centerX(dimW), l.rowY(0), dimW, bh, dimText());
        dimButton.active = PtSettings.inDimension() && this.minecraft.world != null;
        this.buttons.add(dimButton);
        this.buttons.add(new PtButton(1, c0x, l.rowY(1), c0w, bh, enabledText()));
        this.buttons.add(new PtButton(2, c1x, l.rowY(1), c1w, bh, denoiseText()));
        this.buttons.add(new PtSlider(3, c0x, l.rowY(2), c0w, bh, pt.realism, 20,
                v -> "Look: " + lookName(v), v -> pt.realism = v));
        this.buttons.add(new PtSlider(4, c1x, l.rowY(2), c1w, bh, (pt.brightness - 0.5f) / 1.5f, 30,
                v -> "Brightness: " + Math.round((0.5f + v * 1.5f) * 100) + "%", v -> pt.brightness = 0.5f + v * 1.5f));
        this.buttons.add(new PtSlider(6, c0x, l.rowY(3), c0w, bh, (pt.renderScale - 0.5f) / 0.5f, 10,
                v -> "Render scale: " + Math.round((0.5f + v * 0.5f) * 100) + "%", v -> pt.renderScale = 0.5f + v * 0.5f));
        this.buttons.add(new PtSlider(7, c1x, l.rowY(3), c1w, bh, pt.sharpen, 20,
                v -> "Sharpening: " + (v < 0.001f ? "OFF" : Math.round(v * 100) + "%"), v -> pt.sharpen = v));
        this.buttons.add(new PtButton(8, c0x, l.rowY(4), c0w, bh, mobText()));
        this.buttons.add(new PtButton(9, c1x, l.rowY(4), c1w, bh, upscalerText()));
        this.buttons.add(new PtSlider(10, c0x, l.rowY(5), c0w, bh, pt.cloudShadows, 20,
                v -> "Cloud shadows: " + (v < 0.001f ? "OFF" : Math.round(v * 100) + "%"), v -> pt.cloudShadows = v));
        this.buttons.add(new PtSlider(11, c1x, l.rowY(5), c1w, bh, distanceToSlider(pt.traceDistance), 15,
                v -> "Trace distance: " + distanceName(sliderToDistance(v)), v -> pt.traceDistance = sliderToDistance(v)));
        presetButton = new PtButton(12, c0x, l.rowY(6), c0w, bh, presetText());
        qualityButton = new PtButton(21, c1x, l.rowY(6), c1w, bh, qualityText());
        this.buttons.add(qualityButton);
        this.buttons.add(presetButton);
        this.buttons.add(new PtButton(5, l.colX(0, 4), l.rowY(7), l.colW(0, 4), bh, "Reset"));
        this.buttons.add(new PtButton(17, l.colX(1, 4), l.rowY(7), l.colW(1, 4), bh, bounceText()));
        this.buttons.add(new PtButton(18, l.colX(2, 4), l.rowY(7), l.colW(2, 4), bh, leavesText()));
        this.buttons.add(new PtButton(200, l.colX(3, 4), l.rowY(7), l.colW(3, 4), bh, "Done"));
        this.buttons.add(new PtButton(13, l.colX(0, 4), l.rowY(8), l.colW(0, 4), bh, heldText()));
        this.buttons.add(new PtButton(14, l.colX(1, 4), l.rowY(8), l.colW(1, 4), bh, handText()));
        this.buttons.add(new PtButton(16, l.colX(2, 4), l.rowY(8), l.colW(2, 4), bh, reflectText()));
        this.buttons.add(new PtButton(20, l.colX(3, 4), l.rowY(8), l.colW(3, 4), bh, "Effects..."));
    }

    private String dimName() { return this.minecraft.world == null ? "this dimension" : PtSettings.dimensionName(this.minecraft.world.dimension); }
    private String dimText() {
        if (!PtSettings.inDimension() || this.minecraft.world == null) return "Settings for: every dimension";
        return PtSettings.ownSettings() ? "Settings for: " + dimName() + " only" : "Settings for: every dimension";
    }
    private String leavesText() { return "Leaves: " + (PathTracer.INSTANCE.fastLeaves ? "Fast" : "Fancy"); }
    private String bounceText() { return "Bounces: " + PathTracer.INSTANCE.bounces; }
    private ButtonWidget qualityButton;
    private String qualityText() {
        if (com.mrmcclean.betapt.render.Quality.autoRunning()) return "Quality: Auto (testing...)";
        com.mrmcclean.betapt.render.Quality q = com.mrmcclean.betapt.render.Quality.of(PathTracer.INSTANCE);
        return "Quality: " + (q == null ? "Custom" : q.label);
    }
    private String handText() { return "Hand: " + (PathTracer.INSTANCE.handMode == PathTracer.HAND_TRACED ? "Traced" : "Beta"); }
    private String reflectText() {
        int r = PathTracer.INSTANCE.reflections;
        return "Reflect: " + (r == PathTracer.REFLECT_ALL ? "All" : r == PathTracer.REFLECT_WATER ? "Water" : "OFF");
    }

    private String heldText() {
        int h = PathTracer.INSTANCE.heldLights;
        return "Torch: " + (h == PathTracer.HELD_EVERYONE ? "All" : h == PathTracer.HELD_MINE ? "Yours" : "OFF");
    }

    private ButtonWidget presetButton;

    private String presetText() {
        PathTracer.Preset p = PathTracer.INSTANCE.preset();
        return "Style: " + (p == null ? "Custom" : p.label);
    }

    static int sliderToDistance(float v) {
        int i = Math.round(v * 15);
        return i == 0 ? 0 : i == 15 ? 248 : 32 + (i - 1) * 16;
    }
    static float distanceToSlider(int d) {
        if (d <= 0) return 0f;
        if (d >= 248) return 1f;
        return (1 + Math.round((d - 32) / 16f)) / 15f;
    }
    static String distanceName(int d) { return d == 0 ? "Auto" : d + " blocks"; }

    static String lookName(float v) {
        int p = Math.round(v * 100);
        if (p == 0) return "Beta";
        if (p == 100) return "Realistic";
        return p + "% realistic";
    }

    // Path tracer: RT hardware (Vulkan) -> OpenGL -> OFF (Beta's own renderer)
    private String enabledText() {
        PathTracer pt = PathTracer.INSTANCE;
        if (!pt.enabled) return "Path tracer: OFF";
        if (!pt.hardwareRt) return "Path tracer: OpenGL";
        return com.mrmcclean.betapt.render.VkBridge.failed() ? "Path tracer: RT (n/a, OpenGL)" : "Path tracer: RT hardware";
    }
    private String mobText() { return "Path-traced mobs: " + (PathTracer.INSTANCE.entityShadows ? "ON" : "OFF"); }
    private String upscalerText() {
        int u = PathTracer.INSTANCE.upscaler;
        return "Upscaler: " + (u == PathTracer.UPSCALER_DLSS ? "NVIDIA DLSS" : u == PathTracer.UPSCALER_FSR ? "AMD FSR 3.1" : u == PathTracer.UPSCALER_BASIC ? "Basic" : "OFF (native)");
    }
    private String denoiseText() {
        PathTracer pt = PathTracer.INSTANCE;
        return "Denoiser: " + (!pt.denoise ? "OFF" : pt.denoiserMode == PathTracer.DENOISER_ADVANCED ? "Advanced" : "Standard");
    }

    @Override
    protected void buttonClicked(ButtonWidget b) {
        PathTracer pt = PathTracer.INSTANCE;
        switch (b.id) {
            case 1 -> {
                if (pt.enabled && pt.hardwareRt) pt.hardwareRt = false;
                else if (pt.enabled) pt.enabled = false;
                else { pt.enabled = true; pt.hardwareRt = true; }
                b.text = enabledText();
            }
            case 2 -> { // Advanced -> Standard -> OFF
                if (!pt.denoise) { pt.denoise = true; pt.denoiserMode = PathTracer.DENOISER_ADVANCED; }
                else if (pt.denoiserMode == PathTracer.DENOISER_ADVANCED) pt.denoiserMode = PathTracer.DENOISER_STANDARD;
                else pt.denoise = false;
                b.text = denoiseText();
            }
            case 8 -> { pt.entityShadows = !pt.entityShadows; b.text = mobText(); }
            case 20 -> this.minecraft.setScreen(new EffectsScreen(this));
            case 17 -> { pt.bounces = pt.bounces % 3 + 1; // 1 -> 2 -> 3 (3: for a fast ray tracing card)
                b.text = bounceText(); }
            case 19 -> { // this dimension's own settings on (a copy of what's showing) or off (back to the shared ones)
                PtSettings.setOwnSettings(!PtSettings.ownSettings(), dimName());
                this.init();
            }
            case 18 -> { pt.fastLeaves = !pt.fastLeaves; b.text = leavesText(); }
            case 16 -> { pt.reflections = (pt.reflections + 2) % 3; b.text = reflectText(); } // All -> Water -> OFF
            case 21 -> { // Very Low -> Low -> Medium -> High -> Very High -> Auto -> Very Low; Custom goes to Medium
                com.mrmcclean.betapt.render.Quality q = com.mrmcclean.betapt.render.Quality.of(pt);
                com.mrmcclean.betapt.render.Quality[] all = com.mrmcclean.betapt.render.Quality.values();
                if (com.mrmcclean.betapt.render.Quality.autoRunning()) { com.mrmcclean.betapt.render.Quality.cancelAuto(); all[0].apply(pt); }
                else if (q == null) com.mrmcclean.betapt.render.Quality.MEDIUM.apply(pt);
                else if (q.ordinal() == all.length - 1) com.mrmcclean.betapt.render.Quality.startAuto(pt);
                else all[q.ordinal() + 1].apply(pt);
                this.init(); // the sliders move to the level's values
            }
            case 14 -> { pt.handMode = 1 - pt.handMode; b.text = handText(); }
            case 13 -> { pt.heldLights = (pt.heldLights + 2) % 3; b.text = heldText(); } // Everyone -> Yours -> OFF
            case 12 -> {
                PathTracer.Preset p = pt.preset();
                PathTracer.Preset[] all = PathTracer.Preset.values();
                pt.apply(p == null ? PathTracer.Preset.FAITHFUL : all[(p.ordinal() + 1) % all.length]);
                this.init(); // the sliders move to the preset's values
            }
            case 9 -> { int was = pt.upscaler; pt.upscaler = was == 0 ? 3 : was == 3 ? 1 : was == 1 ? 2 : 0; if (was == 3 || pt.upscaler == 3) com.mrmcclean.betapt.render.VkBridge.reopen(); b.text = upscalerText(); } // FSR -> DLSS -> Basic -> OFF
            case 5 -> {
                pt.realism = PathTracer.DEFAULT_REALISM;
                pt.brightness = 1f;
                pt.denoise = true;
                pt.renderScale = 1f;
                pt.sharpen = 0.5f;
                pt.entityShadows = true;
                pt.upscaler = PathTracer.UPSCALER_FSR;
                pt.cloudShadows = PathTracer.DEFAULT_CLOUD_SHADOWS;
                pt.traceDistance = 0;
                pt.fastLeaves = false;
                pt.hardwareRt = true;
                pt.heldLights = PathTracer.HELD_EVERYONE;
                pt.handMode = PathTracer.HAND_BETA;
                pt.particleLight = true;
                pt.denoiserMode = PathTracer.DENOISER_ADVANCED;
                pt.reflections = PathTracer.REFLECT_WATER;
                pt.bounces = 1;
                pt.setEffects(PathTracer.FX_WET | PathTracer.FX_GODRAYS);
                this.init(); // rebuild the widgets so they show the new values
            }
            case 200 -> {
                PtSettings.save();
                this.minecraft.setScreen(this.parent);
            }
            default -> {}
        }
    }

    @Override
    public void render(int mouseX, int mouseY, float delta) {
        this.renderBackground();
        java.util.List<String> others = PtSettings.otherDimensionsWithOwnSettings();
        UiLayout l = this.layout != null ? this.layout : new UiLayout(this.width, this.height, 9, true, !others.isEmpty());
        this.drawCenteredTextWithShadow(this.textRenderer, "Path Tracer Settings", this.width / 2, l.titleY, 0xFFFFFF);
        if (!others.isEmpty())
            this.drawCenteredTextWithShadow(this.textRenderer, "Own settings also in: " + String.join(", ", others),
                    this.width / 2, l.footerY, 0xA0A0A0);
        if (presetButton != null) presetButton.text = presetText(); // turns to "Custom" as soon as a slider moves
        if (qualityButton != null) qualityButton.text = qualityText();
        super.render(mouseX, mouseY, delta);
    }
}
