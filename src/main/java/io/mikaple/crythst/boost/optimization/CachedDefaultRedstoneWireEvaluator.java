package io.mikaple.crythst.boost.optimization;

import com.google.common.collect.Sets;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.RedstoneWireBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.redstone.DefaultRedstoneWireEvaluator;
import net.minecraft.world.level.redstone.Orientation;

import java.util.Set;

/**
 * Default redstone-wire evaluator with an epoch cache.
 *
 * <p>Vanilla's 42-callback second-order update re-enters
 * {@code updatePowerStrength} many times for the same wire. If no block write
 * has happened since that wire's target was last computed, recomputing it is a
 * provable no-op. Everything else (state write, seven-source HashSet order,
 * neighbour notifications) is identical to vanilla.</p>
 */
public class CachedDefaultRedstoneWireEvaluator extends DefaultRedstoneWireEvaluator {
    public CachedDefaultRedstoneWireEvaluator(RedstoneWireBlock wireBlock) {
        super(wireBlock);
    }

    @Override
    public void updatePowerStrength(Level level, BlockPos pos, BlockState state,
                                    Orientation orientation, boolean skipShapeUpdates) {
        if (!(level instanceof net.minecraft.server.level.ServerLevel serverLevel)) {
            super.updatePowerStrength(level, pos, state, orientation, skipShapeUpdates);
            return;
        }
        WireUpdateCache cache = WireUpdateCache.get(serverLevel);
        long signature = cache.signature(pos);
        int targetStrength = cache.getTarget(pos, signature);
        if (targetStrength < 0) {
            // Same as DefaultRedstoneWireEvaluator.calculateTargetStrength.
            int blockSignal = this.getBlockSignal(level, pos);
            targetStrength = blockSignal == 15
                    ? blockSignal
                    : Math.max(blockSignal, this.getIncomingWireSignal(level, pos));
            cache.putTarget(pos, signature, targetStrength);
        }

        if (state.getValue(RedstoneWireBlock.POWER) == targetStrength) {
            return;
        }
        if (level.getBlockState(pos) == state) {
            level.setBlock(pos, state.setValue(RedstoneWireBlock.POWER, targetStrength), 2);
        }

        Set<BlockPos> toUpdate = Sets.newHashSet();
        toUpdate.add(pos);
        for (net.minecraft.core.Direction direction : net.minecraft.core.Direction.values()) {
            toUpdate.add(pos.relative(direction));
        }
        for (BlockPos updatePos : toUpdate) {
            level.updateNeighborsAt(updatePos, this.wireBlock);
        }
    }
}
