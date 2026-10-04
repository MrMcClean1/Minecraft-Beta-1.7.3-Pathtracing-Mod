package com.alexmcclellan.betapt.render;

import com.alexmcclellan.betapt.BetaPT;
import net.minecraft.client.Minecraft;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL42;
import org.lwjgl.opengl.GL43;

/**
 * Owns everything the path tracer draws with, and draws one frame in place of Beta's world.
 *
 * Per frame: work out the camera, run the compute shader into an offscreen image the
 * size of the window, then copy (blit) that image onto the screen. Beta then draws the
 * hotbar, chat and F3 on top as usual, because we only replace the world pass.
 */
public final class PathTracer {
    public static final PathTracer INSTANCE = new PathTracer();

    /** Toggled with F7. When false, Beta renders normally. */
    public boolean enabled = true;
    public boolean broken; // set if the shader failed to load; we then fall back to vanilla

    /** F8: map shows the surface (false) or cuts away everything above eye level (true). */
    public boolean cutaway;

    public final VoxelWorld voxels = new VoxelWorld();
    private final BlockPalette palette = new BlockPalette();
    private int program;
    private int image, fbo;
    private int width, height;
    private GpuTimer timer;
    private long lastFrameNanos;
    public double frameMs;

    private PathTracer() {}

    public boolean active() {
        return enabled && !broken;
    }

    private void init(Minecraft mc) {
        program = ShaderUtil.loadCompute("voxel_map.comp");
        if (program == 0) {
            broken = true;
            BetaPT.LOGGER.error("Path tracer disabled: shader did not load");
            return;
        }
        timer = new GpuTimer();
        palette.build(mc);
    }

    private void resize(int w, int h) {
        if (image != 0) {
            GL11.glDeleteTextures(image);
            GL30.glDeleteFramebuffers(fbo);
        }
        width = w;
        height = h;
        image = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, image);
        GL42.glTexStorage2D(GL11.GL_TEXTURE_2D, 1, GL11.GL_RGBA8, w, h);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);

        fbo = GL30.glGenFramebuffers();
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, fbo);
        GL30.glFramebufferTexture2D(GL30.GL_READ_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, image, 0);
        int status = GL30.glCheckFramebufferStatus(GL30.GL_READ_FRAMEBUFFER);
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, 0);
        if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
            BetaPT.LOGGER.error("Output framebuffer incomplete: 0x{}", Integer.toHexString(status));
            broken = true;
        }
        BetaPT.LOGGER.info("Path tracer output resized to {}x{}", w, h);
    }

    /** Called from GameRendererMixin in place of Beta's world rendering. */
    public void renderFrame(Minecraft mc, float tickDelta) {
        if (program == 0 && !broken) init(mc);
        if (broken) return;
        if (mc.displayWidth != width || mc.displayHeight != height) resize(mc.displayWidth, mc.displayHeight);
        if (broken) return;

        long now = System.nanoTime();
        if (lastFrameNanos != 0) frameMs = frameMs * 0.95 + (now - lastFrameNanos) / 1.0e6 * 0.05;
        lastFrameNanos = now;

        Camera cam = Camera.from(mc.camera, tickDelta);
        voxels.update(mc.world, cam.x, cam.z);

        timer.begin();
        GL20.glUseProgram(program);
        GL20.glUniform2i(loc("uResolution"), width, height);
        GL20.glUniform3f(loc("uCamPos"), (float) cam.x, (float) cam.y, (float) cam.z);
        GL20.glUniform2f(loc("uCamDirXZ"), cam.fx, cam.fz);
        GL20.glUniform1f(loc("uBlocksPerPixel"), 320f / height); // about 320 blocks top to bottom
        GL20.glUniform1i(loc("uStartY"), cutaway ? Math.min(127, (int) Math.floor(cam.y) + 1) : 127);

        GL13.glActiveTexture(GL13.GL_TEXTURE1);
        GL11.glBindTexture(GL12.GL_TEXTURE_3D, voxels.texture());
        GL20.glUniform1i(loc("uVoxels"), 1);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 1, palette.buffer());
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 2, voxels.slotBuffer());

        GL42.glBindImageTexture(0, image, 0, false, 0, GL15.GL_WRITE_ONLY, GL11.GL_RGBA8);
        GL43.glDispatchCompute((width + 7) / 8, (height + 7) / 8, 1);
        GL42.glMemoryBarrier(GL42.GL_FRAMEBUFFER_BARRIER_BIT);

        GL42.glBindImageTexture(0, 0, 0, false, 0, GL15.GL_WRITE_ONLY, GL11.GL_RGBA8);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 1, 0);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 2, 0);
        GL11.glBindTexture(GL12.GL_TEXTURE_3D, 0);
        GL13.glActiveTexture(GL13.GL_TEXTURE0); // Beta assumes texture unit 0 is active
        GL20.glUseProgram(0);

        // Copy the traced image onto the screen.
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, fbo);
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, 0);
        GL30.glBlitFramebuffer(0, 0, width, height, 0, 0, width, height, GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST);
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
        timer.end();

        // Beta's HUD expects a clean depth buffer.
        GL11.glClear(GL11.GL_DEPTH_BUFFER_BIT);
    }

    public double gpuMs() {
        return timer == null ? 0 : timer.smoothedMs;
    }

    private int loc(String name) {
        return GL20.glGetUniformLocation(program, name);
    }
}
