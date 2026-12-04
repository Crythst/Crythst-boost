package io.mikaple.crythst.boost.mixin;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.ticks.LevelTicks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Reads the two vanilla scheduled-tick containers owned by a level. */
@Mixin(ServerLevel.class)
public interface ServerLevelTicksAccessor {
    @Accessor("blockTicks")
    LevelTicks<Block> crythstboost$blockTicks();

    @Accessor("fluidTicks")
    LevelTicks<Fluid> crythstboost$fluidTicks();
}
