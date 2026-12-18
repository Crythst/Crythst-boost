package io.mikaple.crythst.boost.mixin.client;

import com.mojang.blaze3d.vertex.VertexConsumer;
import io.mikaple.crythst.boost.client.ClientDisplayGroupGpuRenderer;
import io.mikaple.crythst.boost.client.ClientModelGpuTransform;
import io.mikaple.crythst.boost.client.ClientWorldTextGpuTransform;
import io.mikaple.crythst.boost.client.RenderTypeFeatureRendererGroupAccess;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import net.minecraft.client.renderer.rendertype.RenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Exposes the draw chosen by a feature group right after the builder lookup.
 * The model capture code consumes it only while a model submission is being
 * prepared, so text and other feature groups are unaffected.
 */
@Mixin(targets = "net.minecraft.client.renderer.feature.RenderTypeFeatureRenderer$Group")
public abstract class RenderTypeFeatureRendererGroupGpuMixin
        implements RenderTypeFeatureRendererGroupAccess {
    @Shadow
    private StagedVertexBuffer.Draw lastDraw;
    @Shadow
    private List<StagedVertexBuffer.Draw> draws;
    @Shadow
    private List<PreparedRenderType> drawRenderTypes;

    @Override
    public List<StagedVertexBuffer.Draw> crythstboost$draws() {
        return draws;
    }

    @Override
    public List<PreparedRenderType> crythstboost$drawRenderTypes() {
        return drawRenderTypes;
    }

    /**
     * {@code RenderType.prepare()} builds a new {@link PreparedRenderType}
     * (including a fresh {@code ScissorState}, which has identity equality and
     * a freshly mapped dynamic-transform slice) on every call. The vanilla
     * {@code getOrAddDraw} then looks it up in the per-group draw list with
     * {@code indexOf}; because the new value never equals the stored one, every
     * glyph/quad adds another draw and the list scan becomes O(n^2). Text-heavy
     * scenes spend tens of percent there.
     *
     * <p>The group is built under one model-view/scissor state, so one prepared
     * type per RenderType is enough. Returning the cached instance makes the
     * existing {@code indexOf} compare by identity and actually merge draws.</p>
     */
    @Unique
    private Map<RenderType, PreparedRenderType> crythstboost$preparedTypes;

    @Redirect(method = "getOrAddDraw", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/rendertype/RenderType;"
                    + "prepare()Lnet/minecraft/client/renderer/rendertype/PreparedRenderType;"))
    private PreparedRenderType crythstboost$cachedPrepare(RenderType renderType) {
        Map<RenderType, PreparedRenderType> cache = crythstboost$preparedTypes;
        if (cache == null) {
            cache = new HashMap<>();
            crythstboost$preparedTypes = cache;
        }
        PreparedRenderType prepared = cache.get(renderType);
        if (prepared == null) {
            prepared = renderType.prepare();
            cache.put(renderType, prepared);
        }
        return prepared;
    }

    @Inject(method = "getVertexBuilder", at = @At("RETURN"))
    private void crythstboost$recordDraw(RenderType renderType,
                                         CallbackInfoReturnable<VertexConsumer> cir) {
        ClientModelGpuTransform.setCurrentDraw(this.lastDraw);
        ClientWorldTextGpuTransform.setCurrentDraw(this.lastDraw);
        Map<RenderType, PreparedRenderType> cache = crythstboost$preparedTypes;
        ClientDisplayGroupGpuRenderer.setCurrentContext(renderType,
                cache != null ? cache.get(renderType) : null, this.lastDraw);
    }
}
