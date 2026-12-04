package io.mikaple.crythst.boost.optimization;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import net.minecraft.server.level.ServerLevel;

import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Per-level epoch for redstone-wire target caching.
 *
 * <p>Every accepted block-state write bumps {@link #epoch}. A wire stores the
 * epoch at which its target power was last computed. If the epoch is still the
 * same when the wire receives another neighbour update, no block state changed
 * since that computation, so the target power would be identical and vanilla
 * {@code updatePowerStrength} would do nothing. Skipping that recomputation is
 * a gameplay no-op.</p>
 *
 * <p>This is conservative: any write anywhere invalidates every wire, so the
 * cache never relies on a partial dependency graph. It only removes duplicate
 * recomputations between writes.</p>
 */
public final class WireUpdateCache {
    private static final Map<ServerLevel, WireUpdateCache> CACHES = new IdentityHashMap<>();
    private static final int MAX_ENTRIES = 1 << 20;

    private final Long2LongOpenHashMap lastEpoch = new Long2LongOpenHashMap();
    private long epoch = 1;

    private WireUpdateCache() {
        lastEpoch.defaultReturnValue(Long.MIN_VALUE);
    }

    public static WireUpdateCache get(ServerLevel level) {
        return CACHES.computeIfAbsent(level, ignored -> new WireUpdateCache());
    }

    public static void onBlockChanged(ServerLevel level) {
        WireUpdateCache cache = CACHES.get(level);
        if (cache != null) {
            cache.bump();
        }
    }

    public static void onChunkUnload(ServerLevel level) {
        WireUpdateCache cache = CACHES.get(level);
        if (cache != null) {
            cache.clear();
        }
    }

    public static void shutdown() {
        CACHES.clear();
    }

    public long epoch() {
        return epoch;
    }

    public boolean isFresh(long packedPos, long currentEpoch) {
        return lastEpoch.get(packedPos) == currentEpoch;
    }

    public void mark(long packedPos, long currentEpoch) {
        if (lastEpoch.size() > MAX_ENTRIES) {
            lastEpoch.clear();
        }
        lastEpoch.put(packedPos, currentEpoch);
    }

    private void bump() {
        epoch++;
        if (epoch == 0) {
            clear();
        }
    }

    private void clear() {
        lastEpoch.clear();
        epoch++;
    }
}
