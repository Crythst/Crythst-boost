package io.mikaple.crythst.boost.bridge;

import net.minecraft.world.level.redstone.CollectingNeighborUpdater;

/**
 * Duck-typed access to the protected final {@code Level.neighborUpdater} field.
 * Implemented by {@code LevelNeighborUpdaterMixin}.
 */
public interface LevelNeighborUpdaterBridge {
    CollectingNeighborUpdater crythstboost$getNeighborUpdater();

    void crythstboost$setNeighborUpdater(CollectingNeighborUpdater updater);
}
