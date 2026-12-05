package io.mikaple.crythst.boost.mixin.client;

import io.mikaple.crythst.boost.client.ClientDisplayModelCache;
import net.minecraft.client.renderer.block.BlockModelRenderState;
import net.minecraft.client.renderer.block.BlockModelResolver;
import net.minecraft.client.renderer.block.model.BlockDisplayContext;
import net.minecraft.client.renderer.entity.DisplayRenderer;
import net.minecraft.client.renderer.entity.state.BlockDisplayEntityRenderState;
import net.minecraft.world.entity.Display;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Reuses the resolved block model of a block display while its block state is
 * unchanged, avoiding a full model resolution per display per frame.
 */
@Mixin(DisplayRenderer.BlockDisplayRenderer.class)
public abstract class BlockDisplayRendererCacheMixin {
    @Inject(method = "extractRenderState", at = @At("HEAD"))
    private void crythstboost$beginDisplay(Display.BlockDisplay entity,
                                           BlockDisplayEntityRenderState state,
                                           float partialTicks, CallbackInfo ci) {
        ClientDisplayModelCache.setCurrent(entity);
    }

    @Inject(method = "extractRenderState", at = @At("RETURN"))
    private void crythstboost$endDisplay(Display.BlockDisplay entity,
                                         BlockDisplayEntityRenderState state,
                                         float partialTicks, CallbackInfo ci) {
        ClientDisplayModelCache.clearCurrent();
    }

    @Redirect(method = "extractRenderState",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/block/BlockModelResolver;update("
                            + "Lnet/minecraft/client/renderer/block/BlockModelRenderState;"
                            + "Lnet/minecraft/world/level/block/state/BlockState;"
                            + "Lnet/minecraft/client/renderer/block/model/BlockDisplayContext;)V"))
    private static void crythstboost$reuseBlockModel(BlockModelResolver resolver,
                                                     BlockModelRenderState renderState,
                                                     BlockState blockState,
                                                     BlockDisplayContext context) {
        if (ClientDisplayModelCache.tryCopy(renderState, blockState)
                && !renderState.isEmpty()) {
            return;
        }
        // Fall back to a normal resolve if the cached model was empty or the
        // copy did not produce a renderable state.
        resolver.update(renderState, blockState, context);
        ClientDisplayModelCache.store(blockState, renderState);
    }
}
