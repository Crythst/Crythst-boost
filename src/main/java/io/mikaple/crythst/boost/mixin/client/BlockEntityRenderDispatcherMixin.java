package io.mikaple.crythst.boost.mixin.client;

import io.mikaple.crythst.boost.client.ClientBlockEntityCulling;
import io.mikaple.crythst.boost.client.ClientSignVisibilityBudget;
import io.mikaple.crythst.boost.client.ClientBlockEntityStateCache;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Applies Crythst Boost's additional client-side block entity culling. */
@Mixin(BlockEntityRenderDispatcher.class)
public abstract class BlockEntityRenderDispatcherMixin {
    @Shadow
    private Vec3 cameraPos;

    @Inject(method = "tryExtractRenderState", at = @At("HEAD"), cancellable = true)
    private void crythstboost$cullOrReuse(BlockEntity blockEntity, float partialTicks,
                                          ModelFeatureRenderer.CrumblingOverlay breakProgress,
                                          boolean globallyRendered,
                                          CallbackInfoReturnable<BlockEntityRenderState> cir) {
        if (!globallyRendered && blockEntity instanceof SignBlockEntity) {
            if (ClientSignVisibilityBudget.isBudgetActive()) {
                // The budget already excludes blank signs, so one identity
                // lookup is enough on this hot path.
                if (!ClientSignVisibilityBudget.allows(blockEntity)) {
                    cir.setReturnValue(null);
                    return;
                }
            } else if (ClientSignVisibilityBudget.hasNoText(blockEntity)) {
                cir.setReturnValue(null);
                return;
            }
        }
        if (ClientBlockEntityCulling.shouldCull(blockEntity, this.cameraPos, globallyRendered)) {
            cir.setReturnValue(null);
            return;
        }
        BlockEntityRenderState cached = ClientBlockEntityStateCache.tryReuse(
                blockEntity, this.cameraPos, globallyRendered, breakProgress);
        if (cached != null) {
            cir.setReturnValue(cached);
        }
    }

    @Inject(method = "tryExtractRenderState", at = @At("RETURN"))
    private void crythstboost$storeRenderState(BlockEntity blockEntity, float partialTicks,
                                               ModelFeatureRenderer.CrumblingOverlay breakProgress,
                                               boolean globallyRendered,
                                               CallbackInfoReturnable<BlockEntityRenderState> cir) {
        ClientBlockEntityStateCache.store(blockEntity, cir.getReturnValue());
    }

    @Inject(method = "onResourceManagerReload", at = @At("HEAD"))
    private void crythstboost$clearCache(ResourceManager resourceManager, CallbackInfo ci) {
        ClientBlockEntityStateCache.clear();
        ClientBlockEntityCulling.clear();
    }
}
