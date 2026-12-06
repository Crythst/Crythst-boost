package io.mikaple.crythst.boost.mixin.client;

import io.mikaple.crythst.boost.BoostConfig;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.util.Map;
import java.util.function.Function;

/**
 * Caches the last particle layer's storage while building a frame's particle
 * render state.
 *
 * <p>{@link QuadParticleRenderState#add} resolves the per-layer storage with a
 * {@code Map.computeIfAbsent} for every particle. Particles are submitted per
 * group, so consecutive particles almost always use the same {@code Layer}
 * instance; remembering the last lookup removes one hash-map operation (and the
 * lambda capture) from each particle.</p>
 */
@Mixin(QuadParticleRenderState.class)
public abstract class QuadParticleRenderStateStorageMixin {
    @Unique
    private Object crythstboost$lastLayer;
    @Unique
    private Object crythstboost$lastStorage;

    @SuppressWarnings("unchecked")
    @Redirect(method = "add", at = @At(value = "INVOKE",
            target = "Ljava/util/Map;computeIfAbsent(Ljava/lang/Object;"
                    + "Ljava/util/function/Function;)Ljava/lang/Object;"))
    private Object crythstboost$cachedStorage(Map<Object, Object> map, Object key,
                                              Function<Object, Object> mappingFunction) {
        if (!BoostConfig.get().clientParticleOptimizations) {
            return map.computeIfAbsent(key, mappingFunction);
        }
        if (key == crythstboost$lastLayer) {
            return crythstboost$lastStorage;
        }
        Object storage = map.computeIfAbsent(key, mappingFunction);
        crythstboost$lastLayer = key;
        crythstboost$lastStorage = storage;
        return storage;
    }
}
