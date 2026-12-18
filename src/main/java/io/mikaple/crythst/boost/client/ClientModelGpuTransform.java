package io.mikaple.crythst.boost.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.SheetedDecalTextureGenerator;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.backend.api.GpuDeviceBackend;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.frontend.FrontendGpuDevice;
import io.mikaple.crythst.boost.BoostConfig;
import io.mikaple.crythst.boost.mixin.client.FrontendGpuDeviceAccessor;
import io.mikaple.crythst.boost.mixin.client.StagedVertexBufferDrawAccessor;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.util.ARGB;
import org.joml.Matrix4f;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Experimental GPU transform for world models submitted through
 * {@code ModelFeatureRenderer}.
 *
 * <p>Minecraft builds entity and model-based block-entity geometry on the CPU
 * with the submit pose already applied. While capturing, the model is replayed
 * with an identity root pose, producing root-local vertices; the original pose
 * matrix is recorded and applied in place by a Vulkan compute pass after
 * {@code StagedVertexBuffer.upload()}.</p>
 *
 * <p>This is deliberately narrow:</p>
 * <ul>
 *   <li>covers {@code ModelFeatureRenderer} and {@code
 *       BlockModelFeatureRenderer}; custom block-entity geometry is not
 *       covered;</li>
 *   <li>only position transforms. Normals are still built with the root-local
 *       pose, so rotation-dependent lighting is not correct yet;</li>
 *   <li>submissions with a sheeted decal pose are left in world space because
 *       their UVs are computed from world positions;</li>
 *   <li>only the Vulkan RenderPearl backend, every other backend keeps the
 *       vanilla CPU path;</li>
 *   <li>enabled by default through {@code clientModelGpuTransform}; set it
 *       to false to return to the vanilla CPU pose path;</li>
 *   <li>the per-frame path is blocking, exactly like the GUI text pilot.</li>
 * </ul>
 */
public final class ClientModelGpuTransform {
    private static final Map<StagedVertexBuffer.Draw, Integer> DRAW_VERTEX_COUNTS =
            new IdentityHashMap<>();
    private static final List<ClientGpuRangeTransform.Run> RUNS = new ArrayList<>();
    /** Identity pose used by the root-local baked-quad fast path. */
    private static final PoseStack IDENTITY_POSE_STACK = new PoseStack();

    private static StagedVertexBuffer.Draw currentDraw;
    private static boolean frameActive;
    private static boolean capturing;
    private static boolean blockCapturing;
    private static boolean skipCurrent;
    private static GpuDevice checkedDevice;
    private static boolean backendSupported;
    private static boolean runtimeFailed;

    private ClientModelGpuTransform() {
    }

    /** Clears any stale capture state at the beginning of a frame prepare. */
    public static void beginFrame() {
        clearFrame();
        frameActive = true;
    }

    /** Called before a model submission is prepared. */
    public static void beginPrepare(boolean sheetedDecal) {
        capturing = frameActive && supported();
        skipCurrent = sheetedDecal;
        currentDraw = null;
    }

    /** Called when the group has chosen/created the draw for this submission. */
    public static void setCurrentDraw(StagedVertexBuffer.Draw draw) {
        if (capturing || blockCapturing) {
            currentDraw = draw;
        }
    }

    public static void beginBlockGroup() {
        blockCapturing = frameActive && supported();
        currentDraw = null;
    }

    public static void endBlockGroup() {
        blockCapturing = false;
        currentDraw = null;
    }

    /** Called after a model submission has been prepared. */
    public static void endPrepare() {
        capturing = false;
        skipCurrent = false;
        currentDraw = null;
    }

    /**
     * Redirect target for {@code Model.renderToBuffer}. Only a supported
     * backend with a valid staged draw is replayed with an identity pose and a
     * counting consumer; everything else keeps the vanilla call untouched.
     */
    public static void capture(Model<?> model, PoseStack poseStack, VertexConsumer buffer,
                               int lightCoords, int overlayCoords, int color) {
        StagedVertexBuffer.Draw draw = currentDraw;
        if (!capturing || draw == null) {
            model.renderToBuffer(poseStack, buffer, lightCoords, overlayCoords, color);
            return;
        }

        ClientGpuRangeTransform.Layout layout;
        try {
            layout = ClientGpuRangeTransform.layout(
                    ((StagedVertexBufferDrawAccessor) (Object) draw).crythstboost$format());
        } catch (Throwable t) {
            layout = null;
        }
        int startVertex = DRAW_VERTEX_COUNTS.getOrDefault(draw, 0);
        // Sorted draws use translucent index ordering computed from the
        // original CPU-space vertices. Transforming those positions after
        // sorting changes the visible order, so keep the whole draw on the
        // vanilla CPU pose path. Count it so later unsorted runs keep offsets.
        boolean sorted = ((StagedVertexBufferDrawAccessor) (Object) draw)
                .crythstboost$quadSorting() != null;
        if (layout == null || sorted) {
            // Keep draw-local counters correct even when this model's vertex
            // format cannot be transformed. Its vertices remain in world space
            // and are not added to RUNS.
            CountingConsumer fallback = new CountingConsumer(buffer);
            model.renderToBuffer(poseStack, fallback, lightCoords, overlayCoords, color);
            if (fallback.count > 0) {
                DRAW_VERTEX_COUNTS.put(draw, startVertex + fallback.count);
            }
            return;
        }

        CountingConsumer counting = new CountingConsumer(buffer);

        if (skipCurrent) {
            // Decal UVs are computed from the vertex world position. Keep the
            // vanilla pose for that run but still count its vertices so later
            // runs in the same draw get the right start offset.
            model.renderToBuffer(poseStack, counting, lightCoords, overlayCoords, color);
            if (counting.count > 0) {
                DRAW_VERTEX_COUNTS.put(draw, startVertex + counting.count);
            }
            return;
        }

        Matrix4f transform = new Matrix4f(poseStack.last().pose());
        PoseStack.Pose originalPose = poseStack.last().copy();
        // Keep the pose's normal matrix: ModelPart writes rotated normals while
        // positions stay root-local, and the GPU applies the original pose to
        // those positions. This keeps lighting/shadow direction correct.
        poseStack.last().pose().identity();
        try {
            model.renderToBuffer(poseStack, counting, lightCoords, overlayCoords, color);
        } finally {
            poseStack.last().set(originalPose);
        }

        if (counting.count == 0) {
            return;
        }
        DRAW_VERTEX_COUNTS.put(draw, startVertex + counting.count);
        RUNS.add(new ClientGpuRangeTransform.Run(draw, startVertex, counting.count,
                transform));
    }

    /**
     * Captures all quads of one block model part. Every quad in a part shares
     * the submit pose, so the whole part is recorded as a single run instead of
     * allocating a run and matrix per quad.
     */
    public static void captureBlockPart(VertexConsumer buffer, PoseStack.Pose pose,
                                        BakedQuad[] quads, QuadInstance instance,
                                        int baseTintColor, int[] tintLayers) {
        StagedVertexBuffer.Draw draw = currentDraw;
        if (!blockCapturing || draw == null) {
            for (BakedQuad quad : quads) {
                setBlockTint(instance, quad, baseTintColor, tintLayers);
                buffer.putBakedQuad(pose, quad, instance);
            }
            return;
        }

        ClientGpuRangeTransform.Layout layout;
        try {
            layout = ClientGpuRangeTransform.layout(
                    ((StagedVertexBufferDrawAccessor) (Object) draw).crythstboost$format());
        } catch (Throwable t) {
            layout = null;
        }
        int startVertex = DRAW_VERTEX_COUNTS.getOrDefault(draw, 0);
        boolean sorted = ((StagedVertexBufferDrawAccessor) (Object) draw)
                .crythstboost$quadSorting() != null;
        if (layout == null || sorted || buffer instanceof SheetedDecalTextureGenerator) {
            CountingConsumer fallback = new CountingConsumer(buffer);
            for (BakedQuad quad : quads) {
                setBlockTint(instance, quad, baseTintColor, tintLayers);
                fallback.putBakedQuad(pose, quad, instance);
            }
            if (fallback.count > 0) {
                DRAW_VERTEX_COUNTS.put(draw, startVertex + fallback.count);
            }
            return;
        }

        CountingConsumer counting = new CountingConsumer(buffer);
        for (BakedQuad quad : quads) {
            setBlockTint(instance, quad, baseTintColor, tintLayers);
            // The GPU pass applies the pose, so emit root-local vertices. The
            // block-quad fast path skips the identity matrix multiply and the
            // temporary JOML vectors that putBakedQuad allocates per vertex.
            counting.putBakedQuad(IDENTITY_POSE_STACK.last(), quad, instance);
        }
        if (counting.count == 0) {
            return;
        }
        DRAW_VERTEX_COUNTS.put(draw, startVertex + counting.count);
        RUNS.add(new ClientGpuRangeTransform.Run(draw, startVertex, counting.count,
                new Matrix4f(pose.pose())));
    }

    private static void setBlockTint(QuadInstance instance, BakedQuad quad,
                                     int baseTintColor, int[] tintLayers) {
        int tintIndex = quad.materialInfo().tintIndex();
        boolean useTintLayer = tintIndex != -1 && tintIndex < tintLayers.length;
        instance.setColor(useTintLayer
                ? ARGB.multiply(baseTintColor, tintLayers[tintIndex])
                : baseTintColor);
    }

    /**
     * Applies all recorded runs to the current staged world vertex buffer. Must
     * be called after {@code StagedVertexBuffer.upload()} and before feature
     * draws are executed.
     */
    public static void collectRuns(java.util.List<ClientGpuRangeTransform.Run> output) {
        output.addAll(RUNS);
    }

    public static void clearAfterApply() {
        clearFrame();
    }

    public static void markFailed() {
        runtimeFailed = true;
    }

    private static boolean supported() {
        if (!BoostConfig.get().clientModelGpuTransform || !ClientAutoGpuTransform.allowed()
                || runtimeFailed) {
            return false;
        }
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
        boolean supported = false;
        try {
            if (device instanceof FrontendGpuDevice) {
                GpuDeviceBackend backend =
                        ((FrontendGpuDeviceAccessor) device).crythstboost$backend();
                supported = backend instanceof VulkanDevice;
            }
        } catch (Throwable t) {
            supported = false;
        }
        checkedDevice = device;
        backendSupported = supported;
        return supported;
    }

    private static void clearFrame() {
        currentDraw = null;
        frameActive = false;
        capturing = false;
        blockCapturing = false;
        DRAW_VERTEX_COUNTS.clear();
        RUNS.clear();
    }

    /**
     * Counts vertices while forwarding every call to the real buffer builder.
     */
    private static final class CountingConsumer implements VertexConsumer {
        private final VertexConsumer delegate;
        private int count;

        private CountingConsumer(VertexConsumer delegate) {
            this.delegate = delegate;
        }

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            count++;
            delegate.addVertex(x, y, z);
            return this;
        }

        @Override
        public void addVertex(float x, float y, float z, int color, float u, float v,
                              int overlayCoords, int lightCoords,
                              float nx, float ny, float nz) {
            count++;
            delegate.addVertex(x, y, z, color, u, v, overlayCoords, lightCoords,
                    nx, ny, nz);
        }

        @Override
        public VertexConsumer setColor(int r, int g, int b, int a) {
            delegate.setColor(r, g, b, a);
            return this;
        }

        @Override
        public VertexConsumer setColor(int color) {
            delegate.setColor(color);
            return this;
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
            delegate.setUv(u, v);
            return this;
        }

        @Override
        public VertexConsumer setUv1(int u, int v) {
            delegate.setUv1(u, v);
            return this;
        }

        @Override
        public VertexConsumer setUv2(int u, int v) {
            delegate.setUv2(u, v);
            return this;
        }

        @Override
        public VertexConsumer setUv3(float u, float v) {
            delegate.setUv3(u, v);
            return this;
        }

        @Override
        public VertexConsumer setNormal(float x, float y, float z) {
            delegate.setNormal(x, y, z);
            return this;
        }

        @Override
        public VertexConsumer setLineWidth(float width) {
            delegate.setLineWidth(width);
            return this;
        }
    }
}
