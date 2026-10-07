package com.alexmcclellan.betapt.test;

import static com.alexmcclellan.betapt.test.AutoTest.*;
import static com.alexmcclellan.betapt.test.AutoTestScene.*;
import static com.alexmcclellan.betapt.test.AutoTestReport.*;
import com.alexmcclellan.betapt.BetaPT;
import com.alexmcclellan.betapt.config.BetaPTConfig;
import com.alexmcclellan.betapt.gl.GlProbe;
import com.alexmcclellan.betapt.render.PathTracer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.SingleplayerInteractionManager;
import net.minecraft.client.gui.screen.TitleScreen;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Arrays;

/** The autotest's measurements and screenshots. */
final class AutoTestReport {
    private AutoTestReport() {}

    static void summarize(String label, boolean pt) {
        double[] sorted = samples.stream().mapToDouble(Double::doubleValue).toArray();
        Arrays.sort(sorted);
        double avg = Arrays.stream(sorted).average().orElse(0);
        double p50 = sorted[sorted.length / 2];
        double p99 = sorted[(int) Math.min(sorted.length - 1, Math.floor(sorted.length * 0.99))];
        String line = String.format("%s at %dx%d: %d frames, avg %.2f ms (%.0f fps), median %.2f ms, 99th pct %.2f ms%s%n",
                label, MC_W, MC_H, sorted.length, avg, 1000.0 / avg, p50, p99,
                pt ? String.format(", GPU time for our pass %.3f ms (%s)", PathTracer.INSTANCE.gpuMs(), PathTracer.INSTANCE.stageSummary()) : "");
        report.append(line);
        BetaPT.LOGGER.info("Autotest: {}", line.trim());
    }

    static BufferedImage lastShot;

    /**
     * Screenshots: the pixels are copied off the GPU right away (fast), but turning them into
     * a PNG and saving it (~0.3 s for a 1440p image) happens on a background thread, so the
     * game doesn't freeze for every shot. One thread, so files are written in order.
     */
    static final java.util.concurrent.ExecutorService WRITER = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "betapt-screenshots");
        t.setDaemon(true);
        return t;
    });

    static void screenshot(Minecraft mc, String name) {
        int w = mc.displayWidth, h = mc.displayHeight;
        ByteBuffer buf = BufferUtils.createByteBuffer(w * h * 4);
        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
        GL11.glReadPixels(0, 0, w, h, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
        Path file;
        try {
            file = outDir().resolve(name + ".png");
        } catch (IOException e) {
            BetaPT.LOGGER.error("Autotest screenshot folder unavailable", e);
            return;
        }
        report.append("Screenshot: ").append(file.getFileName()).append('\n');
        WRITER.submit(() -> {
            BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int i = ((h - 1 - y) * w + x) * 4; // GL rows run bottom to top
                    img.setRGB(x, y, (buf.get(i) & 0xFF) << 16 | (buf.get(i + 1) & 0xFF) << 8 | (buf.get(i + 2) & 0xFF));
                }
            }
            lastShot = img;
            try {
                ImageIO.write(img, "png", file.toFile());
                BetaPT.LOGGER.info("Autotest screenshot: {}", file);
            } catch (IOException e) {
                BetaPT.LOGGER.error("Autotest screenshot failed", e);
            }
        });
    }

    /** Wait (up to 20 s) for the background thread to finish writing every screenshot. */
    static void waitForScreenshots() {
        try {
            WRITER.submit(() -> {}).get(20, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception e) {
            BetaPT.LOGGER.error("Screenshots still saving after 20 s", e);
        }
    }

    static int savedDifficulty = -1;
    static float[] savedLook;
    static boolean savedMobShadows = true;
    static boolean savedHardwareRt = true;
    static net.minecraft.item.ItemStack savedHandStack;
    static int savedHandMode, savedDenoiser, savedReflections;
    static net.minecraft.client.resource.pack.TexturePack savedPack;
    static boolean savedHardwareRtFb;
    static final double[] dnLum = new double[3];

    /** Average brightness (0..255) of the middle 512 x 512 pixels of what's on screen now. */
    static double centreBrightness(Minecraft mc) {
        int s = Math.min(512, Math.min(mc.displayWidth, mc.displayHeight));
        int x0 = (mc.displayWidth - s) / 2, y0 = (mc.displayHeight - s) / 2;
        ByteBuffer b = BufferUtils.createByteBuffer(s * s * 3);
        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
        GL11.glReadPixels(x0, y0, s, s, GL11.GL_RGB, GL11.GL_UNSIGNED_BYTE, b);
        double sum = 0;
        for (int i = 0; i < s * s; i++) sum += 0.2126 * (b.get(i * 3) & 255) + 0.7152 * (b.get(i * 3 + 1) & 255) + 0.0722 * (b.get(i * 3 + 2) & 255);
        return sum / (s * s);
    }
}
