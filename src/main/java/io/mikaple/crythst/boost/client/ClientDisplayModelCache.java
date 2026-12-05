package io.mikaple.crythst.boost.client;

import io.mikaple.crythst.boost.BoostConfig;
import net.minecraft.client.renderer.block.BlockModelRenderState;
import net.minecraft.world.entity.Display;
import net.minecraft.world.level.block.state.BlockState;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * Reuses resolved block-display models while their block state is unchanged.
 *
 * <p>{@code BlockDisplayRenderer.extractRenderState} resolves the block model
 * into a fresh per-frame {@link BlockModelRenderState}. Static display models
 * (including the many pieces of one detailed build) resolve the same block
 * state every frame, so the previous result can be copied in instead.</p>
 */
public final class ClientDisplayModelCache {
    private record Entry(BlockState state, BlockModelRenderState model, long generation) {
    }

    private static final Map<Display.BlockDisplay, Entry> BLOCK = new WeakHashMap<>();

    /**
     * Render-thread current entity. The render thread is single-threaded, so no
     * thread-local is needed.
     */
    private static Display.BlockDisplay current;
    private static long generation;

    private ClientDisplayModelCache() {
    }

    public static void setCurrent(Display.BlockDisplay entity) {
        current = entity;
    }

    public static void clearCurrent() {
        current = null;
    }

    /** Invalidates every cached model after a resource reload. */
    public static void clear() {
        BLOCK.clear();
        generation++;
    }

    /**
     * Copies the cached model into {@code target} when the entity and block
     * state still match. Returns false when the caller must resolve normally.
     */
    public static boolean tryCopy(BlockModelRenderState target, BlockState state) {
        if (!BoostConfig.get().clientDisplayModelCache) {
            return false;
        }
        Display.BlockDisplay entity = current;
        if (entity == null || !(target instanceof CrythstBlockModelSnapshot snapshot)) {
            return false;
        }
        Entry entry = BLOCK.get(entity);
        if (entry == null || entry.state() != state || entry.generation() != generation) {
            return false;
        }
        snapshot.crythstboost$copyFrom(entry.model());
        return true;
    }

    public static void store(BlockState state, BlockModelRenderState model) {
        if (!BoostConfig.get().clientDisplayModelCache) {
            return;
        }
        Display.BlockDisplay entity = current;
        if (entity != null) {
            BLOCK.put(entity, new Entry(state, model, generation));
        }
    }
}
