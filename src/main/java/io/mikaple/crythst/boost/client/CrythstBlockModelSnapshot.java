package io.mikaple.crythst.boost.client;

import it.unimi.dsi.fastutil.ints.IntList;
import net.minecraft.client.renderer.block.BlockModelRenderState;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.special.SpecialModelRenderer;
import net.minecraft.util.RandomSource;
import org.joml.Matrix4fc;

import java.util.List;

/**
 * Implemented by {@link BlockModelRenderState} through a mixin so a resolved
 * block display model can be copied into a fresh per-frame render state without
 * re-running model resolution.
 */
public interface CrythstBlockModelSnapshot {
    void crythstboost$copyFrom(BlockModelRenderState other);

    List<BlockStateModelPart> crythstboost$modelParts();

    Matrix4fc crythstboost$transformation();

    RenderType crythstboost$renderType();

    SpecialModelRenderer<?> crythstboost$specialRenderer();

    Matrix4fc crythstboost$specialRendererTransformation();

    IntList crythstboost$tintLayers();

    int crythstboost$blockLightCoords();

    RandomSource crythstboost$randomSource();
}
