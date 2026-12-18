package io.mikaple.crythst.boost.mixin.client;

import io.mikaple.crythst.boost.client.ClientDisplayGroupGpuRenderer;
import io.mikaple.crythst.boost.client.ClientModelGpuTransform;
import io.mikaple.crythst.boost.client.ClientWorldTextGpuTransform;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.feature.FeatureFrameContext;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Applies the recorded world model ranges after the shared staged vertex buffer
 * has been uploaded and before the prepared feature groups are rendered.
 */
@Mixin(FeatureRenderDispatcher.class)
public abstract class FeatureRenderDispatcherModelGpuMixin {
    @Inject(method = "prepareFrameWithContext", at = @At("HEAD"))
    private void crythstboost$beginFrame(FeatureFrameContext context,
                                         SubmitNodeStorage storage,
                                         CallbackInfoReturnable<FeatureRenderDispatcher.PreparedFrame> cir) {
        ClientModelGpuTransform.beginFrame();
        ClientWorldTextGpuTransform.beginFrame();
        ClientDisplayGroupGpuRenderer.beginFrame();
    }

    @Inject(method = "prepareFrameWithContext", at = @At("RETURN"))
    private void crythstboost$applyModelTransform(FeatureFrameContext context,
                                                  SubmitNodeStorage storage,
                                                  CallbackInfoReturnable<FeatureRenderDispatcher.PreparedFrame> cir) {
        java.util.List<io.mikaple.crythst.boost.client.ClientGpuRangeTransform.Run> runs =
                new java.util.ArrayList<>();
        ClientModelGpuTransform.collectRuns(runs);
        ClientWorldTextGpuTransform.collectRuns(runs);
        if (!runs.isEmpty()) {
            try {
                io.mikaple.crythst.boost.client.ClientGpuRangeTransform.apply(
                        context.stagedVertexBuffer(), runs,
                        "/assets/crythst_boost/shaders/model_transform.spv");
            } catch (Throwable t) {
                ClientModelGpuTransform.markFailed();
                ClientWorldTextGpuTransform.markFailed();
                io.mikaple.crythst.boost.CrythstBoost.LOGGER.error(
                        "World GPU transform failed; disabling it for this device", t);
            }
        }
        ClientModelGpuTransform.clearAfterApply();
        ClientWorldTextGpuTransform.clearAfterApply();
    }
}
