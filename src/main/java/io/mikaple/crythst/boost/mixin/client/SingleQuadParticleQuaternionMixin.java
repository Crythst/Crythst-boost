package io.mikaple.crythst.boost.mixin.client;

import io.mikaple.crythst.boost.BoostConfig;
import net.minecraft.client.particle.SingleQuadParticle;
import org.joml.Quaternionf;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Reuses the facing-camera quaternion while extracting particle quads.
 *
 * <p>{@link SingleQuadParticle#extract} allocates a fresh {@link Quaternionf}
 * for every particle every frame. Extraction runs on the render thread and the
 * quaternion is only used to build the quad, so one scratch instance is enough
 * and removes a per-particle allocation from particle-heavy scenes.</p>
 */
@Mixin(SingleQuadParticle.class)
public abstract class SingleQuadParticleQuaternionMixin {
    @Unique
    private static Quaternionf crythstboost$quaternion;

    @Redirect(method = "extract", at = @At(value = "NEW", target = "org/joml/Quaternionf"))
    private static Quaternionf crythstboost$reuseQuaternion() {
        if (!BoostConfig.get().clientParticleOptimizations) {
            return new Quaternionf();
        }
        Quaternionf quaternion = crythstboost$quaternion;
        if (quaternion == null) {
            quaternion = new Quaternionf();
            crythstboost$quaternion = quaternion;
        }
        // The redirected constructor still runs on the returned instance, so it
        // is reset to identity exactly like a fresh allocation.
        return quaternion;
    }
}
