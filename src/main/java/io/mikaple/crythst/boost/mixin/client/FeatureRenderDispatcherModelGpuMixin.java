package io.mikaple.crythst.boost.mixin.client;

import io.mikaple.crythst.boost.client.ClientModelGpuTransform;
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
    }

    @Inject(method = "prepareFrameWithContext", at = @At("RETURN"))
    private void crythstboost$applyModelTransform(FeatureFrameContext context,
                                                  SubmitNodeStorage storage,
                                                  CallbackInfoReturnable<FeatureRenderDispatcher.PreparedFrame> cir) {
        ClientModelGpuTransform.apply(context.stagedVertexBuffer());
    }
}
