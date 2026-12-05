package io.mikaple.crythst.boost.mixin.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import io.mikaple.crythst.boost.client.ClientModelGpuTransform;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Optionally replaces the CPU pose application for world model submissions
 * with a local-space render plus an in-place GPU transform.
 */
@Mixin(ModelFeatureRenderer.class)
public abstract class ModelFeatureRendererGpuMixin {
    @Inject(method = "prepareModel", at = @At("HEAD"))
    private void crythstboost$beginModel(ModelFeatureRenderer.Submit<?> submit,
                                         CallbackInfo ci) {
        ClientModelGpuTransform.beginPrepare(submit.sheetedDecalPose() != null);
    }

    @Redirect(method = "prepareModel",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/model/Model;renderToBuffer("
                            + "Lcom/mojang/blaze3d/vertex/PoseStack;"
                            + "Lcom/mojang/blaze3d/vertex/VertexConsumer;III)V"))
    private void crythstboost$renderModel(Model<?> model, PoseStack poseStack,
                                          VertexConsumer buffer, int lightCoords,
                                          int overlayCoords, int color) {
        ClientModelGpuTransform.capture(model, poseStack, buffer, lightCoords,
                overlayCoords, color);
    }

    @Inject(method = "prepareModel", at = @At("RETURN"))
    private void crythstboost$endModel(CallbackInfo ci) {
        ClientModelGpuTransform.endPrepare();
    }
}
