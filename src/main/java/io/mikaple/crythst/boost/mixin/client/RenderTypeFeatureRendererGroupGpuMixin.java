package io.mikaple.crythst.boost.mixin.client;

import com.mojang.blaze3d.vertex.VertexConsumer;
import io.mikaple.crythst.boost.client.ClientModelGpuTransform;
import io.mikaple.crythst.boost.client.ClientWorldTextGpuTransform;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.rendertype.RenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Exposes the draw chosen by a feature group right after the builder lookup.
 * The model capture code consumes it only while a model submission is being
 * prepared, so text and other feature groups are unaffected.
 */
@Mixin(targets = "net.minecraft.client.renderer.feature.RenderTypeFeatureRenderer$Group")
public abstract class RenderTypeFeatureRendererGroupGpuMixin {
    @Shadow
    private StagedVertexBuffer.Draw lastDraw;

    @Inject(method = "getVertexBuilder", at = @At("RETURN"))
    private void crythstboost$recordDraw(RenderType renderType,
                                         CallbackInfoReturnable<VertexConsumer> cir) {
        ClientModelGpuTransform.setCurrentDraw(this.lastDraw);
        ClientWorldTextGpuTransform.setCurrentDraw(this.lastDraw);
    }
}
