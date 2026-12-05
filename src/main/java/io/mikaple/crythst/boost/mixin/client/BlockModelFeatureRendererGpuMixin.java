package io.mikaple.crythst.boost.mixin.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.VertexConsumer;
import io.mikaple.crythst.boost.client.ClientBlockModelQuadCache;
import io.mikaple.crythst.boost.client.ClientModelGpuTransform;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.feature.BlockModelFeatureRenderer;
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

    @Redirect(method = "buildGroup",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/feature/BlockModelFeatureRenderer;"
                            + "putPartQuads("
                            + "Lnet/minecraft/client/renderer/block/dispatch/BlockStateModelPart;"
                            + "Lcom/mojang/blaze3d/vertex/PoseStack$Pose;"
                            + "Lcom/mojang/blaze3d/vertex/QuadInstance;"
                            + "I[I"
                            + "Lcom/mojang/blaze3d/vertex/VertexConsumer;)V"))
    private static void crythstboost$putPartQuads(BlockStateModelPart part,
                                                   PoseStack.Pose pose,
                                                   QuadInstance instance,
                                                   int baseTintColor,
                                                   int[] tintLayers,
                                                   VertexConsumer buffer) {
        ClientBlockModelQuadCache.putPart(part, pose, instance, baseTintColor,
                tintLayers, buffer);
    }
}
