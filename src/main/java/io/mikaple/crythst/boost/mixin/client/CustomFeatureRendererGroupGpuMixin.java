package io.mikaple.crythst.boost.mixin.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import io.mikaple.crythst.boost.client.ClientDisplayGroupBake;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.feature.CustomFeatureRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Redirects baked display group submissions away from CPU vertex replay when a
 * persistent GPU mesh can be recorded for the current staged draw.
 */
@Mixin(CustomFeatureRenderer.class)
public abstract class CustomFeatureRendererGroupGpuMixin {
    @Redirect(method = "buildGroup",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/SubmitNodeCollector$"
                            + "CustomGeometryRenderer;render("
                            + "Lcom/mojang/blaze3d/vertex/PoseStack$Pose;"
                            + "Lcom/mojang/blaze3d/vertex/VertexConsumer;)V"))
    private void crythstboost$renderGroupMesh(
            SubmitNodeCollector.CustomGeometryRenderer renderer,
            PoseStack.Pose pose, VertexConsumer buffer) {
        if (renderer instanceof ClientDisplayGroupBake.BakedGeometryRenderer baked
                && baked.crythstboost$preparePersistent(pose)) {
            return;
        }
        renderer.render(pose, buffer);
    }
}
