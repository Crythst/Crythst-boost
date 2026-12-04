package io.mikaple.crythst.boost.nativebridge;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.redstone.CollectingNeighborUpdater;
import net.minecraft.world.level.redstone.Orientation;
import org.jetbrains.annotations.Nullable;

import java.util.function.Consumer;

/**
 * Drop-in replacement for vanilla's {@link CollectingNeighborUpdater}.
 *
 * <p>The native engine performs the stack/layer scheduling. This class only
 * translates the four public entry points into compact records and, if the
 * native engine is unavailable, delegates to the vanilla implementation it
 * extends.</p>
 */
public final class NativeCollectingNeighborUpdater extends CollectingNeighborUpdater {
    private final NativeEngine engine;

    public NativeCollectingNeighborUpdater(ServerLevel level, int maxChainedNeighborUpdates,
                                           NativeEngine engine) {
        super(level, maxChainedNeighborUpdates);
        this.engine = engine;
    }

    public NativeEngine engine() {
        return engine;
    }

    @Override
    public void setDebugListener(@Nullable Consumer<BlockPos> debugListener) {
        engine.setDebugListener(debugListener);
        super.setDebugListener(debugListener);
    }

    @Override
    public void shapeUpdate(Direction direction, BlockState neighborState, BlockPos pos,
                            BlockPos neighborPos, int updateFlags, int updateLimit) {
        if (!engine.submitShape(direction, neighborState, pos, neighborPos, updateFlags, updateLimit)) {
            super.shapeUpdate(direction, neighborState, pos, neighborPos, updateFlags, updateLimit);
        }
    }

    @Override
    public void neighborChanged(BlockPos pos, Block changedBlock, @Nullable Orientation orientation) {
        if (!engine.submitSimple(pos, changedBlock, orientation)) {
            super.neighborChanged(pos, changedBlock, orientation);
        }
    }

    @Override
    public void neighborChanged(BlockState state, BlockPos pos, Block changedBlock,
                                @Nullable Orientation orientation, boolean movedByPiston) {
        if (!engine.submitFull(state, pos, changedBlock, orientation, movedByPiston)) {
            super.neighborChanged(state, pos, changedBlock, orientation, movedByPiston);
        }
    }

    @Override
    public void updateNeighborsAtExceptFromFacing(BlockPos pos, Block block,
                                                  @Nullable Direction skipDirection,
                                                  @Nullable Orientation orientation) {
        if (!engine.submitMulti(pos, block, skipDirection, orientation)) {
            super.updateNeighborsAtExceptFromFacing(pos, block, skipDirection, orientation);
        }
    }

    /** True when the native engine has failed and this updater is a vanilla shim. */
    public boolean failed() {
        return engine.isFailed() || engine.isDestroyed();
    }

    /**
     * Unused by the native path but kept for diagnostics: the level this
     * updater belongs to.
     */
    public Level level() {
        return engine.level();
    }
}
