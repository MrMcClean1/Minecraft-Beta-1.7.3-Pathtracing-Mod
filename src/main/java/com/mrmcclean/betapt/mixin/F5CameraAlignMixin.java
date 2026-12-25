package com.mrmcclean.betapt.mixin;

import com.mrmcclean.betapt.render.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.render.GameRenderer;
import net.minecraft.entity.LivingEntity;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.input.Keyboard;
import org.lwjgl.opengl.GL11;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Config-driven, pixel-aligned F5 third-person camera for Beta b1.7.3.
 * Drives BOTH OpenGL and Path Tracing from the exact same GL_MODELVIEW_MATRIX (including vanilla
 * eyeHeight sneaking/riding offset) across:
 *   0 = Centered (collinear with crosshair)
 *   1 = Shoulder Right (aim-converged onto live crosshair target)
 *   2 = Shoulder Left  (aim-converged onto live crosshair target)
 * All distances, offsets, lift, smoothing, and cycle key are configurable in config/camera.properties.
 */
@Mixin(GameRenderer.class)
public abstract class F5CameraAlignMixin {
    @Shadow private Minecraft client;
    @Unique private static boolean betapt$cycleKeyHeld = false;
    @Unique private static double betapt$smoothReach = -1.0;

    @Inject(method = "applyCameraTransform", at = @At("HEAD"), cancellable = true)
    private void betapt$alignedF5Camera(float tickDelta, CallbackInfo ci) {
        if (this.client == null || this.client.camera == null || this.client.options == null) return;
        Camera.ensureConfigLoaded();
        if (betapt$smoothReach < 0.0) betapt$smoothReach = Camera.defaultAimDistance;

        int keyCode = Camera.cycleKeyCode();
        boolean keyDown = keyCode != 0 && this.client.currentScreen == null && Keyboard.isKeyDown(keyCode);
        if (keyDown && !betapt$cycleKeyHeld) {
            Camera.cycleThirdPersonStyle();
            String label = Camera.thirdPersonStyle == 0 ? "Centered (Aligned)"
                    : (Camera.thirdPersonStyle == 1 ? "Shoulder Right (Aligned)" : "Shoulder Left (Aligned)");
            if (this.client.inGameHud != null) this.client.inGameHud.addChatMessage("[F5 Camera] " + label);
        }
        betapt$cycleKeyHeld = keyDown;

        if (!this.client.options.thirdPerson || this.client.camera.isSleeping()) return;

        LivingEntity p = this.client.camera;
        float eyeOffset = p.standingEyeHeight - 1.62F;
        double px = p.prevX + (p.x - p.prevX) * tickDelta;
        double py = p.prevY + (p.y - p.prevY) * tickDelta - eyeOffset;
        double pz = p.prevZ + (p.z - p.prevZ) * tickDelta;
        float yaw = p.prevYaw + (p.yaw - p.prevYaw) * tickDelta;
        float pitch = p.prevPitch + (p.pitch - p.prevPitch) * tickDelta;

        float rad = (float) Math.PI / 180.0F;
        double sinY = MathHelper.sin(yaw * rad);
        double cosY = MathHelper.cos(yaw * rad);
        double sinP = MathHelper.sin(pitch * rad);
        double cosP = MathHelper.cos(pitch * rad);

        double backX = sinY * cosP;
        double backY = sinP;
        double backZ = -cosY * cosP;
        double rightX = -cosY;
        double rightZ = -sinY;
        double upX = -sinY * sinP;
        double upY = cosP;
        double upZ = cosY * sinP;

        int style = Camera.thirdPersonStyle;
        double wantDist = (style == 0) ? Camera.centeredDistance : Camera.shoulderDistance;
        double sideSign = (style == 1) ? 1.0 : ((style == 2) ? -1.0 : 0.0);
        double wantSide = sideSign * Camera.shoulderOffset;
        double wantLift = (style == 0) ? 0.0 : Camera.shoulderLiftY;
        double pad = Camera.wallClipPadding;

        double camDist = wantDist;
        for (int i = 0; i < 8; i++) {
            float ox = ((i & 1) * 2 - 1) * 0.1F;
            float oy = (((i >> 1) & 1) * 2 - 1) * 0.1F;
            float oz = (((i >> 2) & 1) * 2 - 1) * 0.1F;
            HitResult hit = this.client.world.raycast(
                    Vec3d.createCached(px + ox, py + oy, pz + oz),
                    Vec3d.createCached(px + backX * camDist + ox, py + backY * camDist + oy, pz + backZ * camDist + oz));
            if (hit != null && hit.pos != null) {
                double d = hit.pos.distanceTo(Vec3d.createCached(px, py, pz));
                if (d < camDist) camDist = Math.max(0.2, d - pad);
            }
        }

        double bx = px + backX * camDist;
        double by = py + backY * camDist;
        double bz = pz + backZ * camDist;
        double actualSide = wantSide;
        double actualLift = wantLift;
        if (Math.abs(wantSide) > 0.001 || Math.abs(wantLift) > 0.001) {
            double tx = bx + rightX * wantSide + upX * wantLift;
            double ty = by + upY * wantLift;
            double tz = bz + rightZ * wantSide + upZ * wantLift;
            HitResult sideHit = this.client.world.raycast(
                    Vec3d.createCached(bx, by, bz),
                    Vec3d.createCached(tx, ty, tz));
            if (sideHit != null && sideHit.pos != null) {
                double fullLen = Math.sqrt(wantSide * wantSide + wantLift * wantLift);
                double sd = sideHit.pos.distanceTo(Vec3d.createCached(bx, by, bz));
                double frac = fullLen > 1e-4 ? Math.max(0.0, (sd - pad) / fullLen) : 0.0;
                actualSide = wantSide * frac;
                actualLift = wantLift * frac;
            }
        }

        float convergeYaw = 0.0F;
        float convergePitch = 0.0F;
        if (Camera.aimConvergenceEnabled && (Math.abs(actualSide) > 0.001 || Math.abs(actualLift) > 0.001)) {
            double targetDist = Camera.defaultAimDistance;
            HitResult aim = this.client.crosshairTarget;
            if (aim != null && aim.pos != null) {
                double d = aim.pos.distanceTo(Vec3d.createCached(px, py, pz));
                targetDist = Math.max(Camera.minAimDistance, Math.min(Camera.maxAimDistance, d));
            }
            betapt$smoothReach += (targetDist - betapt$smoothReach) * Camera.aimConvergeSmoothing;
            double depth = camDist + betapt$smoothReach;
            convergeYaw = (float) Math.toDegrees(Math.atan2(actualSide, depth));
            convergePitch = (float) Math.toDegrees(Math.atan2(actualLift, Math.hypot(actualSide, depth)));
        }

        if (Math.abs(convergePitch) > 0.001F) GL11.glRotatef(convergePitch, 1.0F, 0.0F, 0.0F);
        if (Math.abs(convergeYaw) > 0.001F) GL11.glRotatef(-convergeYaw, 0.0F, 1.0F, 0.0F);
        GL11.glTranslatef((float) (-actualSide), (float) (-actualLift), (float) (-camDist));
        GL11.glRotatef(pitch, 1.0F, 0.0F, 0.0F);
        GL11.glRotatef(yaw + 180.0F, 0.0F, 1.0F, 0.0F);
        GL11.glTranslatef(0.0F, eyeOffset, 0.0F);
        ci.cancel();
    }
}
