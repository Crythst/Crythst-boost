package io.mikaple.crythst.boost.optimization;

import io.mikaple.crythst.boost.nativebridge.NativeWire;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.RedstoneWireBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.redstone.DefaultRedstoneWireEvaluator;

/**
 * Same algorithm as {@link DefaultRedstoneWireEvaluator}, but the seven
 * second-order update sources come from Rust.
 *
 * <p>Rust reproduces the exact JDK {@code HashSet<BlockPos>} iteration order
 * (hash, spread, 16-bucket table, bucket insertion order), so NC update order
 * and micro-timing are unchanged. Only the HashSet allocation/iteration moves
 * out of the Java hot path.</p>
 */
public class OptimizedDefaultRedstoneWireEvaluator extends DefaultRedstoneWireEvaluator {
    public OptimizedDefaultRedstoneWireEvaluator(RedstoneWireBlock wireBlock) {
        super(wireBlock);
    }

    @Override
    public void updatePowerStrength(Level level, BlockPos pos, BlockState state,
                                    net.minecraft.world.level.redstone.Orientation orientation,
                                    boolean skipShapeUpdates) {
        // This is exactly DefaultRedstoneWireEvaluator.calculateTargetStrength.
        int blockSignal = this.getBlockSignal(level, pos);
        int targetStrength = blockSignal == 15
                ? blockSignal
                : Math.max(blockSignal, this.getIncomingWireSignal(level, pos));

        if (state.getValue(RedstoneWireBlock.POWER) == targetStrength) {
            return;
        }
        if (level.getBlockState(pos) == state) {
            level.setBlock(pos, state.setValue(RedstoneWireBlock.POWER, targetStrength), 2);
        }

        long[] order = NativeWire.sourceOrder(pos.asLong());
        if (order == null) {
            // Native unavailable: reproduce vanilla's HashSet iteration locally.
            java.util.Set<BlockPos> fallback = new java.util.HashSet<>();
            fallback.add(pos);
            for (net.minecraft.core.Direction direction : net.minecraft.core.Direction.values()) {
                fallback.add(pos.relative(direction));
            }
            for (BlockPos updatePos : fallback) {
                level.updateNeighborsAt(updatePos, this.wireBlock);
            }
            return;
        }
        for (long packed : order) {
            level.updateNeighborsAt(BlockPos.of(packed), this.wireBlock);
        }
    }
}
