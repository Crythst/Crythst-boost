package io.mikaple.crythst.boost.mixin.client;

import io.mikaple.crythst.boost.client.ClientParticleTickCulling;
import io.mikaple.crythst.boost.client.ParticleEngineCountAccessor;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.core.particles.ParticleLimit;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Optional;
import java.util.Queue;

/**
 * Serializes particle registration while particle ticking runs on worker
 * threads.
 *
 * <p>Parallel ticking can spawn new particles from several threads. The vanilla
 * {@code add} reads/updates {@code trackedParticleCounts} and appends to the
 * non-concurrent {@code particlesToAdd} queue, so concurrent calls would race.
 * The whole method is short and only runs when a particle is spawned, so a
 * single engine lock is cheaper than making every structure concurrent.</p>
 */
@Mixin(ParticleEngine.class)
public abstract class ParticleEngineAddMixin implements ParticleEngineCountAccessor {
    @Shadow
    private Queue<Particle> particlesToAdd;

    @Shadow
    private boolean hasSpaceInParticleLimit(ParticleLimit limit) {
        throw new AssertionError();
    }

    @Shadow
    protected void updateCount(ParticleLimit limit, int amount) {
        throw new AssertionError();
    }

    @Override
    public void crythstboost$updateCount(ParticleLimit limit, int amount) {
        updateCount(limit, amount);
    }

    @Inject(method = "tick", at = @At("HEAD"))
    private void crythstboost$beginParticleCulling(CallbackInfo ci) {
        ClientParticleTickCulling.begin();
    }

    @Overwrite
    public void add(Particle particle) {
        synchronized (this) {
            final Optional<ParticleLimit> limit = particle.getParticleLimit();
            if (limit.isPresent()) {
                if (hasSpaceInParticleLimit(limit.get())) {
                    particlesToAdd.add(particle);
                    updateCount(limit.get(), 1);
                }
            } else {
                particlesToAdd.add(particle);
            }
        }
    }
}
