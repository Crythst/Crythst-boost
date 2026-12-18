package io.mikaple.crythst.boost.mixin.client;

import com.mojang.renderpearl.api.commands.RenderPass;
import io.mikaple.crythst.boost.client.ClientDisplayGroupGpuRenderer;
import io.mikaple.crythst.boost.client.RenderTypeFeatureRendererGroupAccess;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.feature.FeatureFrameContext;
import net.minecraft.client.renderer.feature.RenderTypeFeatureRenderer;
import net.minecraft.client.renderer.oit.OitStage;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/**
 * Draws persistent display group instances after/alongside the staged draw of
 * the same {@code RenderType}. Groups without persistent instances keep the
 * vanilla execution path untouched.
 */
@Mixin(RenderTypeFeatureRenderer.class)
public abstract class RenderTypeFeatureRendererExecuteGpuMixin {
    @Shadow
    private List<?> groups;

    @Inject(method = "executeGroup", at = @At("HEAD"), cancellable = true)
    private void crythstboost$executeGroup(FeatureFrameContext context, OitStage oitStage,
                                           RenderPass pass, int groupIndex, List<?> submits,
                                           boolean strictlyOrdered, CallbackInfo ci) {
        if (!ClientDisplayGroupGpuRenderer.hasPendingDraws()) {
            return;
        }
        Object group = this.groups.get(groupIndex);
        if (!(group instanceof RenderTypeFeatureRendererGroupAccess access)) {
            return;
        }
        List<StagedVertexBuffer.Draw> draws = access.crythstboost$draws();
        if (!ClientDisplayGroupGpuRenderer.hasInstancesFor(draws)) {
            return;
        }
        List<PreparedRenderType> types = access.crythstboost$drawRenderTypes();
        StagedVertexBuffer staged = context.stagedVertexBuffer();
        for (int i = 0; i < draws.size(); i++) {
            StagedVertexBuffer.Draw draw = draws.get(i);
            PreparedRenderType prepared = types.get(i);
            StagedVertexBuffer.ExecuteInfo info = staged.getExecuteInfo(draw);
            if (info != null) {
                if (oitStage != null) {
                    prepared.drawFromBufferOit(info, oitStage, pass);
                } else {
                    prepared.drawFromBuffer(info, pass);
                }
            }
            ClientDisplayGroupGpuRenderer.drawInstances(pass, prepared, draw);
        }
        ci.cancel();
    }
}
