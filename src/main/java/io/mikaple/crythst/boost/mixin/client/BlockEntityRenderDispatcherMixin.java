package io.mikaple.crythst.boost.mixin.client;

import io.mikaple.crythst.boost.client.ClientBlockEntityCulling;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Applies Crythst Boost's additional client-side block entity culling. */
@Mixin(BlockEntityRenderDispatcher.class)
public abstract class BlockEntityRenderDispatcherMixin {
    @Shadow
    private Vec3 cameraPos;

    @Inject(method = "tryExtractRenderState", at = @At("HEAD"), cancellable = true)
    private void crythstboost$cullBlockEntity(BlockEntity blockEntity, float partialTicks,
                                              ModelFeatureRenderer.CrumblingOverlay breakProgress,
                                              boolean globallyRendered,
                                              CallbackInfoReturnable<BlockEntityRenderState> cir) {
        if (ClientBlockEntityCulling.shouldCull(blockEntity, this.cameraPos, globallyRendered)) {
            cir.setReturnValue(null);
        }
    }
}
