package io.mikaple.crythst.boost.client;

import io.mikaple.crythst.boost.BoostConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.blockentity.AbstractSignRenderer;
import net.minecraft.client.renderer.blockentity.BannerRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityWithBoundingBoxRenderer;
import net.minecraft.client.renderer.blockentity.BrushableBlockRenderer;
import net.minecraft.client.renderer.blockentity.CopperGolemStatueBlockRenderer;
import net.minecraft.client.renderer.blockentity.LecternRenderer;
import net.minecraft.client.renderer.blockentity.ShelfRenderer;
import net.minecraft.client.renderer.blockentity.SkullBlockRenderer;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraft.util.Util;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * Optional render-state cache for block entity renderers whose extracted state
 * is static apart from light/break progress.
 *
 * <p>Minecraft creates a fresh render state and runs the renderer's
 * {@code extractRenderState} for every visible block entity every frame. For
 * signs, banners, skulls, decorated pots and similar static renderers this is
 * mostly repeated work. The cache reuses the previous state and refreshes only
 * the vanilla base fields (position, block state, type, light, break overlay)
 * on every frame. Any block entity data update invalidates the entry, and a
 * short age limit bounds stale state from mods that mutate data without calling
 * {@code setChanged()}.</p>
 */
public final class ClientBlockEntityStateCache {
    private record Entry(BlockEntityRenderState state, BlockState blockState, long extractedAt) {
    }

    private static final Map<BlockEntity, Entry> CACHE = new WeakHashMap<>();

    private ClientBlockEntityStateCache() {
    }

    public static BlockEntityRenderState tryReuse(BlockEntity blockEntity, Vec3 cameraPos,
                                                  boolean globallyRendered,
                                                  ModelFeatureRenderer.CrumblingOverlay breakProgress) {
        BoostConfig config = BoostConfig.get();
        if (!config.clientBlockEntityStateCache || config.clientBlockEntityStateCacheMillis <= 0) {
            return null;
        }
        Entry entry = CACHE.get(blockEntity);
        if (entry == null) {
            return null;
        }
        if (Util.getMillis() - entry.extractedAt > config.clientBlockEntityStateCacheMillis
                || entry.blockState != blockEntity.getBlockState()) {
            CACHE.remove(blockEntity);
            return null;
        }
        if (blockEntity.isRemoved() || !blockEntity.hasLevel()
                || !blockEntity.getType().isValid(blockEntity.getBlockState())) {
            CACHE.remove(blockEntity);
            return null;
        }

        BlockEntityRenderer<?, ?> renderer = Minecraft.getInstance()
                .getBlockEntityRenderDispatcher()
                .getRenderer(blockEntity);
        if (renderer == null || !isCacheable(renderer)
                || globallyRendered != renderer.shouldRenderOffScreen()
                || cameraPos == null
                || !shouldRender(renderer, blockEntity, cameraPos)) {
            return null;
        }

        BlockEntityRenderState.extractBase(blockEntity, entry.state, breakProgress);
        return entry.state;
    }

    public static void store(BlockEntity blockEntity, BlockEntityRenderState state) {
        BoostConfig config = BoostConfig.get();
        if (!config.clientBlockEntityStateCache || config.clientBlockEntityStateCacheMillis <= 0
                || state == null || blockEntity.isRemoved()) {
            return;
        }
        Entry existing = CACHE.get(blockEntity);
        if (existing != null && existing.state == state) {
            return;
        }
        BlockEntityRenderer<?, ?> renderer = Minecraft.getInstance()
                .getBlockEntityRenderDispatcher()
                .getRenderer(blockEntity);
        if (renderer != null && isCacheable(renderer)) {
            CACHE.put(blockEntity, new Entry(state, blockEntity.getBlockState(), Util.getMillis()));
        }
    }

    public static void invalidate(BlockEntity blockEntity) {
        if (!CACHE.isEmpty()) {
            CACHE.remove(blockEntity);
        }
    }

    public static void clear() {
        CACHE.clear();
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static boolean shouldRender(BlockEntityRenderer renderer, BlockEntity blockEntity,
                                        Vec3 cameraPos) {
        return renderer.shouldRender(blockEntity, cameraPos);
    }

    /**
     * Renderers whose extracted state is static between block-state/data
     * changes. Animated renderers must stay out: their state carries
     * partial-tick offsets or game-time progress that {@code extractBase} does
     * not refresh, so caching would freeze or stutter the animation. Pistons
     * and decorated pots are the known cases.
     */
    private static boolean isCacheable(BlockEntityRenderer<?, ?> renderer) {
        return renderer instanceof AbstractSignRenderer
                || renderer instanceof BannerRenderer
                || renderer instanceof SkullBlockRenderer
                || renderer instanceof LecternRenderer
                || renderer instanceof ShelfRenderer
                || renderer instanceof BrushableBlockRenderer
                || renderer instanceof CopperGolemStatueBlockRenderer
                || renderer instanceof BlockEntityWithBoundingBoxRenderer;
    }
}
