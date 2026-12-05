package io.mikaple.crythst.boost.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.backend.api.GpuDeviceBackend;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.frontend.FrontendGpuDevice;
import io.mikaple.crythst.boost.BoostConfig;
import io.mikaple.crythst.boost.CrythstBoost;
import io.mikaple.crythst.boost.mixin.client.FrontendGpuDeviceAccessor;
import io.mikaple.crythst.boost.mixin.client.StagedVertexBufferDrawAccessor;
import net.minecraft.client.gui.font.TextRenderable;
import net.minecraft.client.renderer.StagedVertexBuffer;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Experimental GPU transform for world text submitted through
 * {@code TextFeatureRenderer}: signs, hanging signs, maps and text displays.
 *
 * <p>This is the world-text counterpart to the GUI text pilot. It records the
 * glyph ranges while the text feature renderer builds vertices, then applies
 * the original pose in place after the shared staged vertex buffer has been
 * uploaded. Sorted (translucent) draws are left to vanilla because their index
 * order is computed from the pre-transform positions.</p>
 */
public final class ClientWorldTextGpuTransform {
    private static final String SHADER_RESOURCE =
            "/assets/crythst_boost/shaders/model_transform.spv";

    private static final Map<StagedVertexBuffer.Draw, Integer> DRAW_VERTEX_COUNTS =
            new IdentityHashMap<>();
    private static final List<ClientGpuRangeTransform.Run> RUNS = new ArrayList<>();

    private static final Matrix4f IDENTITY = new Matrix4f();
    private static StagedVertexBuffer.Draw currentDraw;
    private static GpuDevice checkedDevice;
    private static boolean backendSupported;
    private static boolean runtimeFailed;

    private ClientWorldTextGpuTransform() {
    }

    public static void beginFrame() {
        currentDraw = null;
        DRAW_VERTEX_COUNTS.clear();
        RUNS.clear();
    }

    public static void setCurrentDraw(StagedVertexBuffer.Draw draw) {
        currentDraw = draw;
    }

    public static void endCapture() {
        currentDraw = null;
    }

    public static void capture(TextRenderable renderable, Matrix4fc pose, VertexConsumer buffer,
                               int packedLightCoords, boolean flat) {
        StagedVertexBuffer.Draw draw = currentDraw;
        if (draw == null || !supported()) {
            renderable.render(pose, buffer, packedLightCoords, flat);
            return;
        }

        ClientGpuRangeTransform.Layout layout;
        try {
            layout = ClientGpuRangeTransform.layout(
                    ((StagedVertexBufferDrawAccessor) (Object) draw).crythstboost$format());
        } catch (Throwable t) {
            layout = null;
        }
        boolean sorted = ((StagedVertexBufferDrawAccessor) (Object) draw)
                .crythstboost$quadSorting() != null;
        int startVertex = DRAW_VERTEX_COUNTS.getOrDefault(draw, 0);
        if (layout == null || sorted) {
            CountingConsumer fallback = new CountingConsumer(buffer);
            renderable.render(pose, fallback, packedLightCoords, flat);
            if (fallback.count > 0) {
                DRAW_VERTEX_COUNTS.put(draw, startVertex + fallback.count);
            }
            return;
        }

        CountingConsumer counting = new CountingConsumer(buffer);
        Matrix4f transform = new Matrix4f(pose);
        renderable.render(IDENTITY, counting, packedLightCoords, flat);
        if (counting.count == 0) {
            return;
        }
        DRAW_VERTEX_COUNTS.put(draw, startVertex + counting.count);
        RUNS.add(new ClientGpuRangeTransform.Run(draw, startVertex, counting.count, transform));
    }

    public static void collectRuns(java.util.List<ClientGpuRangeTransform.Run> output) {
        output.addAll(RUNS);
    }

    public static void clearAfterApply() {
        beginFrame();
    }

    public static void markFailed() {
        runtimeFailed = true;
    }

    public static void apply(StagedVertexBuffer stagedVertexBuffer) {
        if (RUNS.isEmpty()) {
            beginFrame();
            return;
        }
        if (!supported()) {
            beginFrame();
            return;
        }
        try {
            ClientGpuRangeTransform.apply(stagedVertexBuffer, RUNS, SHADER_RESOURCE);
        } catch (Throwable t) {
            CrythstBoost.LOGGER.error("World text GPU transform failed; disabling it for this device", t);
            runtimeFailed = true;
        } finally {
            beginFrame();
        }
    }

    private static boolean supported() {
        if (!BoostConfig.get().clientTextGpuTransform || runtimeFailed) {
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
