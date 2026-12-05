package io.mikaple.crythst.boost.mixin.client;

import io.mikaple.crythst.boost.BoostConfig;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Comparator;

/**
 * Groups block entity states by type before submission.
 *
 * <p>26.3 already groups the actual draw data by RenderType in
 * {@code SubmitNodeStorage}/{@code RenderTypeFeatureRenderer}; this extra
 * grouping only keeps renderer/type lookups local and leaves the stable order
 * inside one block entity type intact.</p>
 */
@Mixin(LevelExtractor.class)
public abstract class LevelExtractorMixin {
    @Inject(method = "extractVisibleBlockEntities", at = @At("RETURN"))
    private void crythstboost$batchBlockEntityStates(Camera camera, float partialTick,
                                                     LevelRenderState levelRenderState,
                                                     CallbackInfo ci) {
        if (BoostConfig.get().clientBlockEntityTypeBatching) {
            levelRenderState.blockEntityRenderStates.sort(
                    Comparator.comparingInt(state -> System.identityHashCode(state.blockEntityType)));
        }
    }
}
