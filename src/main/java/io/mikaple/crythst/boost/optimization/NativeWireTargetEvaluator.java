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
 * Default redstone-wire evaluator whose incoming-wire-signal calculation is
 * answered from the native section state mirror.
 *
 * <p>Only the incoming wire signal moves to Rust. The block signal still comes
 * from Java's {@code getBlockSignal}, and the state write / seven-source
 * HashSet notification order are unchanged. Unknown sections, unknown
 * conductor flags, modded states and experimental redstone fall back to the
 * vanilla calculation.</p>
 */
public class NativeWireTargetEvaluator extends DefaultRedstoneWireEvaluator {
    public NativeWireTargetEvaluator(RedstoneWireBlock wireBlock) {
        super(wireBlock);
    }

    @Override
    public void updatePowerStrength(Level level, BlockPos pos, BlockState state,
                                    Orientation orientation, boolean skipShapeUpdates) {
        if (!(level instanceof net.minecraft.server.level.ServerLevel serverLevel)
                || level.enabledFeatures().contains(net.minecraft.world.flag.FeatureFlags.REDSTONE_EXPERIMENTS)) {
            super.updatePowerStrength(level, pos, state, orientation, skipShapeUpdates);
            return;
        }

        io.mikaple.crythst.boost.nativebridge.NativeEngine engine =
                io.mikaple.crythst.boost.BoostServer.engine(serverLevel);
        int targetStrength = engine == null ? -1 : engine.wireTargetFull(pos);
        if (targetStrength < 0) {
            int blockSignal = this.getBlockSignal(level, pos);
            int nativeTarget = engine == null ? -1 : engine.wireTargetPower(pos, blockSignal);
            targetStrength = nativeTarget >= 0
                    ? nativeTarget
                    : (blockSignal == 15
                            ? blockSignal
                            : Math.max(blockSignal, this.getIncomingWireSignal(level, pos)));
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
