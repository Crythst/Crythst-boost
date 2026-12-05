package io.mikaple.crythst.boost.mixin.client;

import com.mojang.blaze3d.vertex.PoseStack;
import io.mikaple.crythst.boost.client.ClientDisplayGroupBake;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.DisplayEntityRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Skips per-entity submission work for members already baked into a group mesh. */
@Mixin(EntityRenderDispatcher.class)
public abstract class EntityRenderDispatcherSubmitGroupBakeMixin {
    @Inject(method = "submit", at = @At("HEAD"), cancellable = true)
    private void crythstboost$skipBakedMemberSubmit(EntityRenderState state,
                                                    CameraRenderState camera,
                                                    double x, double y, double z,
                                                    PoseStack poseStack,
                                                    SubmitNodeCollector collector,
                                                    CallbackInfo ci) {
        if (state instanceof DisplayEntityRenderState display
                && ClientDisplayGroupBake.member(display) != null) {
            ci.cancel();
        }
    }
}
