package com.alexmcclellan.betapt.render;

import net.minecraft.entity.LivingEntity;

/**
 * Camera position and direction, matching what Beta's own renderer uses.
 *
 * Beta (and every Minecraft since) uses: +X east, +Y up, +Z south. Yaw 0 looks
 * south (+Z), yaw 90 looks west (-X). Pitch is positive looking down. Position and
 * angles are blended between the last two game ticks using tickDelta, exactly like
 * GameRenderer.applyCameraTransform, so motion stays smooth at high frame rates.
 */
public final class Camera {
    public double x, y, z;
    public float fx, fy, fz; // forward
    public float rx, ry, rz; // right
    public float ux, uy, uz; // up

    public static Camera from(LivingEntity e, float tickDelta) {
        Camera c = new Camera();
        float eyeOffset = e.standingEyeHeight - 1.62f; // 0 for the player, as in applyCameraTransform
        c.x = e.prevX + (e.x - e.prevX) * tickDelta;
        c.y = e.prevY + (e.y - e.prevY) * tickDelta - eyeOffset;
        c.z = e.prevZ + (e.z - e.prevZ) * tickDelta;

        c.setAngles(e.prevYaw + (e.yaw - e.prevYaw) * tickDelta, e.prevPitch + (e.pitch - e.prevPitch) * tickDelta);
        return c;
    }

    /** A camera at an exact eye position and angle (used by the autotest so every shot matches). */
    public static Camera at(double x, double y, double z, float yawDeg, float pitchDeg) {
        Camera c = new Camera();
        c.x = x; c.y = y; c.z = z;
        c.setAngles(yawDeg, pitchDeg);
        return c;
    }

    private void setAngles(float yawDeg, float pitchDeg) {
        Camera c = this;
        double yaw = Math.toRadians(yawDeg);
        double pitch = Math.toRadians(pitchDeg);
        double cp = Math.cos(pitch);
        c.fx = (float) (-Math.sin(yaw) * cp);
        c.fy = (float) (-Math.sin(pitch));
        c.fz = (float) (Math.cos(yaw) * cp);

        // right = forward x worldUp, normalized. Never degenerate since |pitch| <= 90 is clamped by Beta.
        double rx = -c.fz, rz = c.fx;
        double len = Math.sqrt(rx * rx + rz * rz);
        if (len < 1e-6) { rx = -Math.cos(yaw); rz = -Math.sin(yaw); len = 1; }
        c.rx = (float) (rx / len);
        c.ry = 0f;
        c.rz = (float) (rz / len);

        // up = right x forward
        c.ux = c.ry * c.fz - c.rz * c.fy;
        c.uy = c.rz * c.fx - c.rx * c.fz;
        c.uz = c.rx * c.fy - c.ry * c.fx;
    }
}
