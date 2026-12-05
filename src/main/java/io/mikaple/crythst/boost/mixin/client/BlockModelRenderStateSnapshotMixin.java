package io.mikaple.crythst.boost.mixin.client;

import io.mikaple.crythst.boost.client.CrythstBlockModelSnapshot;
import it.unimi.dsi.fastutil.ints.IntList;
import net.minecraft.client.renderer.block.BlockModelRenderState;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.special.SpecialModelRenderer;
import net.minecraft.util.RandomSource;
import org.joml.Matrix4fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import java.util.List;

/** Exposes a shallow copy of a resolved block-model render state. */
@Mixin(BlockModelRenderState.class)
public abstract class BlockModelRenderStateSnapshotMixin implements CrythstBlockModelSnapshot {
    @Shadow
    private List<BlockStateModelPart> modelParts;
    @Shadow
    private Matrix4fc transformation;
    @Shadow
    private RenderType renderType;
    @Shadow
    private SpecialModelRenderer<?> specialRenderer;
    @Shadow
    private Matrix4fc specialRendererTransformation;
    @Shadow
    private IntList tintLayers;
    @Shadow
    public int blockLightCoords;
    @Shadow
    private RandomSource randomSource;

    @Override
    public void crythstboost$copyFrom(BlockModelRenderState other) {
        CrythstBlockModelSnapshot source = (CrythstBlockModelSnapshot) other;
        this.modelParts = source.crythstboost$modelParts();
        this.transformation = source.crythstboost$transformation();
        this.renderType = source.crythstboost$renderType();
        this.specialRenderer = source.crythstboost$specialRenderer();
        this.specialRendererTransformation = source.crythstboost$specialRendererTransformation();
        this.tintLayers = source.crythstboost$tintLayers();
        this.blockLightCoords = source.crythstboost$blockLightCoords();
        this.randomSource = source.crythstboost$randomSource();
    }

    @Override
    public List<BlockStateModelPart> crythstboost$modelParts() {
        return this.modelParts;
    }

    @Override
    public Matrix4fc crythstboost$transformation() {
        return this.transformation;
    }

    @Override
    public RenderType crythstboost$renderType() {
        return this.renderType;
    }

    @Override
    public SpecialModelRenderer<?> crythstboost$specialRenderer() {
        return this.specialRenderer;
    }

    @Override
    public Matrix4fc crythstboost$specialRendererTransformation() {
        return this.specialRendererTransformation;
    }

    @Override
    public IntList crythstboost$tintLayers() {
        return this.tintLayers;
    }

    @Override
    public int crythstboost$blockLightCoords() {
        return this.blockLightCoords;
    }

    @Override
    public RandomSource crythstboost$randomSource() {
        return this.randomSource;
    }
}
