package io.mikaple.crythst.boost.mixin;

import net.minecraft.world.level.redstone.CollectingNeighborUpdater;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Reads the exact chained-update limit Minecraft passed to the level. */
@Mixin(CollectingNeighborUpdater.class)
public interface CollectingNeighborUpdaterAccessor {
    @Accessor("maxChainedNeighborUpdates")
    int crythstboost$maxChainedNeighborUpdates();
}
