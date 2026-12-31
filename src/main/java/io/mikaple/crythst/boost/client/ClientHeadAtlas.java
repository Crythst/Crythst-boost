package io.mikaple.crythst.boost.client;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import io.mikaple.crythst.boost.CrythstBoost;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.ExternalTextureProvider;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.resources.Identifier;
import org.joml.Vector4f;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Shared atlas for player-head skins used by baked display groups.
 *
 * <p>Player heads in a mosaic typically each have a different skin texture, so
 * keeping one RenderType per skin turns a group into thousands of draws. Head
 * geometry only samples the 32x16 head region (at the top-left of a 64x64
 * player skin), so many skins can share one fixed RGBA atlas. Each skin is
 * copied into an atlas tile with a small render pass, and head geometry is
 * rewritten to sample the tile; the whole group then draws with a single
 * {@code entityTranslucent(atlas)} RenderType.</p>
 */
public final class ClientHeadAtlas {
    private static final int ATLAS_WIDTH = 4096;
    private static final int ATLAS_HEIGHT = 2048;
    private static final int TILE_WIDTH = 64;
    private static final int TILE_HEIGHT = 16;
    private static final int TILES_PER_ROW = ATLAS_WIDTH / TILE_WIDTH;
    private static final int MAX_TILES = (ATLAS_WIDTH / TILE_WIDTH)
            * (ATLAS_HEIGHT / TILE_HEIGHT);
    private static final float SKIN_TEXELS = 64.0f;

    private static final Identifier ATLAS_ID = Identifier.fromNamespaceAndPath(
            CrythstBoost.MOD_ID, "dynamic/head_atlas");
    private static final Identifier BLIT_SHADER = Identifier.fromNamespaceAndPath(
            CrythstBoost.MOD_ID, "core/head_atlas_blit");
    private static final Identifier BLIT_PIPELINE_ID = Identifier.fromNamespaceAndPath(
            CrythstBoost.MOD_ID, "head_atlas_blit");
    private static final RenderPassLayout ATLAS_LAYOUT =
            RenderPassLayout.simple("crythst_head_atlas", GpuFormat.RGBA8_UNORM, 1);

    private static final Map<GpuTextureView, Tile> TILES = new IdentityHashMap<>();
    private static final List<PendingBlit> PENDING = new ArrayList<>();
    private static final ByteBuffer PUSH = ByteBuffer.allocateDirect(32)
            .order(ByteOrder.LITTLE_ENDIAN);

    private static GpuDevice device;
    private static GpuTexture texture;
    private static GpuTextureView view;
    private static GpuSampler sampler;
    private static RenderType renderType;
    private static final java.util.EnumMap<Font.DisplayMode, RenderType> TEXT_RENDER_TYPES =
            new java.util.EnumMap<>(Font.DisplayMode.class);
    private static RenderPipeline pipeline;
    private static CompiledRenderPipeline compiledPipeline;
    private static int nextTile;
    private static boolean disabled;
    private static boolean initialized;
    private static boolean loggedFailure;

    private ClientHeadAtlas() {
    }

    public static boolean isUsable() {
        return !disabled;
    }

    public static void beginBatch() {
        PENDING.clear();
    }

    /** Invalidates tiles and GPU resources; the next bake rebuilds the atlas. */
    public static void reset() {
        TILES.clear();
        PENDING.clear();
        nextTile = 0;
        if (!initialized) {
            return;
        }
        try {
            Minecraft.getInstance().getTextureManager().release(ATLAS_ID);
        } catch (Throwable ignored) {
        }
        try {
            if (view != null) {
                view.close();
            }
        } catch (Throwable ignored) {
        }
        try {
            if (texture != null) {
                texture.close();
            }
        } catch (Throwable ignored) {
        }
        view = null;
        texture = null;
        sampler = null;
        renderType = null;
        pipeline = null;
        compiledPipeline = null;
        device = null;
        initialized = false;
        disabled = false;
    }

    public static boolean isInitialized() {
        return initialized;
    }

    public static RenderType renderType() {
        if (renderType == null) {
            renderType = RenderTypes.entityTranslucent(ATLAS_ID);
        }
        return renderType;
    }

    /**
     * Text-layout RenderType sampling the same skin atlas. Text glyphs keep
     * their original lightmap and fog pipeline while all player-head sprites
     * share one atlas texture.
     */
    public static RenderType textRenderType(Font.DisplayMode mode) {
        RenderType cached = TEXT_RENDER_TYPES.get(mode);
        if (cached != null) {
            return cached;
        }
        RenderType created = switch (mode) {
            case NORMAL -> RenderTypes.text(ATLAS_ID);
            case SEE_THROUGH -> RenderTypes.textSeeThrough(ATLAS_ID);
            case POLYGON_OFFSET -> RenderTypes.textPolygonOffset(ATLAS_ID);
        };
        TEXT_RENDER_TYPES.put(mode, created);
        return created;
    }

    /** Whether this is one of the shared skin-atlas RenderTypes. */
    public static boolean isAtlasRenderType(RenderType type) {
        if (type == null) {
            return false;
        }
        if (type == renderType) {
            return true;
        }
        for (Font.DisplayMode mode : Font.DisplayMode.values()) {
            if (type == textRenderType(mode)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Assigns and queues a tile for the given 64x64 player skin texture.
     * Returns null when the atlas is unavailable or full, in which case the
     * caller falls back to the skin's original RenderType.
     */
    public static Tile tileFor(GpuTextureView sourceView, GpuSampler sourceSampler,
                               Identifier sourceId) {
        if (sourceView == null || sourceView.isClosed()) {
            return null;
        }
        Tile existing = TILES.get(sourceView);
        if (existing != null) {
            return existing;
        }
        if (!ensureReady()) {
            return null;
        }
        if (nextTile >= MAX_TILES) {
            return null;
        }
        if (sourceView.texture() != null
                && (sourceView.getWidth(0) < TILE_WIDTH
                || sourceView.getHeight(0) < TILE_HEIGHT)) {
            return null;
        }
        int index = nextTile++;
        double x = (index % TILES_PER_ROW) * (double) TILE_WIDTH;
        double y = (index / TILES_PER_ROW) * (double) TILE_HEIGHT;
        Tile tile = new Tile((int) x, (int) y);
        TILES.put(sourceView, tile);
        PENDING.add(new PendingBlit(sourceView, sourceSampler, tile));
        return tile;
    }

    /** Issues all queued tile copies in one render pass. */
    public static boolean finishBatch() {
        if (PENDING.isEmpty()) {
            return !disabled;
        }
        if (!ensureReady() || compiledPipeline == null) {
            PENDING.clear();
            return false;
        }
        try {
            RenderPassDescriptor.Builder descriptor = RenderPassDescriptor.builder(
                    () -> "Crythst head atlas", ATLAS_LAYOUT);
            descriptor.withAttachmentDontLoad(view);
            RenderPassDescriptor built = descriptor.build();
            int copied = PENDING.size();
            try (RenderPass pass = device.createCommandEncoder().createRenderPass(built)) {
                pass.setPipeline(compiledPipeline);
                for (PendingBlit blit : PENDING) {
                    pass.setUniform("Sampler0", blit.sourceView, blit.sourceSampler);
                    pass.pushConstants(pushRect(blit.tile));
                    pass.draw(6, 1, 0, 0);
                }
            }
            PENDING.clear();
            CrythstBoost.LOGGER.info("Display head atlas: copied {} skins (tiles={})",
                    copied, nextTile);
            return true;
        } catch (Throwable t) {
            PENDING.clear();
            disabled = true;
            if (!loggedFailure) {
                loggedFailure = true;
                CrythstBoost.LOGGER.warn(
                        "Could not build display head skin atlas; keeping per-skin draws", t);
            }
            return false;
        }
    }

    private static boolean ensureReady() {
        if (disabled) {
            return false;
        }
        if (initialized) {
            return compiledPipeline != null;
        }
        initialized = true;
        try {
            device = RenderSystem.getDevice();
            texture = device.createTexture(() -> "Crythst head skin atlas",
                    GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_RENDER_ATTACHMENT
                            | GpuTexture.USAGE_COPY_DST,
                    GpuFormat.RGBA8_UNORM, ATLAS_WIDTH, ATLAS_HEIGHT, 1, 1);
            view = device.createTextureView(texture);
            sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
            TextureResources resources = new TextureResources(texture, view, sampler);
            Minecraft.getInstance().getTextureManager().registerProvider(ATLAS_ID,
                    new ExternalTextureProvider(resources));
            renderType = RenderTypes.entityTranslucent(ATLAS_ID);

            pipeline = RenderPipeline.builder()
                    .withLocation(BLIT_PIPELINE_ID)
                    .withVertexShader(BLIT_SHADER)
                    .withFragmentShader(BLIT_SHADER)
                    .withBindGroupLayout(net.minecraft.client.renderer.BindGroupLayouts.SAMPLER0)
                    .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                    .withColorTargetState(ColorTargetState.DEFAULT)
                    .withDepthStencilState(Optional.empty())
                    .withCull(false)
                    .withPushConstantSize(32)
                    .build();
            compiledPipeline = RenderSystem.getCompiledPipeline(pipeline, ATLAS_LAYOUT.subpass(0));
            if (compiledPipeline == null || compiledPipeline.isClosed()) {
                throw new IllegalStateException("Atlas blit pipeline failed to compile");
            }
            return true;
        } catch (Throwable t) {
            disabled = true;
            compiledPipeline = null;
            if (!loggedFailure) {
                loggedFailure = true;
                CrythstBoost.LOGGER.warn(
                        "Could not initialize display head skin atlas; keeping per-skin draws", t);
            }
            return false;
        }
    }

    private static ByteBuffer pushRect(Tile tile) {
        PUSH.clear();
        // Destination rect in atlas UV space.
        PUSH.putFloat((float) tile.x / ATLAS_WIDTH);
        PUSH.putFloat((float) tile.y / ATLAS_HEIGHT);
        PUSH.putFloat((float) TILE_WIDTH / ATLAS_WIDTH);
        PUSH.putFloat((float) TILE_HEIGHT / ATLAS_HEIGHT);
        // Source rect: top 64x16 of a 64x64 player skin (head + hat layers).
        PUSH.putFloat(0.0f);
        PUSH.putFloat(0.0f);
        PUSH.putFloat(TILE_WIDTH / SKIN_TEXELS);
        PUSH.putFloat(TILE_HEIGHT / SKIN_TEXELS);
        PUSH.flip();
        return PUSH;
    }

    /** Maps a player-skin head vertex consumer onto one atlas tile. */
    public static VertexConsumer wrap(VertexConsumer delegate, Tile tile) {
        return new AtlasVertexConsumer(delegate, tile);
    }

    public static final class Tile {
        public final int x;
        public final int y;

        private Tile(int x, int y) {
            this.x = x;
            this.y = y;
        }
    }

    private record PendingBlit(GpuTextureView sourceView, GpuSampler sourceSampler, Tile tile) {
    }

    /** Forwards vertex calls after remapping skin UVs into the atlas tile. */
    private static final class AtlasVertexConsumer implements VertexConsumer {
        private final VertexConsumer delegate;
        private final float minU;
        private final float minV;
        private final float scaleU;
        private final float scaleV;

        private AtlasVertexConsumer(VertexConsumer delegate, Tile tile) {
            this.delegate = delegate;
            this.minU = (float) tile.x / ATLAS_WIDTH;
            this.minV = (float) tile.y / ATLAS_HEIGHT;
            this.scaleU = SKIN_TEXELS / ATLAS_WIDTH;
            this.scaleV = SKIN_TEXELS / ATLAS_HEIGHT;
        }

        private float mapU(float u) {
            return minU + u * scaleU;
        }

        private float mapV(float v) {
            return minV + v * scaleV;
        }

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            return delegate.addVertex(x, y, z);
        }

        @Override
        public void addVertex(float x, float y, float z, int color,
                              float u, float v, int overlayCoords,
                              int lightCoords, float nx, float ny, float nz) {
            delegate.addVertex(x, y, z, color, mapU(u), mapV(v),
                    overlayCoords, lightCoords, nx, ny, nz);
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
            delegate.setUv(mapU(u), mapV(v));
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
