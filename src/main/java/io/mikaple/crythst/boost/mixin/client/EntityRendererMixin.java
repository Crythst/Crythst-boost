package io.mikaple.crythst.boost.mixin.client;

import com.mojang.blaze3d.vertex.PoseStack;
import io.mikaple.crythst.boost.client.ClientTextCulling;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Skips distant entity name-tag submission after render-state extraction. */
@Mixin(EntityRenderer.class)
public abstract class EntityRendererMixin {
    @Inject(method = "submitNameDisplay("
            + "Lnet/minecraft/client/renderer/entity/state/EntityRenderState;"
            + "Lcom/mojang/blaze3d/vertex/PoseStack;"
            + "Lnet/minecraft/client/renderer/SubmitNodeCollector;"
            + "Lnet/minecraft/client/renderer/state/level/CameraRenderState;I)V",
            at = @At("HEAD"), cancellable = true)
    private void crythstboost$cullNameTag(EntityRenderState state, PoseStack poseStack,
                                          SubmitNodeCollector collector,
                                          CameraRenderState cameraRenderState,
                                          int backgroundColor,
                                          CallbackInfo ci) {
        if (ClientTextCulling.shouldCullNameTag(state)) {
            ci.cancel();
        }
    }
}
