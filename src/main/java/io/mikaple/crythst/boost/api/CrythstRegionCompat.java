package io.mikaple.crythst.boost.api;

import io.mikaple.crythst.boost.BoostConfig;
import io.mikaple.crythst.boost.CrythstBoost;
import net.minecraft.server.level.ServerLevel;

import java.lang.reflect.Method;

/**
 * Reflective, zero-dependency coupling with Crythst's world-region API.
 *
 * <p>Crythst keeps region definitions in
 * {@code io.mikaple.crythst.api.world.WorldRegion}. This adapter reads
 * {@code enabled()}, {@code dimension()} and {@code bounds()} without adding a
 * compile-time dependency, so Crythst remains optional and can evolve its
 * region-tick service independently.</p>
 *
 * <p>When Crythst's region tick service is ready, call
 * {@link #prewarm(ServerLevel, Object)} from the service's activation path
 * (or once when a region is loaded). The native neighbour updater itself needs
 * no further coupling.</p>
 */
public final class CrythstRegionCompat {
    private CrythstRegionCompat() {
    }

    public static boolean isCrythstPresent() {
        try {
            Class.forName("io.mikaple.crythst.api.world.WorldRegion", false,
                    CrythstRegionCompat.class.getClassLoader());
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Pre-warms a {@code WorldRegion} if it belongs to this level and is
     * enabled. Unknown or malformed objects are ignored.
     */
    public static void prewarm(ServerLevel level, Object worldRegion) {
        if (!BoostConfig.get().prewarmCrythstRegions || worldRegion == null) {
            return;
        }
        try {
            Method enabled = worldRegion.getClass().getMethod("enabled");
            Object enabledValue = enabled.invoke(worldRegion);
            if (enabledValue instanceof Boolean value && !value) {
                return;
            }
            Method dimension = worldRegion.getClass().getMethod("dimension");
            Object dimensionKey = dimension.invoke(worldRegion);
            if (!level.dimension().equals(dimensionKey)) {
                return;
            }
            Method bounds = worldRegion.getClass().getMethod("bounds");
            Object regionBounds = bounds.invoke(worldRegion);
            if (regionBounds == null) {
                return;
            }
            Class<?> boundsType = regionBounds.getClass();
            int west = (int) boundsType.getMethod("west").invoke(regionBounds);
            int north = (int) boundsType.getMethod("north").invoke(regionBounds);
            int east = (int) boundsType.getMethod("east").invoke(regionBounds);
            int south = (int) boundsType.getMethod("south").invoke(regionBounds);
            int minY = (int) boundsType.getMethod("minY").invoke(regionBounds);
            int maxY = (int) boundsType.getMethod("maxY").invoke(regionBounds);
            CrythstBoostApi.ensureRegion(level, west, minY, north, east, maxY, south);
        } catch (ReflectiveOperationException | RuntimeException e) {
            CrythstBoost.LOGGER.debug("Ignoring incompatible Crythst region object {}", worldRegion, e);
        }
    }

    /** Pre-warms every object in an iterable of {@code WorldRegion}s. */
    public static void prewarmAll(ServerLevel level, Iterable<?> worldRegions) {
        if (worldRegions == null) {
            return;
        }
        for (Object region : worldRegions) {
            prewarm(level, region);
        }
    }
}
