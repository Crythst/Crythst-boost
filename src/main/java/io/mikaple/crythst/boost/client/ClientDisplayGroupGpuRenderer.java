package io.mikaple.crythst.boost.client;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import io.mikaple.crythst.boost.BoostConfig;
import io.mikaple.crythst.boost.CrythstBoost;
import io.mikaple.crythst.boost.client.RenderTypeFeatureRendererGroupAccess;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.resources.Identifier;
import org.joml.Matrix4f;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * Draws baked display groups from persistent GPU vertex/index buffers.
 *
 * <p>While {@code CustomFeatureRenderer} prepares a baked group mesh, the CPU
 * replay into {@code StagedVertexBuffer} is skipped and a persistent draw
 * instance (mesh + root pose matrix) is recorded against the staged draw. When
 * the feature pass executes, the staged draw still runs for any vanilla
 * geometry sharing the same {@code RenderType}; the group instances are drawn
 * from their persistent buffers with a cloned entity pipeline and a small
 * custom shader that applies the group pose before vanilla-style fog and
 * lighting.</p>
 */
public final class ClientDisplayGroupGpuRenderer {
    private static final Identifier SHADER =
            Identifier.fromNamespaceAndPath(CrythstBoost.MOD_ID, "core/group_entity");
    private static final Identifier TEXT_SHADER =
            Identifier.fromNamespaceAndPath(CrythstBoost.MOD_ID, "core/group_text");
    private static final Supplier<String> VERTEX_LABEL =
            () -> "crythst display group vertices";
    private static final AtomicInteger PIPELINE_COUNTER = new AtomicInteger();
    private static final ByteBuffer PUSH_BUFFER =
            ByteBuffer.allocateDirect(64).order(ByteOrder.LITTLE_ENDIAN);

    private static final Map<StagedVertexBuffer.Draw, DrawInstances> FRAME_DRAWS =
            new IdentityHashMap<>();
    private static final Map<RenderPipeline, RenderPipeline> CUSTOM_PIPELINES =
            new IdentityHashMap<>();
    private static final Map<RenderPipeline, Boolean> UNSUPPORTED_PIPELINES =
            new IdentityHashMap<>();

    private static StagedVertexBuffer.Draw currentDraw;
    private static PreparedRenderType currentPrepared;
    private static RenderType currentRenderType;
    private static GpuDevice checkedDevice;
    private static boolean backendSupported;
    private static boolean runtimeFailed;
    private static boolean loggedPipelineFailure;
    private static boolean loggedDrawFailure;

    private ClientDisplayGroupGpuRenderer() {
    }

    /** Clears per-frame draw records at the beginning of feature preparation. */
    public static void beginFrame() {
        FRAME_DRAWS.clear();
        currentDraw = null;
        currentPrepared = null;
        currentRenderType = null;
    }

    /** Clears all transient state when baked groups are discarded. */
    public static void clear() {
        FRAME_DRAWS.clear();
        currentDraw = null;
        currentPrepared = null;
        currentRenderType = null;
    }

    /**
     * Called by the render-type group right after it selects/creates a draw for
     * a submission. The custom geometry renderer consumes this context in the
     * immediately following render call.
     */
    public static void setCurrentContext(RenderType renderType,
                                         PreparedRenderType prepared,
                                         StagedVertexBuffer.Draw draw) {
        currentRenderType = renderType;
        currentPrepared = prepared;
        currentDraw = draw;
    }

    /** Called from {@code CustomFeatureRenderer.buildGroup} when a baked mesh is rendered. */
    static boolean tryRecord(ClientDisplayGroupBake.MeshBuilder mesh, PoseStack.Pose pose) {
        BoostConfig config = BoostConfig.get();
        if (!config.clientDisplayGroupBake || !config.clientDisplayGroupGpuBuffers
                || runtimeFailed) {
            return false;
        }
        RenderType renderType = currentRenderType;
        PreparedRenderType prepared = currentPrepared;
        StagedVertexBuffer.Draw draw = currentDraw;
        if (renderType == null || prepared == null || draw == null || mesh.vertexCount() == 0) {
            return false;
        }
        boolean entityFormat = DefaultVertexFormat.ENTITY.equals(renderType.format());
        boolean textFormat = DefaultVertexFormat.POSITION_TEX_LIGHTMAP_COLOR.equals(
                renderType.format());
        if ((renderType.hasBlending() && !ClientHeadAtlas.isAtlasRenderType(renderType)
                && !textFormat)
                || renderType.isOutline()
                || renderType.primitiveTopology() != PrimitiveTopology.QUADS
                || (!entityFormat && !textFormat)) {
            return false;
        }
        if (!supported()) {
            return false;
        }
        RenderPipeline base = prepared.pipelineProvider().apply(null);
        if (base == null || customPipeline(base) == null) {
            return false;
        }
        GpuDevice device = RenderSystem.tryGetDevice();
        if (device == null || !mesh.ensureGpuMesh(device)) {
            return false;
        }

        DrawInstances entry = FRAME_DRAWS.get(draw);
        if (entry == null) {
            entry = new DrawInstances();
            FRAME_DRAWS.put(draw, entry);
        }
        Matrix4f matrix = pose.pose();
        float[] model = new float[16];
        for (int column = 0; column < 4; column++) {
            for (int row = 0; row < 4; row++) {
                model[column * 4 + row] = matrix.get(column, row);
            }
        }
        entry.instances.add(new PersistentInstance(mesh, model));
        return true;
    }

    /** Whether any draw in the given render-type group has persistent instances. */
    public static boolean hasInstancesFor(List<StagedVertexBuffer.Draw> draws) {
        if (FRAME_DRAWS.isEmpty()) {
            return false;
        }
        for (int i = 0; i < draws.size(); i++) {
            if (FRAME_DRAWS.containsKey(draws.get(i))) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasPendingDraws() {
        return !FRAME_DRAWS.isEmpty();
    }

    /** Draws all persistent group instances associated with a staged draw. */
    public static void drawInstances(RenderPass pass, PreparedRenderType prepared,
                                     StagedVertexBuffer.Draw draw) {
        DrawInstances entry = FRAME_DRAWS.get(draw);
        if (entry == null || entry.instances.isEmpty()) {
            return;
        }
        RenderPipeline base = prepared.pipelineProvider().apply(null);
        RenderPipeline pipeline = base != null ? customPipeline(base) : null;
        if (pipeline == null) {
            return;
        }
        try {
            CompiledRenderPipeline compiled =
                    RenderSystem.getCompiledPipeline(pipeline, pass.activeSubpass());
            pass.setPipeline(compiled);
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("DynamicTransforms", prepared.dynamicTransforms());
            for (PreparedRenderType.Texture texture : prepared.textures()) {
                pass.setUniform(texture.name(), texture.textureView(), texture.sampler());
            }
            for (PersistentInstance instance : entry.instances) {
                ClientDisplayGroupBake.MeshBuilder mesh = instance.mesh;
                if (!mesh.hasGpuMesh()) {
                    continue;
                }
                pass.setVertexBuffer(0, mesh.gpuVertexBuffer().slice());
                pass.setIndexBuffer(mesh.gpuIndexBuffer(), mesh.gpuIndexType());
                pass.pushConstants(writePushConstants(instance.model));
                pass.drawIndexed(mesh.gpuIndexCount(), 1, 0, 0, 0);
            }
        } catch (Throwable t) {
            runtimeFailed = true;
            if (!loggedDrawFailure) {
                loggedDrawFailure = true;
                CrythstBoost.LOGGER.error(
                        "Persistent display group draw failed; keeping the staged path", t);
            }
        }
    }

    private static ByteBuffer writePushConstants(float[] model) {
        PUSH_BUFFER.clear();
        for (int i = 0; i < 16; i++) {
            PUSH_BUFFER.putFloat(model[i]);
        }
        PUSH_BUFFER.flip();
        return PUSH_BUFFER;
    }

    private static boolean supported() {
        GpuDevice device;
        try {
            device = RenderSystem.tryGetDevice();
        } catch (Throwable t) {
            return false;
        }
        if (device == null) {
            return false;
        }
        if (device == checkedDevice) {
            return backendSupported;
        }
        checkedDevice = device;
        backendSupported = true;
        return true;
    }

    private static RenderPipeline customPipeline(RenderPipeline base) {
        RenderPipeline cached = CUSTOM_PIPELINES.get(base);
        if (cached != null) {
            return cached;
        }
        if (UNSUPPORTED_PIPELINES.containsKey(base)) {
            return null;
        }
        try {
            if (!supportsBasePipeline(base)) {
                UNSUPPORTED_PIPELINES.put(base, Boolean.TRUE);
                return null;
            }
            RenderPipeline custom = clonePipeline(base);
            CUSTOM_PIPELINES.put(base, custom);
            return custom;
        } catch (Throwable t) {
            UNSUPPORTED_PIPELINES.put(base, Boolean.TRUE);
            if (!loggedPipelineFailure) {
                loggedPipelineFailure = true;
                CrythstBoost.LOGGER.warn(
                        "Could not build persistent display group pipeline; using staged path", t);
            }
            return null;
        }
    }

    private static boolean supportsBasePipeline(RenderPipeline base) {
        if (base.pushConstantSize() != 0) {
            return false;
        }
        if (base.getPrimitiveTopology() != PrimitiveTopology.QUADS) {
            return false;
        }
        List<com.mojang.blaze3d.vertex.VertexFormat> formats = base.getVertexFormatBindings();
        if (formats.size() != 1) {
            return false;
        }
        String expectedShader;
        if (DefaultVertexFormat.ENTITY.equals(formats.get(0))) {
            expectedShader = "core/entity";
        } else if (DefaultVertexFormat.POSITION_TEX_LIGHTMAP_COLOR.equals(formats.get(0))) {
            expectedShader = "core/text";
        } else {
            return false;
        }
        List<Identifier> shaders = new ArrayList<>(base.getShaders().values());
        if (shaders.size() != 2) {
            return false;
        }
        for (Identifier shader : shaders) {
            if (!"minecraft".equals(shader.getNamespace())
                    || !expectedShader.equals(shader.getPath())) {
                return false;
            }
        }
        ShaderDefines defines = base.getShaderDefines();
        for (String flag : defines.flags()) {
            if (flag.contains("OIT") || "GLINT".equals(flag) || "DISSOLVE".equals(flag)) {
                return false;
            }
        }
        for (Map.Entry<String, String> entry : defines.values().entrySet()) {
            String key = entry.getKey();
            if (key.contains("OIT") || "GLINT".equals(key) || "DISSOLVE".equals(key)) {
                return false;
            }
            try {
                Float.parseFloat(entry.getValue());
            } catch (NumberFormatException e) {
                return false;
            }
        }
        return true;
    }

    private static RenderPipeline clonePipeline(RenderPipeline base) {
        boolean text = DefaultVertexFormat.POSITION_TEX_LIGHTMAP_COLOR.equals(
                base.getVertexFormatBindings().get(0));
        Identifier location = Identifier.fromNamespaceAndPath(CrythstBoost.MOD_ID,
                (text ? "group_text_" : "group_entity_")
                        + PIPELINE_COUNTER.getAndIncrement());
        Identifier shader = text ? TEXT_SHADER : SHADER;
        RenderPipeline.Builder builder = RenderPipeline.builder()
                .withLocation(location)
                .withVertexShader(shader)
                .withFragmentShader(shader)
                .withPushConstantSize(64);
        for (var layout : base.getBindGroupLayouts()) {
            builder.withBindGroupLayout(layout);
        }
        var formats = base.getVertexFormatBindings();
        for (int i = 0; i < formats.size(); i++) {
            builder.withVertexBinding(i, formats.get(i));
        }
        var colorTargets = base.getColorTargetStates();
        for (int i = 0; i < colorTargets.size(); i++) {
            builder.withColorTargetState(i, colorTargets.get(i));
        }
        builder.withPrimitiveTopology(base.getPrimitiveTopology())
                .withDepthStencilState(base.getDepthStencilState())
                .withPolygonMode(base.getPolygonMode())
                .withCull(base.isCull());
        ShaderDefines defines = base.getShaderDefines();
        for (String flag : defines.flags()) {
            builder.withShaderDefine(flag);
        }
        for (Map.Entry<String, String> entry : defines.values().entrySet()) {
            builder.withShaderDefine(entry.getKey(), Float.parseFloat(entry.getValue()));
        }
        return builder.build();
    }

    private record PersistentInstance(ClientDisplayGroupBake.MeshBuilder mesh, float[] model) {
    }

    private static final class DrawInstances {
        private final List<PersistentInstance> instances = new ArrayList<>();
    }
}
