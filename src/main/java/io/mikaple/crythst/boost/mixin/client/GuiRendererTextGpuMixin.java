package io.mikaple.crythst.boost.mixin.client;

import com.mojang.blaze3d.vertex.VertexConsumer;
import io.mikaple.crythst.boost.client.ClientTextGpuTransform;
import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.renderer.StagedVertexBuffer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Records which staged draw receives a GUI element and applies the text pass. */
@Mixin(GuiRenderer.class)
public abstract class GuiRendererTextGpuMixin {
    @Shadow
    @Final
    private StagedVertexBuffer vertexBuffer;

    @Redirect(method = "addElementToMesh",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/StagedVertexBuffer;getVertexBuilder("
                            + "Lnet/minecraft/client/renderer/StagedVertexBuffer$Draw;)"
                            + "Lcom/mojang/blaze3d/vertex/VertexConsumer;"))
    private VertexConsumer crythstboost$captureDraw(StagedVertexBuffer staged,
                                                    StagedVertexBuffer.Draw draw) {
        ClientTextGpuTransform.beginElement(draw);
        return staged.getVertexBuilder(draw);
    }

    @Inject(method = "addElementToMesh", at = @At("RETURN"))
    private void crythstboost$clearDraw(CallbackInfo ci) {
        ClientTextGpuTransform.endElement();
    }

    @Inject(method = "draw", at = @At("HEAD"))
    private void crythstboost$applyTextTransform(CallbackInfo ci) {
        ClientTextGpuTransform.apply(this.vertexBuffer);
    }
}
