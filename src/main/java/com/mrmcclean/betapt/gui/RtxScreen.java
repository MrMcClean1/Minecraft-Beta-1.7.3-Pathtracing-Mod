package com.mrmcclean.betapt.gui;

import com.mrmcclean.betapt.render.PathTracer;
import com.mrmcclean.betapt.render.VkBridge;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;

/**
 * Path Tracer > Effects > NVIDIA RTX...: extras an NVIDIA RTX card can use, all off unless switched on here. DLSS is
 * picked with the main page's Upscaler button. DLSS, SER and micromaps need the Vulkan tracer (Hardware RT: ON);
 * switching one restarts the Vulkan tracer. Saved with the main page's Done.
 */
public class RtxScreen extends Screen {
    private final Screen parent;

    public RtxScreen(Screen parent) { this.parent = parent; }

    private UiLayout layout;

    @Override
    @SuppressWarnings("unchecked")
    public void init() {
        UiLayout l = this.layout = new UiLayout(this.width, this.height, 7, true, false);
        int c0x = l.colX(0, 2), c0w = l.colW(0, 2);
        int c1x = l.colX(1, 2), c1w = l.colW(1, 2);
        int bh = l.btnH;
        this.buttons.clear();
        this.buttons.add(new PtButton(1, c0x, l.rowY(0), c0w, bh, text(1)));
        this.buttons.add(new PtButton(2, c1x, l.rowY(0), c1w, bh, text(2)));
        this.buttons.add(new PtButton(3, c0x, l.rowY(1), c0w, bh, text(3)));
        this.buttons.add(new PtButton(4, c1x, l.rowY(1), c1w, bh, text(4)));
        this.buttons.add(new PtButton(5, c0x, l.rowY(2), c0w, bh, text(5)));
        this.buttons.add(new PtButton(6, c1x, l.rowY(2), c1w, bh, text(6)));
        this.buttons.add(new PtButton(7, c0x, l.rowY(3), c0w, bh, text(7)));
        int dw = l.centerW(200);
        this.buttons.add(new PtButton(200, l.centerX(dw), l.rowY(6), dw, bh, "Done"));
    }

    private static String onOff(boolean b) { return b ? "ON" : "OFF"; }

    /** Dynamic Vibrance's steps: {intensity, saturation boost}; Medium is NVIDIA's default. */
    private static final float[][] DVC_LEVELS = {{0.25f, 0.1f}, {0.5f, 0.25f}, {0.8f, 0.5f}};
    private static final String[] DVC_NAMES = {"Low", "Medium", "High"};
    private static int dvcLevel(PathTracer pt) {
        int best = 0;
        for (int i = 1; i < DVC_LEVELS.length; i++) if (Math.abs(DVC_LEVELS[i][0] - pt.dvcIntensity) < Math.abs(DVC_LEVELS[best][0] - pt.dvcIntensity)) best = i;
        return best;
    }

    private static String text(int id) {
        PathTracer pt = PathTracer.INSTANCE;
        return switch (id) {
            case 1 -> "Upscaler DLSS: " + (pt.upscaler == PathTracer.UPSCALER_DLSS ? "ON" : "OFF");
            case 2 -> "Low latency: " + (pt.lowLatency == 2 ? "NVIDIA Reflex" : pt.lowLatency == 1 ? "ON" : "OFF");
            case 3 -> "Ray reordering (SER): " + onOff(pt.ser);
            case 4 -> "Opacity micromaps: " + onOff(pt.omm);
            case 5 -> "Ray Reconstruction: " + onOff(pt.rayReconstruction);
            case 6 -> "Dynamic Vibrance: " + (!pt.deepDvc ? "OFF" : DVC_NAMES[dvcLevel(pt)]);
            case 7 -> "Frame Generation: " + onOff(pt.frameGeneration);
            default -> "";
        };
    }

    private static final String[] HELP = {
            "",
            "DLSS upscales instead of FSR. Render scale picks the mode.",
            "ON: no frames wait in line (any GPU). Reflex: NVIDIA's.",
            "RTX 40/50: regroups rays by what they hit. Same picture.",
            "RTX 40/50: plants' see-through pixels skipped in hardware.",
            "With DLSS: NVIDIA's ray tracing denoiser replaces ours.",
            "RTX: AI colour vibrance on the finished picture.",
            "With DLSS: shown through Vulkan, for NVIDIA Frame Generation.",
    };

    @Override
    protected void buttonClicked(ButtonWidget b) {
        PathTracer pt = PathTracer.INSTANCE;
        switch (b.id) {
            case 1 -> { pt.upscaler = pt.upscaler == PathTracer.UPSCALER_DLSS ? PathTracer.UPSCALER_FSR : PathTracer.UPSCALER_DLSS; VkBridge.reopen(); }
            case 2 -> { pt.lowLatency = (pt.lowLatency + 1) % 3; VkBridge.reopen(); }
            case 3 -> { pt.ser = !pt.ser; VkBridge.reopen(); }
            case 4 -> { pt.omm = !pt.omm; VkBridge.reopen(); }
            case 5 -> { pt.rayReconstruction = !pt.rayReconstruction; VkBridge.reopen(); }
            case 7 -> { pt.frameGeneration = !pt.frameGeneration; VkBridge.reopen(); }
            case 6 -> { // OFF, Low, Medium, High, then OFF again
                int next = !pt.deepDvc ? 0 : dvcLevel(pt) + 1;
                boolean wasOn = pt.deepDvc;
                pt.deepDvc = next < DVC_LEVELS.length;
                if (pt.deepDvc) { pt.dvcIntensity = DVC_LEVELS[next][0]; pt.dvcSaturation = DVC_LEVELS[next][1]; }
                if (wasOn != pt.deepDvc) VkBridge.reopen();
            }
            case 200 -> { this.minecraft.setScreen(this.parent); return; }
            default -> { return; }
        }
        b.text = text(b.id);
    }

    @Override
    public void render(int mouseX, int mouseY, float delta) {
        this.renderBackground();
        UiLayout l = this.layout != null ? this.layout : new UiLayout(this.width, this.height, 7, true, false);
        this.drawCenteredTextWithShadow(this.textRenderer, "NVIDIA RTX", this.width / 2, l.titleY, 0xFFFFFF);
        int hovered = 0;
        for (Object o : this.buttons) {
            ButtonWidget w = (ButtonWidget) o;
            int bw = (w instanceof PtButton pb) ? pb.bw() : 150;
            int bh = (w instanceof PtButton pb) ? pb.bh() : 20;
            if (w.id >= 1 && w.id <= 7 && mouseX >= w.x && mouseY >= w.y && mouseX < w.x + bw && mouseY < w.y + bh) hovered = w.id;
        }
        String status = VkBridge.nvStatus.isEmpty() ? "Status shows once the Vulkan tracer runs (Hardware RT: ON)." : VkBridge.nvStatus;
        int infoTop = l.rowY(4);
        int maxInfoY = l.rowY(6) - 10;
        this.drawCenteredTextWithShadow(this.textRenderer, hovered > 0 ? HELP[hovered] : "", this.width / 2, infoTop, 0xA0A0A0);
        java.util.List<String> lines = new java.util.ArrayList<>();
        StringBuilder line = new StringBuilder();
        int maxChars = Math.max(20, (this.width - 20) / 6);
        for (String word : status.split(" ")) {
            if (line.length() > 0 && line.length() + 1 + word.length() > maxChars) { lines.add(line.toString()); line.setLength(0); }
            line.append(line.length() > 0 ? " " : "").append(word);
        }
        lines.add(line.toString());
        for (int i = 0; i < Math.min(3, lines.size()); i++) {
            int ly = infoTop + 12 + i * 10;
            if (ly <= maxInfoY) this.drawCenteredTextWithShadow(this.textRenderer, lines.get(i), this.width / 2, ly, 0x80FF80);
        }
        super.render(mouseX, mouseY, delta);
    }
}
