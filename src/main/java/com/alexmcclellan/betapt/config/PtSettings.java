package com.alexmcclellan.betapt.config;

import com.alexmcclellan.betapt.BetaPT;
import com.alexmcclellan.betapt.render.PathTracer;

import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * In-game settings (look, brightness, denoiser), kept separate from betapt.properties so
 * saving them never rewrites the hand-edited test and startup options there.
 * File: .minecraft/config/betapt-settings.properties
 */
public final class PtSettings {
    private PtSettings() {}

    private static Path file() {
        return BetaPTConfig.gameDir().resolve("config").resolve("betapt-settings.properties");
    }

    public static void load() {
        Path f = file();
        if (!Files.exists(f)) return;
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(f)) {
            p.load(r);
            PathTracer pt = PathTracer.INSTANCE;
            pt.realism = clamp(Float.parseFloat(p.getProperty("look.realism", Float.toString(pt.realism))), 0f, 1f);
            pt.brightness = clamp(Float.parseFloat(p.getProperty("brightness", Float.toString(pt.brightness))), 0.5f, 2f);
            pt.denoise = Boolean.parseBoolean(p.getProperty("denoise", Boolean.toString(pt.denoise)));
            pt.renderScale = clamp(Float.parseFloat(p.getProperty("renderScale", Float.toString(pt.renderScale))), 0.5f, 1f);
            pt.entityShadows = Boolean.parseBoolean(p.getProperty("mobShadows", Boolean.toString(pt.entityShadows)));
            pt.hardwareRt = Boolean.parseBoolean(p.getProperty("hardwareRt", Boolean.toString(pt.hardwareRt)));
            pt.handMode = "traced".equalsIgnoreCase(p.getProperty("hand", "beta").trim()) ? PathTracer.HAND_TRACED : PathTracer.HAND_BETA;
            pt.denoiserMode = "standard".equalsIgnoreCase(p.getProperty("denoiser", "advanced").trim()) ? PathTracer.DENOISER_STANDARD : PathTracer.DENOISER_ADVANCED;
            pt.reflections = Math.max(0, Math.min(2, Integer.parseInt(p.getProperty("reflections", Integer.toString(pt.reflections)).trim())));
            pt.bounces = Math.max(1, Math.min(2, Integer.parseInt(p.getProperty("bounces", Integer.toString(pt.bounces)).trim())));
            pt.particleLight = Boolean.parseBoolean(p.getProperty("particleLight", Boolean.toString(pt.particleLight)));
            pt.heldLights = Math.max(0, Math.min(2, Integer.parseInt(p.getProperty("heldLights", Integer.toString(pt.heldLights)).trim())));
            String up = p.getProperty("upscaler", "fsr");
            pt.upscaler = "basic".equalsIgnoreCase(up) ? PathTracer.UPSCALER_BASIC : "off".equalsIgnoreCase(up) ? PathTracer.UPSCALER_OFF : PathTracer.UPSCALER_FSR;
            pt.traceDistance = Math.max(0, Math.min(248, Integer.parseInt(p.getProperty("traceDistance", Integer.toString(pt.traceDistance)))));
            pt.fastLeaves = "fast".equalsIgnoreCase(p.getProperty("leaves", pt.fastLeaves ? "fast" : "fancy").trim());
            String cs = p.getProperty("cloudShadows", Float.toString(pt.cloudShadows));
            // older settings files saved an on/off switch
            pt.cloudShadows = cs.equals("true") ? PathTracer.DEFAULT_CLOUD_SHADOWS : cs.equals("false") ? 0f : clamp(Float.parseFloat(cs), 0f, 1f);
            pt.sharpen = clamp(Float.parseFloat(p.getProperty("sharpen", Float.toString(pt.sharpen))), 0f, 1f);
        } catch (Exception e) {
            BetaPT.LOGGER.error("Could not read {}", f, e);
        }
    }

    public static void save() {
        PathTracer pt = PathTracer.INSTANCE;
        Properties p = new Properties();
        p.setProperty("look.realism", Float.toString(pt.realism));
        p.setProperty("brightness", Float.toString(pt.brightness));
        p.setProperty("denoise", Boolean.toString(pt.denoise));
        p.setProperty("renderScale", Float.toString(pt.renderScale));
        p.setProperty("sharpen", Float.toString(pt.sharpen));
        p.setProperty("upscaler", pt.upscaler == PathTracer.UPSCALER_BASIC ? "basic" : pt.upscaler == PathTracer.UPSCALER_OFF ? "off" : "fsr");
        p.setProperty("cloudShadows", Float.toString(pt.cloudShadows));
        p.setProperty("traceDistance", Integer.toString(pt.traceDistance));
        p.setProperty("leaves", pt.fastLeaves ? "fast" : "fancy");
        p.setProperty("mobShadows", Boolean.toString(pt.entityShadows));
        p.setProperty("hardwareRt", Boolean.toString(pt.hardwareRt));
        p.setProperty("heldLights", Integer.toString(pt.heldLights));
        p.setProperty("particleLight", Boolean.toString(pt.particleLight));
        p.setProperty("reflections", Integer.toString(pt.reflections));
        p.setProperty("bounces", Integer.toString(pt.bounces));
        p.setProperty("denoiser", pt.denoiserMode == PathTracer.DENOISER_STANDARD ? "standard" : "advanced");
        p.setProperty("hand", pt.handMode == PathTracer.HAND_TRACED ? "traced" : "beta");
        try {
            Files.createDirectories(file().getParent());
            try (Writer w = Files.newBufferedWriter(file())) {
                p.store(w, "Beta Path Tracer in-game settings (Options > Video Settings > Path Tracer...)");
            }
        } catch (Exception e) {
            BetaPT.LOGGER.error("Could not save {}", file(), e);
        }
    }

    private static float clamp(float v, float lo, float hi) { return Math.max(lo, Math.min(hi, v)); }
}
