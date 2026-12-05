package io.mikaple.crythst.boost.mixin.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.VertexConsumer;
import io.mikaple.crythst.boost.client.ClientItemQuadRenderer;
import net.minecraft.client.renderer.feature.ItemFeatureRenderer;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Replaces vanilla's allocating baked-quad emission for world items. */
@Mixin(ItemFeatureRenderer.class)
public abstract class ItemFeatureRendererQuadMixin {
    @Redirect(method = "prepareMainSubmit",
            at = @At(value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/vertex/VertexConsumer;putBakedQuad("
                            + "Lcom/mojang/blaze3d/vertex/PoseStack$Pose;"
                            + "Lnet/minecraft/client/resources/model/geometry/BakedQuad;"
                            + "Lcom/mojang/blaze3d/vertex/QuadInstance;)V"))
    private static void crythstboost$putMainQuad(VertexConsumer buffer,
                                                 PoseStack.Pose pose,
                                                 BakedQuad quad,
                                                 QuadInstance instance) {
        ClientItemQuadRenderer.putBakedQuad(buffer, pose, quad, instance);
    }

    @Redirect(method = "prepareOutlineSubmit",
            at = @At(value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/vertex/VertexConsumer;putBakedQuad("
                            + "Lcom/mojang/blaze3d/vertex/PoseStack$Pose;"
                            + "Lnet/minecraft/client/resources/model/geometry/BakedQuad;"
                            + "Lcom/mojang/blaze3d/vertex/QuadInstance;)V"))
    private static void crythstboost$putOutlineQuad(VertexConsumer buffer,
                                                    PoseStack.Pose pose,
                                                    BakedQuad quad,
                                                    QuadInstance instance) {
        ClientItemQuadRenderer.putBakedQuad(buffer, pose, quad, instance);
    }
}
