package io.mikaple.crythst.boost.nativebridge;

import io.mikaple.crythst.boost.CrythstBoost;
import net.minecraft.world.ticks.LevelTicks;

import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Optional native next-tick index registry, keyed by the vanilla
 * {@link LevelTicks} instance.
 *
 * <p>Only attached when {@code nativeScheduledTicks=true}. The vanilla
 * {@code LevelChunkTicks} priority queues remain the source of truth for
 * persistence and for the final intra-tick order.</p>
 */
public final class NativeTickRegistry {
    private static final Map<LevelTicks<?>, NativeTickIndex> INDEXES = new IdentityHashMap<>();

    private NativeTickRegistry() {
    }

    public static void attach(LevelTicks<?> ticks) {
        if (ticks == null || !NativeBridge.AVAILABLE) {
            return;
        }
        if (INDEXES.containsKey(ticks)) {
            return;
        }
        try {
            INDEXES.put(ticks, new NativeTickIndex());
        } catch (Throwable t) {
            CrythstBoost.LOGGER.error("Could not attach native scheduled-tick index; "
                    + "vanilla LevelTicks scan will be used", t);
        }
    }

    public static void detach(LevelTicks<?> ticks) {
        if (ticks == null) {
            return;
        }
        NativeTickIndex index = INDEXES.remove(ticks);
        if (index != null) {
            index.destroy();
        }
    }

    public static NativeTickIndex get(LevelTicks<?> ticks) {
        return INDEXES.get(ticks);
    }

    public static int attached() {
        return INDEXES.size();
    }

    public static void shutdown() {
        for (NativeTickIndex index : INDEXES.values()) {
            index.destroy();
        }
        INDEXES.clear();
    }
}
