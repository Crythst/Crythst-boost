package io.mikaple.crythst.boost.mixin.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.VertexConsumer;
import io.mikaple.crythst.boost.client.ClientModelGpuTransform;
import net.minecraft.client.renderer.feature.BlockModelFeatureRenderer;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Captures block-model quads for the shared world model GPU transform. */
@Mixin(BlockModelFeatureRenderer.class)
public abstract class BlockModelFeatureRendererGpuMixin {
    @Inject(method = "buildGroup", at = @At("HEAD"))
    private void crythstboost$beginBlockGroup(CallbackInfo ci) {
        ClientModelGpuTransform.beginBlockGroup();
    }

    @Inject(method = "buildGroup", at = @At("RETURN"))
    private void crythstboost$endBlockGroup(CallbackInfo ci) {
        ClientModelGpuTransform.endBlockGroup();
    }

    @Redirect(method = "putQuad",
            at = @At(value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/vertex/VertexConsumer;putBakedQuad("
                            + "Lcom/mojang/blaze3d/vertex/PoseStack$Pose;"
                            + "Lnet/minecraft/client/resources/model/geometry/BakedQuad;"
                            + "Lcom/mojang/blaze3d/vertex/QuadInstance;)V"))
    private static void crythstboost$captureBlockQuad(VertexConsumer buffer,
                                                      PoseStack.Pose pose,
                                                      BakedQuad quad,
                                                      QuadInstance instance) {
        ClientModelGpuTransform.captureBlockQuad(buffer, pose, quad, instance);
    }
}
