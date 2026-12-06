package io.mikaple.crythst.boost.mixin.client;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import io.mikaple.crythst.boost.BoostConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleGroup;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Skips ticking particles that are far outside the visible area.
 *
 * <p>Particle ticking runs movement, gravity, collision and light sampling for
 * every loaded particle. Particles beyond the render distance are not visible,
 * so skipping their tick removes the dominant CPU cost of particle-heavy
 * scenes while leaving nearby effects untouched. Set
 * {@code clientParticleTickDistance = 0} to restore vanilla ticking.</p>
 */
@Mixin(ParticleGroup.class)
public abstract class ParticleGroupTickDistanceMixin {
    @WrapWithCondition(method = "tickParticle", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/particle/Particle;tick()V"))
    private boolean crythstboost$shouldTick(Particle particle) {
        BoostConfig config = BoostConfig.get();
        if (!config.clientParticleOptimizations || config.clientParticleTickDistance <= 0) {
            return true;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || minecraft.gameRenderer == null) {
            return true;
        }
        Vec3 camera = minecraft.gameRenderer.mainCamera().position();
        if (camera == null) {
            return true;
        }
        AABB bounds = particle.getBoundingBox();
        double dx = (bounds.minX + bounds.maxX) * 0.5 - camera.x;
        double dy = (bounds.minY + bounds.maxY) * 0.5 - camera.y;
        double dz = (bounds.minZ + bounds.maxZ) * 0.5 - camera.z;
        double maxDistance = config.clientParticleTickDistance;
        return dx * dx + dy * dy + dz * dz < maxDistance * maxDistance;
    }
}
