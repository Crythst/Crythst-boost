package io.mikaple.crythst.boost.client;

import io.mikaple.crythst.boost.BoostConfig;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Per-tick visibility decisions for particles.
 *
 * <p>Vanilla ticks every loaded particle, including particles completely
 * outside the camera frustum. Their movement, collision and light sampling is
 * wasted until they enter the view again. This helper snapshots the camera
 * position/frustum once per client tick and lets far or off-screen particles
 * skip that tick.</p>
 */
public final class ClientParticleTickCulling {
    private static Vec3 cameraPos;
    private static Frustum frustum;
    private static double maxDistanceSq;
    private static boolean frustumCull;

    private ClientParticleTickCulling() {
    }

    /** Called once at the start of {@code ParticleEngine.tick}. */
    public static void begin() {
        final BoostConfig config = BoostConfig.get();
        if (!config.clientParticleOptimizations) {
            cameraPos = null;
            frustum = null;
            maxDistanceSq = 0.0;
            frustumCull = false;
            return;
        }
        final Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.level == null || minecraft.gameRenderer == null) {
            cameraPos = null;
            frustum = null;
            maxDistanceSq = 0.0;
            frustumCull = false;
            return;
        }
        final Camera camera = minecraft.gameRenderer.mainCamera();
        cameraPos = camera == null ? null : camera.position();
        frustum = camera == null ? null : camera.getCullFrustum();
        final double distance = config.clientParticleTickDistance;
        maxDistanceSq = distance > 0.0 ? distance * distance : 0.0;
        frustumCull = config.clientParticleFrustumTickCull;
    }

    /** Whether this particle needs to tick in the current client tick. */
    public static boolean shouldTick(Particle particle) {
        if (cameraPos == null) {
            return true;
        }
        final AABB bounds = particle.getBoundingBox();
        if (maxDistanceSq > 0.0) {
            final double dx = (bounds.minX + bounds.maxX) * 0.5 - cameraPos.x;
            final double dy = (bounds.minY + bounds.maxY) * 0.5 - cameraPos.y;
            final double dz = (bounds.minZ + bounds.maxZ) * 0.5 - cameraPos.z;
            if (dx * dx + dy * dy + dz * dz >= maxDistanceSq) {
                return false;
            }
        }
        return !frustumCull || frustum == null || frustum.isVisible(bounds);
    }
}
