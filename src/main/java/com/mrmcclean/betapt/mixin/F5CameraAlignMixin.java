package com.mrmcclean.betapt.mixin;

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

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.Properties;

/**
 * Aligned F5 third-person camera for Beta b1.7.3 with F8 cycling across:
 *   0 = Behind-the-Back (Centered, 100% collinear with crosshair)
 *   1 = Shoulder Right (Aim-Converged onto live crosshair target)
 *   2 = Shoulder Left  (Aim-Converged onto live crosshair target)
 */
@Mixin(GameRenderer.class)
public abstract class F5CameraAlignMixin {
    @Shadow private Minecraft client;
    @Unique private static int betapt$f5Style = 0; // 0=Centered (default), 1=Shoulder Right, 2=Shoulder Left
    @Unique private static boolean betapt$f5Loaded = false;
    @Unique private static boolean betapt$f8Held = false;
    @Unique private static double betapt$smoothReach = 4.5;

    @Unique
    private static void betapt$loadF5() {
        if (betapt$f5Loaded) return;
        betapt$f5Loaded = true;
        try {
            File f = new File(net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir().toFile(), "camera.properties");
            if (f.isFile()) {
                Properties p = new Properties();
                try (FileInputStream in = new FileInputStream(f)) { p.load(in); }
                betapt$f5Style = Math.max(0, Math.min(2, Integer.parseInt(p.getProperty("f5Style", "0").trim())));
            }
        } catch (Throwable ignored) {}
    }

    @Unique
    private static void betapt$saveF5() {
        try {
            File f = new File(net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir().toFile(), "camera.properties");
            if (f.getParentFile() != null) f.getParentFile().mkdirs();
            Properties p = new Properties();
            p.setProperty("f5Style", Integer.toString(betapt$f5Style));
            try (FileOutputStream out = new FileOutputStream(f)) { p.store(out, "F5 Third-Person Camera Style (0=Centered, 1=Shoulder Right, 2=Shoulder Left; F8 cycles)"); }
        } catch (Throwable ignored) {}
    }

    @Inject(method = "applyCameraTransform", at = @At("HEAD"), cancellable = true)
    private void betapt$alignedF5Camera(float tickDelta, CallbackInfo ci) {
        if (this.client == null || this.client.camera == null || this.client.options == null) return;
        betapt$loadF5();
        boolean f8 = this.client.currentScreen == null && Keyboard.isKeyDown(Keyboard.KEY_F8);
        if (f8 && !betapt$f8Held) {
            betapt$f5Style = (betapt$f5Style + 1) % 3;
            betapt$saveF5();
            String label = betapt$f5Style == 0 ? "Centered (Aligned)"
                    : (betapt$f5Style == 1 ? "Shoulder Right (Aligned)" : "Shoulder Left (Aligned)");
            if (this.client.inGameHud != null) this.client.inGameHud.addChatMessage("[F5 Camera] " + label);
        }
        betapt$f8Held = f8;

        if (!this.client.options.thirdPerson || this.client.camera.isSleeping()) return;

        LivingEntity p = this.client.camera;
        double px = p.prevX + (p.x - p.prevX) * tickDelta;
        double py = p.prevY + (p.y - p.prevY) * tickDelta;
        double pz = p.prevZ + (p.z - p.prevZ) * tickDelta;
        float yaw = p.prevYaw + (p.yaw - p.prevYaw) * tickDelta;
        float pitch = p.prevPitch + (p.pitch - p.prevPitch) * tickDelta;

        float rad = (float) Math.PI / 180.0F;
        double backX = MathHelper.sin(yaw * rad) * MathHelper.cos(pitch * rad);
        double backY = -MathHelper.sin(pitch * rad);
        double backZ = -MathHelper.cos(yaw * rad) * MathHelper.cos(pitch * rad);
        double rightX = -MathHelper.cos(yaw * rad);
        double rightZ = -MathHelper.sin(yaw * rad);

        double wantDist = (betapt$f5Style == 0) ? 4.0 : 3.4;
        double sideSign = (betapt$f5Style == 1) ? 1.0 : ((betapt$f5Style == 2) ? -1.0 : 0.0);
        double wantSide = sideSign * 0.55;
        double liftY = (betapt$f5Style == 0) ? 0.0 : 0.12;

        double camDist = wantDist;
        for (int i = 0; i < 8; i++) {
            float ox = ((i & 1) * 2 - 1) * 0.1F;
            float oy = (((i >> 1) & 1) * 2 - 1) * 0.1F;
            float oz = (((i >> 2) & 1) * 2 - 1) * 0.1F;
            HitResult hit = this.client.world.raycast(
                    Vec3d.createCached(px + ox, py + oy, pz + oz),
                    Vec3d.createCached(px + backX * camDist + ox, py + backY * camDist + liftY + oy, pz + backZ * camDist + oz));
            if (hit != null) {
                double d = hit.pos.distanceTo(Vec3d.createCached(px, py, pz));
                if (d < camDist) camDist = Math.max(0.2, d - 0.15);
            }
        }

        double actualSide = wantSide;
        if (Math.abs(wantSide) > 0.001) {
            double bx = px + backX * camDist;
            double by = py + backY * camDist + liftY;
            double bz = pz + backZ * camDist;
            HitResult sideHit = this.client.world.raycast(
                    Vec3d.createCached(bx, by, bz),
                    Vec3d.createCached(bx + rightX * wantSide, by, bz + rightZ * wantSide));
            if (sideHit != null) {
                double sd = sideHit.pos.distanceTo(Vec3d.createCached(bx, by, bz));
                actualSide = sideSign * Math.max(0.0, sd - 0.18);
            }
        }

        double targetDist = 5.5;
        HitResult aim = this.client.crosshairTarget;
        if (aim != null && aim.pos != null) {
            double d = aim.pos.distanceTo(Vec3d.createCached(px, py, pz));
            targetDist = Math.max(2.0, Math.min(16.0, d));
        }
        betapt$smoothReach += (targetDist - betapt$smoothReach) * 0.25;
        float convergeYaw = (Math.abs(actualSide) > 0.001)
                ? (float) Math.toDegrees(Math.atan2(actualSide, camDist + betapt$smoothReach))
                : 0.0F;

        GL11.glRotatef(-convergeYaw, 0.0F, 1.0F, 0.0F);
        GL11.glTranslatef((float) (-actualSide), (float) (-liftY), (float) (-camDist));
        GL11.glRotatef(pitch, 1.0F, 0.0F, 0.0F);
        GL11.glRotatef(yaw + 180.0F, 0.0F, 1.0F, 0.0F);
        ci.cancel();
    }
}
