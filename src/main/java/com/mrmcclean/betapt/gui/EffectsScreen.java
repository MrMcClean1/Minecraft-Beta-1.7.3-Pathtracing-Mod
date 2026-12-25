package com.mrmcclean.betapt.gui;

import com.mrmcclean.betapt.render.PathTracer;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;

/**
 * Path Tracer > Effects... : the optional effects, each its own switch. They belong to the same settings as the
 * main page (shared, or this dimension's own) and the presets set them too: Beta none, Faithful wet surfaces and
 * god rays, Realistic all six. Saved with the main page's Done.
 */
public class EffectsScreen extends Screen {
    private final Screen parent;

    public EffectsScreen(Screen parent) { this.parent = parent; }

    @Override
    @SuppressWarnings("unchecked")
    public void init() {
        boolean hasSmooth = findSmoothBetaJar() != null;
        boolean hasTropic = com.mrmcclean.betapt.render.StationCompat.TROPICRAFT_PRESENT;
        int extraRow = (hasSmooth || hasTropic) ? 24 : 0;
        int left = this.width / 2 - 155, right = this.width / 2 + 5;
        int top = Math.min(this.height / 6, Math.max(18, this.height - 208 - extraRow));
        this.buttons.clear();
        this.buttons.add(new ButtonWidget(1, left, top, 150, 20, text(1)));
        this.buttons.add(new ButtonWidget(2, right, top, 150, 20, text(2)));
        this.buttons.add(new ButtonWidget(3, left, top + 24, 150, 20, text(3)));
        this.buttons.add(new ButtonWidget(4, right, top + 24, 150, 20, text(4)));
        this.buttons.add(new ButtonWidget(5, left, top + 48, 150, 20, text(5)));
        this.buttons.add(new ButtonWidget(6, right, top + 48, 150, 20, text(6)));
        this.buttons.add(new ButtonWidget(8, left, top + 72, 150, 20, text(8)));
        this.buttons.add(new ButtonWidget(9, right, top + 72, 150, 20, text(9)));
        // cinematic shader mode and the test switch share this row
        this.buttons.add(new ButtonWidget(15, left, top + 96, 150, 20, text(15)));
        this.buttons.add(new ButtonWidget(7, right, top + 96, 150, 20, testText()));
        // particles and rain (moved here from the main page, which has the Quality button now)
        this.buttons.add(new ButtonWidget(10, left, top + 120, 150, 20, text(10)));
        this.buttons.add(new ButtonWidget(11, right, top + 120, 150, 20, text(11)));
        this.buttons.add(new ButtonWidget(13, left, top + 144, 150, 20, "Photo, time-lapse..."));
        this.buttons.add(new ButtonWidget(14, right, top + 144, 150, 20, machineText()));
        this.buttons.add(new ButtonWidget(12, right, top + 168, 150, 20, "NVIDIA RTX..."));
        if (hasSmooth && hasTropic) {
            this.buttons.add(new ButtonWidget(16, left, top + 168, 150, 20, smoothBetaText()));
            this.buttons.add(new ButtonWidget(17, left, top + 192, 150, 20, text(17)));
            this.buttons.add(new ButtonWidget(18, right, top + 192, 150, 20, invTweaksText()));
            this.buttons.add(new ButtonWidget(200, this.width / 2 - 100, top + 216, 200, 20, "Done"));
        } else if (hasSmooth) {
            this.buttons.add(new ButtonWidget(16, left, top + 168, 150, 20, smoothBetaText()));
            this.buttons.add(new ButtonWidget(18, left, top + 192, 150, 20, invTweaksText()));
            this.buttons.add(new ButtonWidget(200, right, top + 192, 150, 20, "Done"));
        } else if (hasTropic) {
            this.buttons.add(new ButtonWidget(17, left, top + 168, 150, 20, text(17)));
            this.buttons.add(new ButtonWidget(18, left, top + 192, 150, 20, invTweaksText()));
            this.buttons.add(new ButtonWidget(200, right, top + 192, 150, 20, "Done"));
        } else {
            this.buttons.add(new ButtonWidget(18, left, top + 168, 150, 20, invTweaksText()));
            this.buttons.add(new ButtonWidget(200, this.width / 2 - 100, top + 192, 200, 20, "Done"));
        }
    }

    private static volatile Boolean pendingSmoothBeta;
    private static boolean smoothBetaHookRegistered;

    private static java.io.File findSmoothBetaJar() {
        try {
            java.io.File mods = net.fabricmc.loader.api.FabricLoader.getInstance().getGameDir().resolve("mods").toFile();
            java.io.File[] list = mods.listFiles();
            if (list == null) return null;
            for (java.io.File f : list) {
                String n = f.getName();
                if (f.isFile() && n.startsWith("SmoothBeta-") && (n.endsWith(".jar") || n.endsWith(".jar.disabled"))) return f;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static boolean isSmoothBetaEnabled() {
        if (pendingSmoothBeta != null) return pendingSmoothBeta;
        java.io.File f = findSmoothBetaJar();
        return f != null && f.getName().endsWith(".jar");
    }

    private static String smoothBetaText() {
        return "SmoothBeta: " + (isSmoothBetaEnabled() ? "ON" : "OFF") + (pendingSmoothBeta != null ? " (restart)" : "");
    }

    private static synchronized void toggleSmoothBeta() {
        java.io.File f = findSmoothBetaJar();
        if (f == null) return;
        boolean wantOn = !isSmoothBetaEnabled();
        String name = f.getName();
        String base = name.endsWith(".disabled") ? name.substring(0, name.length() - 9) : name;
        java.io.File target = new java.io.File(f.getParentFile(), wantOn ? base : base + ".disabled");
        if (f.equals(target)) { pendingSmoothBeta = null; return; }
        if (f.renameTo(target)) {
            pendingSmoothBeta = wantOn;
            return;
        }
        // On Windows, a loaded mod jar is file-locked while the game runs: apply the final chosen state right after JVM exit.
        pendingSmoothBeta = wantOn;
        if (!smoothBetaHookRegistered) {
            smoothBetaHookRegistered = true;
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try {
                    Boolean want = pendingSmoothBeta;
                    if (want == null) return;
                    java.io.File cur = findSmoothBetaJar();
                    if (cur == null) return;
                    String cn = cur.getName();
                    String cb = cn.endsWith(".disabled") ? cn.substring(0, cn.length() - 9) : cn;
                    java.io.File dst = new java.io.File(cur.getParentFile(), want ? cb : cb + ".disabled");
                    if (cur.equals(dst)) return;
                    if (System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win")) {
                        new ProcessBuilder("cmd", "/c", "timeout /t 2 /nobreak >nul && move /Y \"" + cur.getAbsolutePath() + "\" \"" + dst.getAbsolutePath() + "\"").start();
                    } else {
                        cur.renameTo(dst);
                    }
                } catch (Throwable ignored) {}
            }));
        }
    }

    private static String onOff(boolean b) { return b ? "ON" : "OFF"; }
    private static String invTweaksText() {
        return "Inventory tweaks: " + onOff(com.mrmcclean.betapt.inv.InvControls.on(net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir().toFile()));
    }
    /** Machine light: the modpack's IC2 machines, BuildCraft engines and lava (nothing to light in plain Beta). */
    private static String machineText() { return "Machine light: " + onOff(com.mrmcclean.betapt.render.ModLights.enabled); }

    private static String testText() {
        com.mrmcclean.betapt.config.BetaPTConfig.TestMode m = com.mrmcclean.betapt.config.BetaPTConfig.testMode();
        return "Test at title screen: " + m.label;
    }

    private String text(int id) {
        PathTracer pt = PathTracer.INSTANCE;
        return switch (id) {
            case 1 -> "Wet surfaces: " + onOff(pt.fxWet);
            case 2 -> "Rain haze: " + onOff(pt.fxHaze);
            case 3 -> "God rays: " + onOff(pt.fxGodRays);
            case 4 -> "Snow sparkle: " + onOff(pt.fxSparkle);
            case 5 -> "Waving plants: " + onOff(pt.fxWaving);
            case 6 -> "Water waves: " + onOff(pt.fxWaves);
            case 8 -> "Nights: " + (pt.darkNights ? "Dark (Beta)" : "Bright");
            case 9 -> "Hand collision: " + onOff(pt.handCollide);
            case 10 -> "Particles, rain: " + (pt.particleLight ? "Traced light" : "Beta");
            case 11 -> "Far terrain: " + onOff(com.mrmcclean.betapt.render.FarTerrain.enabled) + "...";
            case 15 -> "Cinematic shader: " + onOff(pt.fxCinematic);
            case 17 -> "Palm leaves: " + (pt.tropicraftLeaves ? "See-through" : "Solid");
            default -> "";
        };
    }

    private static final String[] HELP = {
            "",
            "Rain wets what's open to the sky; puddles reflect.",
            "Rain pulls the fog in, like a storm.",
            "Sun shafts through leaves. Up to 4 extra rays a pixel.",
            "Snow and ice glint in the sun.",
            "Leaves, grass, flowers and crops sway, more in rain.",
            "Water ripples, so reflections shimmer.",
            "Runs once from the title screen, then turns itself off.",
            "Dark dims the picture at night, as Beta's nights are.",
            "OFF: walls you stand at don't hide the traced hand (Beta).",
            "Traced light: smoke, bits and rain lit by the path tracer.",
            "Land past the tracer's range: distance, shadows, water...",
            "NVIDIA RTX: DLSS, Ray Reconstruction, Frame Generation...",
            "Photo mode and time-lapse recording.",
            "IC2 machines, BuildCraft engines and lava in tanks/pipes glow.",
            "Volumetric clouds, valley mist, HDR bloom, ACES grading, caustics.",
            "SmoothBeta chunk cache and OpenGL multidraw optimizer (takes effect on restart).",
            "Tropicraft palm leaves let sky and sunlight through like vanilla leaves.",
            "Shift-click chests/crafting, Ctrl+Shift move all, drag spread, R/mid-click sort.",
    };
    private int hovered;

    @Override
    protected void buttonClicked(ButtonWidget b) {
        PathTracer pt = PathTracer.INSTANCE;
        switch (b.id) {
            case 1 -> pt.fxWet = !pt.fxWet;
            case 2 -> pt.fxHaze = !pt.fxHaze;
            case 3 -> pt.fxGodRays = !pt.fxGodRays;
            case 4 -> pt.fxSparkle = !pt.fxSparkle;
            case 5 -> pt.fxWaving = !pt.fxWaving;
            case 6 -> pt.fxWaves = !pt.fxWaves;
            case 8 -> pt.darkNights = !pt.darkNights;
            case 9 -> pt.handCollide = !pt.handCollide;
            case 10 -> pt.particleLight = !pt.particleLight;
            case 15 -> pt.fxCinematic = !pt.fxCinematic;
            case 17 -> pt.tropicraftLeaves = !pt.tropicraftLeaves;
            case 11 -> { this.minecraft.setScreen(new FarScreen(this)); return; }
            case 7 -> { // Off -> Quick -> Full -> Multiplayer (if a server is known) -> Benchmark -> Off
                var all = com.mrmcclean.betapt.config.BetaPTConfig.TestMode.values();
                var next = all[(com.mrmcclean.betapt.config.BetaPTConfig.testMode().ordinal() + 1) % all.length];
                if (next == com.mrmcclean.betapt.config.BetaPTConfig.TestMode.MULTIPLAYER && com.mrmcclean.betapt.config.BetaPTConfig.testServer.isEmpty())
                    next = com.mrmcclean.betapt.config.BetaPTConfig.TestMode.BENCHMARK;
                com.mrmcclean.betapt.config.BetaPTConfig.setTestMode(next);
                b.text = testText();
                return;
            }
            case 12 -> { this.minecraft.setScreen(new RtxScreen(this)); return; }
            case 13 -> { this.minecraft.setScreen(new PhotoOptionsScreen(this)); return; }
            case 14 -> { com.mrmcclean.betapt.render.ModLights.enabled = !com.mrmcclean.betapt.render.ModLights.enabled; com.mrmcclean.betapt.render.ModLights.reset(); b.text = machineText(); return; }
            case 16 -> { toggleSmoothBeta(); b.text = smoothBetaText(); return; }
            case 18 -> { com.mrmcclean.betapt.inv.InvControls.toggle(net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir().toFile()); b.text = invTweaksText(); return; }
            case 200 -> { this.minecraft.setScreen(this.parent); return; }
            default -> { return; }
        }
        b.text = text(b.id);
    }

    @Override
    public void render(int mouseX, int mouseY, float delta) {
        this.renderBackground();
        boolean hasExtra = findSmoothBetaJar() != null || com.mrmcclean.betapt.render.StationCompat.TROPICRAFT_PRESENT;
        int top = Math.min(this.height / 6, Math.max(18, this.height - (hasExtra ? 232 : 208)));
        if (top - 16 >= 2) this.drawCenteredTextWithShadow(this.textRenderer, "Path Tracer Effects", this.width / 2, top - 16, 0xFFFFFF);
        hovered = 0;
        for (Object o : this.buttons) {
            ButtonWidget w = (ButtonWidget) o;
            if (w.id >= 1 && w.id <= 18 && mouseX >= w.x && mouseY >= w.y && mouseX < w.x + 150 && mouseY < w.y + 20) hovered = w.id;
        }
        String help = hovered > 0 ? HELP[hovered] : "Presets set these too. Done on the main page saves.";
        int helpY = Math.min(this.height - 10, top + (hasExtra ? 216 : 194));
        this.drawCenteredTextWithShadow(this.textRenderer, help, this.width / 2, helpY, 0xA0A0A0); // under Done
        super.render(mouseX, mouseY, delta);
    }
}
