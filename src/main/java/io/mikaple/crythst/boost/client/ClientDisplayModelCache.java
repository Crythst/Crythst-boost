package io.mikaple.crythst.boost.client;

import io.mikaple.crythst.boost.BoostConfig;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.MeshView;
import net.minecraft.client.renderer.block.BlockModelRenderState;
import net.minecraft.world.level.block.state.BlockState;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Shares resolved block-display models by block state.
 *
 * <p>A display's block model depends only on its {@link BlockState} and the
 * constant {@code BlockDisplayContext}, so every block display using the same
 * state can copy the same resolved model instead of running
 * {@code BlockModelResolver.update} again. Block states are interned and shared
 * by the level, so a weak-keyed map releases them with the model set.</p>
 */
public final class ClientDisplayModelCache {
    private record Entry(BlockModelRenderState model, long generation) {
    }

    private static final Map<BlockState, Entry> MODELS = new WeakHashMap<>();
    private static long generation;
    private static Field meshField;
    private static boolean meshFieldResolved;

    private ClientDisplayModelCache() {
    }

    /** Invalidates every cached model after a resource reload. */
    public static void clear() {
        MODELS.clear();
        generation++;
    }

    /**
     * Copies the shared model into {@code target}. Returns false when the block
     * state has not been resolved yet or the copy is not applicable.
     */
    public static boolean tryCopy(BlockModelRenderState target, BlockState state) {
        if (!BoostConfig.get().clientDisplayModelCache) {
            return false;
        }
        if (!(target instanceof CrythstBlockModelSnapshot snapshot)) {
            return false;
        }
        Entry entry = MODELS.get(state);
        if (entry == null || entry.generation() != generation) {
            return false;
        }
        snapshot.crythstboost$copyFrom(entry.model());
        // Fabric keeps the real geometry of mesh-based models in a private
        // MutableMesh field that the snapshot copy cannot see. Share it too so
        // isEmpty() reflects the copied model and the submit path can use it.
        copySharedMesh(entry.model(), target);
        return true;
    }

    private static void copySharedMesh(BlockModelRenderState source,
                                       BlockModelRenderState target) {
        Field field = meshField();
        if (field == null) {
            return;
        }
        try {
            field.set(target, field.get(source));
        } catch (Throwable ignored) {
            // Keep the snapshot copy; the caller falls back if it is empty.
        }
    }

    private static Field meshField() {
        if (meshFieldResolved) {
            return meshField;
        }
        meshFieldResolved = true;
        for (Field field : BlockModelRenderState.class.getDeclaredFields()) {
            if (MeshView.class.isAssignableFrom(field.getType())) {
                field.setAccessible(true);
                meshField = field;
                break;
            }
        }
        return meshField;
    }

    public static void store(BlockState state, BlockModelRenderState model) {
        if (!BoostConfig.get().clientDisplayModelCache) {
            return;
        }
        MODELS.put(state, new Entry(model, generation));
    }
}
