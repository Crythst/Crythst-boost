package io.mikaple.crythst.boost.mixin.client;

import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;

import java.util.List;

/** Read access to the draws prepared by one {@code RenderTypeFeatureRenderer.Group}. */
public interface RenderTypeFeatureRendererGroupAccess {
    List<StagedVertexBuffer.Draw> crythstboost$draws();

    List<PreparedRenderType> crythstboost$drawRenderTypes();
}
