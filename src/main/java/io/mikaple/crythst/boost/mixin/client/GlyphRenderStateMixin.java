package io.mikaple.crythst.boost.mixin.client;

import com.mojang.blaze3d.vertex.VertexConsumer;
import io.mikaple.crythst.boost.client.ClientTextGpuTransform;
import net.minecraft.client.gui.font.TextRenderable;
import net.minecraft.client.renderer.state.gui.GlyphRenderState;
import org.joml.Matrix4fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Optionally replaces the CPU pose application for GUI/HUD glyphs with a local
 * space render plus an in-place GPU transform.
 */
@Mixin(GlyphRenderState.class)
public abstract class GlyphRenderStateMixin {
    @Redirect(method = "buildVertices",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/gui/font/TextRenderable;render("
                            + "Lorg/joml/Matrix4fc;"
                            + "Lcom/mojang/blaze3d/vertex/VertexConsumer;IZ)V"))
    private void crythstboost$renderText(TextRenderable renderable, Matrix4fc pose,
                                         VertexConsumer buffer, int packedLightCoords,
                                         boolean flat) {
        ClientTextGpuTransform.capture(renderable, pose, buffer, packedLightCoords, flat);
    }
}
