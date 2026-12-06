package io.mikaple.crythst.boost.client;

import net.minecraft.core.particles.ParticleLimit;

/** Exposes the engine's protected particle-limit counter adjustment. */
public interface ParticleEngineCountAccessor {
    void crythstboost$updateCount(ParticleLimit limit, int amount);
}
