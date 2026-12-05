package io.mikaple.crythst.boost.optimization;

import io.mikaple.crythst.boost.BoostConfig;
import io.mikaple.crythst.boost.BoostServer;
import io.mikaple.crythst.boost.nativebridge.NativeEngine;
import io.mikaple.crythst.boost.nativebridge.NativeWire;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RedstoneWireBlock;
import net.minecraft.world.level.block.state.BlockState;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

/**
 * Flushes the persistent wire graph once at the end of an outer neighbour
 * cascade. Wire callbacks enqueue directly into Rust; this class only reads the
 * resulting changes and applies the seven-source notifications.
 */
public final class WireGraphRuntime {
    private static final int BATCH = 4096;
    private static final ThreadLocal<Boolean> FLUSHING = ThreadLocal.withInitial(() -> false);
    private static final IdentityHashMap<ServerLevel, ByteBuffer> BUFFERS =
            new IdentityHashMap<>();

    private WireGraphRuntime() {
    }

    public static void shutdown() {
        BUFFERS.clear();
    }

    public static void flush(ServerLevel level) {
        if (!BoostConfig.get().nativeWireGraph || FLUSHING.get()
                || NativeWireGraphEvaluator.forceVanilla) {
            return;
        }
        NativeEngine engine = BoostServer.engine(level);
        if (engine == null) {
            return;
        }
        ByteBuffer output = BUFFERS.computeIfAbsent(level,
                ignored -> ByteBuffer.allocateDirect(BATCH * 16)
                        .order(ByteOrder.nativeOrder()));
        FLUSHING.set(true);
        // Wire neighbour callbacks stay enabled: the graph batches power
        // calculation, but vanilla still owns canSurvive/shape handling for
        // unsupported wires and the updates they cause.
        try {
            while (true) {
                int count = engine.wireGraphDrain(output, BATCH);
                if (count <= 0) {
                    if (count < 0) {
                        io.mikaple.crythst.boost.CrythstBoost.LOGGER.warn(
                                "WIREGRAPH fallback: unsupported target");
                        // Unsupported signal source / unknown state. Rebuild
                        // from the section mirror; vanilla handles future
                        // updates for this component.
                        engine.setWireGraphEnabled(false);
                        engine.setWireGraphEnabled(true);
                    }
                    break;
                }
                List<BlockPos> changed = new ArrayList<>(count);
                for (int i = 0; i < count; i++) {
                    long packed = output.getLong(i * 16);
                    int power = (int) output.getLong(i * 16 + 8);
                    BlockPos pos = BlockPos.of(packed);
                    BlockState state = level.getBlockState(pos);
                    if (state.is(Blocks.REDSTONE_WIRE)) {
                        if (!state.canSurvive(level, pos)) {
                            // The graph bypassed the vanilla neighbourChanged
                            // support check; apply the same removal here.
                            level.removeBlock(pos, false);
                            continue;
                        }
                        if ((int) state.getValue(RedstoneWireBlock.POWER) != power) {
                            level.setBlock(pos,
                                    state.setValue(RedstoneWireBlock.POWER, power), 2);
                            changed.add(pos.immutable());
                        }
                    }
                }
                for (BlockPos changedPos : changed) {
                    long[] order = NativeWire.sourceOrder(changedPos.asLong());
                    if (order == null) {
                        continue;
                    }
                    for (long packed : order) {
                        level.updateNeighborsAt(BlockPos.of(packed), Blocks.REDSTONE_WIRE);
                    }
                }
            }
        } finally {
            FLUSHING.set(false);
        }
    }
}
