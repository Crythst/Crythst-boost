package io.mikaple.crythst.boost.mixin.client;

import com.mojang.blaze3d.vertex.PoseStack;
import io.mikaple.crythst.boost.client.ClientDisplayGroupBake;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.DisplayRenderer;
import net.minecraft.client.renderer.entity.state.DisplayEntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Suppresses baked group members and emits the merged mesh at the root. */
@Mixin(DisplayRenderer.class)
public abstract class DisplayRendererGroupBakeMixin {
    @Inject(method = "submit", at = @At("HEAD"), cancellable = true)
    private void crythstboost$suppressMember(DisplayEntityRenderState state,
                                             PoseStack poseStack,
                                             SubmitNodeCollector collector,
                                             CameraRenderState camera,
                                             CallbackInfo ci) {
        if (ClientDisplayGroupBake.member(state) != null) {
            ci.cancel();
        }
    }

    @Inject(method = "submit", at = @At("TAIL"))
    private void crythstboost$emitGroup(DisplayEntityRenderState state,
                                        PoseStack poseStack,
                                        SubmitNodeCollector collector,
                                        CameraRenderState camera,
                                        CallbackInfo ci) {
        ClientDisplayGroupBake.BakedGroup bake = ClientDisplayGroupBake.root(state);
        if (bake == null) {
            return;
        }
        poseStack.pushPose();
        poseStack.rotate(bake.rootOrientation());
        bake.submit(collector, poseStack);
        poseStack.popPose();
    }
}
