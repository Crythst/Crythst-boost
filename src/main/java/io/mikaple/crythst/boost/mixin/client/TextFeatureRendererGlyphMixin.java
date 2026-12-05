package io.mikaple.crythst.boost.mixin.client;

import com.mojang.blaze3d.vertex.VertexConsumer;
import io.mikaple.crythst.boost.client.ClientWorldTextGpuTransform;
import net.minecraft.client.gui.font.TextRenderable;
import org.joml.Matrix4fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Captures world text glyph ranges before the staged buffer is uploaded. */
@Mixin(targets = "net.minecraft.client.renderer.feature.TextFeatureRenderer$GlyphRenderer")
public abstract class TextFeatureRendererGlyphMixin {
    @Redirect(method = "acceptRenderable",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/gui/font/TextRenderable;render("
                            + "Lorg/joml/Matrix4fc;"
                            + "Lcom/mojang/blaze3d/vertex/VertexConsumer;IZ)V"))
    private void crythstboost$captureWorldText(TextRenderable renderable, Matrix4fc pose,
                                                VertexConsumer buffer, int lightCoords,
                                                boolean flat) {
        ClientWorldTextGpuTransform.capture(renderable, pose, buffer, lightCoords, flat);
    }

    @Inject(method = "acceptRenderable", at = @At("RETURN"))
    private void crythstboost$endWorldText(TextRenderable renderable, CallbackInfo ci) {
        ClientWorldTextGpuTransform.endCapture();
    }
}
