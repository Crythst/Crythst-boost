package io.mikaple.crythst.boost.mixin.client;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import io.mikaple.crythst.boost.client.ClientParticleTickCulling;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleGroup;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Skips ticking particles that are too far away or outside the camera frustum.
 *
 * <p>The camera state is snapshotted once per client tick by
 * {@link ClientParticleTickCulling}. This only affects invisible particles;
 * visible effects tick normally.</p>
 */
@Mixin(ParticleGroup.class)
public abstract class ParticleGroupTickDistanceMixin {
    @WrapWithCondition(method = "tickParticle", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/particle/Particle;tick()V"))
    private boolean crythstboost$shouldTick(Particle particle) {
        return ClientParticleTickCulling.shouldTick(particle);
    }
}
