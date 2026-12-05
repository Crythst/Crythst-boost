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
    private static volatile NativeWireGraphEvaluator INSTANCE;

    public NativeWireGraphEvaluator(RedstoneWireBlock wireBlock) {
        super(wireBlock);
        INSTANCE = this;
    }

    /** Called by WireGraphRuntime when the native graph cannot solve a wire. */
    public static void fallback(net.minecraft.server.level.ServerLevel level, net.minecraft.core.BlockPos pos) {
        NativeWireGraphEvaluator evaluator = INSTANCE;
        if (evaluator != null) {
            evaluator.updateVanilla(level, pos);
        }
    }

    private void updateVanilla(net.minecraft.world.level.Level level, BlockPos pos) {
        super.updatePowerStrength(level, pos, level.getBlockState(pos), null, false);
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
        // The graph only schedules live wires. Unsupported wires are handled
        // by the vanilla shape/canSurvive path.
        if (!state.canSurvive(level, pos)) {
            super.updatePowerStrength(level, pos, state, orientation, skipShapeUpdates);
            return;
        }
        engine.wireGraphEnqueue(pos);
    }
}
