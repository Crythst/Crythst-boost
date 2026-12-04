package io.mikaple.crythst.boost.mixin;

import io.mikaple.crythst.boost.bridge.LevelNeighborUpdaterBridge;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.redstone.CollectingNeighborUpdater;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Exposes and allows replacing the vanilla neighbour updater. The field is
 * final in vanilla; {@link Mutable} lets Mixin write it once during level
 * construction.
 */
@Mixin(Level.class)
public abstract class LevelNeighborUpdaterMixin implements LevelNeighborUpdaterBridge {
    @Shadow
    @Final
    @Mutable
    protected CollectingNeighborUpdater neighborUpdater;

    @Override
    public CollectingNeighborUpdater crythstboost$getNeighborUpdater() {
        return this.neighborUpdater;
    }

    @Override
    public void crythstboost$setNeighborUpdater(CollectingNeighborUpdater updater) {
        this.neighborUpdater = updater;
    }
}
