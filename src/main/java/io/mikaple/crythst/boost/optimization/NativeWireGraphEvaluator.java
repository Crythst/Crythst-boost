package io.mikaple.crythst.boost.optimization;

import io.mikaple.crythst.boost.BoostServer;
import io.mikaple.crythst.boost.nativebridge.NativeEngine;
import io.mikaple.crythst.boost.nativebridge.NativeWire;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.RedstoneWireBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.redstone.DefaultRedstoneWireEvaluator;
import net.minecraft.world.level.redstone.Orientation;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * Experimental incremental wire-graph evaluator.
 *
 * <p>Rust keeps a persistent wire node map and dirty queue. Java only applies
 * the returned power changes and invokes the seven-source neighbour updates;
 * wire callbacks are suppressed while the graph drains. This is a
 * final-state-oriented prototype, not yet micro-timing equivalent.</p>
 */
public class NativeWireGraphEvaluator extends DefaultRedstoneWireEvaluator {
    private static final ThreadLocal<Boolean> RUNNING = ThreadLocal.withInitial(() -> false);
    private static final int BATCH = 512;

    public NativeWireGraphEvaluator(RedstoneWireBlock wireBlock) {
        super(wireBlock);
    }

    @Override
    public void updatePowerStrength(Level level, BlockPos pos, BlockState state,
                                    Orientation orientation, boolean skipShapeUpdates) {
        if (!(level instanceof net.minecraft.server.level.ServerLevel serverLevel)
                || RUNNING.get()
                || level.enabledFeatures().contains(net.minecraft.world.flag.FeatureFlags.REDSTONE_EXPERIMENTS)) {
            super.updatePowerStrength(level, pos, state, orientation, skipShapeUpdates);
            return;
        }
        NativeEngine engine = BoostServer.engine(serverLevel);
        if (engine == null) {
            super.updatePowerStrength(level, pos, state, orientation, skipShapeUpdates);
            return;
        }

        ByteBuffer output = ByteBuffer.allocateDirect(BATCH * 16).order(ByteOrder.nativeOrder());
        List<BlockPos> changed = new ArrayList<>();
        boolean fallback = false;
        RUNNING.set(true);
        engine.setSuppressWireCallbacks(true);
        try {
            engine.wireGraphEnqueue(pos);
            while (true) {
                int count = engine.wireGraphDrain(output, BATCH);
                if (count < 0) {
                    fallback = true;
                    break;
                }
                if (count == 0) {
                    break;
                }
                for (int i = 0; i < count; i++) {
                    long packed = output.getLong(i * 16);
                    int power = (int) output.getLong(i * 16 + 8);
                    BlockPos changePos = BlockPos.of(packed);
                    BlockState changeState = level.getBlockState(changePos);
                    if (changeState.is(net.minecraft.world.level.block.Blocks.REDSTONE_WIRE)) {
                        level.setBlock(changePos,
                                changeState.setValue(RedstoneWireBlock.POWER, power), 2);
                        changed.add(changePos.immutable());
                    }
                }
            }
        } finally {
            engine.setSuppressWireCallbacks(false);
            RUNNING.set(false);
        }

        if (fallback) {
            super.updatePowerStrength(level, pos, state, orientation, skipShapeUpdates);
            return;
        }

        for (BlockPos changedPos : changed) {
            long[] order = NativeWire.sourceOrder(changedPos.asLong());
            if (order == null) {
                super.updatePowerStrength(level, changedPos,
                        level.getBlockState(changedPos), null, false);
                continue;
            }
            for (long packed : order) {
                level.updateNeighborsAt(BlockPos.of(packed), this.wireBlock);
            }
        }
    }
}
