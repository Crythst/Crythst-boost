package io.mikaple.crythst.boost.api;

import io.mikaple.crythst.boost.BoostServer;
import io.mikaple.crythst.boost.nativebridge.NativeEngine;
import io.mikaple.crythst.boost.nativebridge.NativeStats;
import net.minecraft.server.level.ServerLevel;

/**
 * Public server-side API.
 *
 * <p>Crythst's region-tick service (or any other region scheduler) can use this
 * to pre-warm the native section mirror for a bounded region. Once a region is
 * warmed, block updates inside it automatically take the native path because
 * the native updater is installed on the level.</p>
 */
public final class CrythstBoostApi {
    private CrythstBoostApi() {
    }

    /** The engine for this level, or {@code null} when vanilla is in use. */
    public static NativeEngine engine(ServerLevel level) {
        return BoostServer.engine(level);
    }

    public static boolean isNativeActive(ServerLevel level) {
        NativeEngine engine = engine(level);
        return engine != null && !engine.isFailed() && !engine.isDestroyed();
    }

    /**
     * Ensures every loaded 16x16x16 section intersecting the inclusive block
     * bounds has an air mask. Unloaded sections stay unknown and are executed
     * conservatively.
     */
    public static void ensureRegion(ServerLevel level, int minX, int minY, int minZ,
                                    int maxX, int maxY, int maxZ) {
        NativeEngine engine = engine(level);
        if (engine != null) {
            engine.ensureRegion(minX, minY, minZ, maxX, maxY, maxZ);
        }
    }

    public static NativeStats stats(ServerLevel level) {
        NativeEngine engine = engine(level);
        return engine == null
                ? new NativeStats(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)
                : engine.stats();
    }
}
