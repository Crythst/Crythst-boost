package io.mikaple.crythst.boost.optimization;

import io.mikaple.crythst.boost.BoostServer;
import io.mikaple.crythst.boost.nativebridge.NativeEngine;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.RedstoneWireBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.redstone.DefaultRedstoneWireEvaluator;
import net.minecraft.world.level.redstone.Orientation;

/**
 * Persistent-graph evaluator: wire callbacks only enqueue a dirty node. The
 * graph is drained once when the outer neighbour cascade becomes idle
 * ({@link WireGraphRuntime#flush}).
 */
public class NativeWireGraphEvaluator extends DefaultRedstoneWireEvaluator {
    /** Used by the random world test to force the vanilla path. */
    public static volatile boolean forceVanilla;

    public NativeWireGraphEvaluator(RedstoneWireBlock wireBlock) {
        super(wireBlock);
    }

    @Override
    public void updatePowerStrength(Level level, BlockPos pos, BlockState state,
                                    Orientation orientation, boolean skipShapeUpdates) {
        if (forceVanilla
                || !(level instanceof net.minecraft.server.level.ServerLevel serverLevel)
                || level.enabledFeatures().contains(net.minecraft.world.flag.FeatureFlags.REDSTONE_EXPERIMENTS)) {
            super.updatePowerStrength(level, pos, state, orientation, skipShapeUpdates);
            return;
        }
        NativeEngine engine = BoostServer.engine(serverLevel);
        if (engine == null) {
            super.updatePowerStrength(level, pos, state, orientation, skipShapeUpdates);
            return;
        }
        engine.sections().ensure(pos);
        for (net.minecraft.core.Direction direction : net.minecraft.core.Direction.values()) {
            engine.sections().ensure(pos.relative(direction));
        }
        if (engine.wireTargetFull(pos) < 0) {
            super.updatePowerStrength(level, pos, state, orientation, skipShapeUpdates);
            return;
        }
        engine.wireGraphEnqueue(pos);
    }
}
