package io.mikaple.crythst.boost.optimization;

import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;

import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Per-level, section-granular cache for redstone-wire target power.
 *
 * <p>Every block write bumps the version of its 16x16x16 section. A wire's
 * target depends only on blocks within a small radius, so its cache signature
 * is built from the 3x3x3 sections around it. If those section versions are
 * unchanged since the target was computed, every block state the target depends
 * on is unchanged and the cached target can be used directly.</p>
 *
 * <p>This is stronger than a global write epoch (a write on the other side of
 * the world does not invalidate the wire), but still conservative: any write in
 * the neighbouring sections invalidates the wire. The cache only removes
 * repeated recomputation in unchanged areas.</p>
 */
public final class WireUpdateCache {
    private static final Map<ServerLevel, WireUpdateCache> CACHES = new IdentityHashMap<>();
    private static final int MAX_ENTRIES = 1 << 20;

    private final Long2LongOpenHashMap sectionVersions = new Long2LongOpenHashMap();
    private final Long2LongOpenHashMap targetSignatures = new Long2LongOpenHashMap();
    private final Long2ByteOpenHashMap targetPowers = new Long2ByteOpenHashMap();

    private WireUpdateCache() {
        sectionVersions.defaultReturnValue(0L);
        targetSignatures.defaultReturnValue(Long.MIN_VALUE);
        targetPowers.defaultReturnValue((byte) -1);
    }

    public static WireUpdateCache get(ServerLevel level) {
        return CACHES.computeIfAbsent(level, ignored -> new WireUpdateCache());
    }

    public static void onBlockChanged(ServerLevel level, BlockPos pos) {
        WireUpdateCache cache = CACHES.get(level);
        if (cache != null) {
            cache.bumpSection(pos);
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

    /** Returns the cached target, or -1 on a miss. */
    public int getTarget(BlockPos pos, long signature) {
        long packed = pos.asLong();
        if (targetSignatures.get(packed) != signature) {
            return -1;
        }
        return targetPowers.get(packed);
    }

    public void putTarget(BlockPos pos, long signature, int target) {
        if (targetSignatures.size() > MAX_ENTRIES) {
            clear();
        }
        long packed = pos.asLong();
        targetSignatures.put(packed, signature);
        targetPowers.put(packed, (byte) target);
    }

    private void bumpSection(BlockPos pos) {
        long key = SectionPos.asLong(
                SectionPos.blockToSectionCoord(pos.getX()),
                SectionPos.blockToSectionCoord(pos.getY()),
                SectionPos.blockToSectionCoord(pos.getZ()));
        sectionVersions.addTo(key, 1L);
    }

    public long signature(BlockPos pos) {
        int sx = SectionPos.blockToSectionCoord(pos.getX());
        int sy = SectionPos.blockToSectionCoord(pos.getY());
        int sz = SectionPos.blockToSectionCoord(pos.getZ());
        long signature = 0x9E3779B97F4A7C15L;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    long version = sectionVersions.get(SectionPos.asLong(sx + dx, sy + dy, sz + dz));
                    signature ^= version + 0x9E3779B97F4A7C15L + (signature << 6) + (signature >>> 2);
                }
            }
        }
        return signature;
    }

    private void clear() {
        sectionVersions.clear();
        targetSignatures.clear();
        targetPowers.clear();
    }
}
