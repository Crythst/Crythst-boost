package io.mikaple.crythst.boost.optimization;

import io.mikaple.crythst.boost.BoostConfig;
import io.mikaple.crythst.boost.BoostServer;
import io.mikaple.crythst.boost.nativebridge.NativeEngine;
import io.mikaple.crythst.boost.nativebridge.NativeWire;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RedstoneWireBlock;
import net.minecraft.world.level.block.state.BlockState;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * Flushes the persistent wire graph once at the end of an outer neighbour
 * cascade, instead of doing a JNI drain for every wire callback.
 */
public final class WireGraphRuntime {
    private static final int BATCH = 4096;
    private static final ThreadLocal<Boolean> FLUSHING = ThreadLocal.withInitial(() -> false);
    private static final java.util.IdentityHashMap<ServerLevel, LongOpenHashSet> PENDING =
            new java.util.IdentityHashMap<>();
    private static final java.util.IdentityHashMap<ServerLevel, ByteBuffer> BUFFERS =
            new java.util.IdentityHashMap<>();

    private WireGraphRuntime() {
    }

    public static void enqueue(ServerLevel level, BlockPos pos) {
        PENDING.computeIfAbsent(level, ignored -> new LongOpenHashSet()).add(pos.asLong());
    }

    public static void shutdown() {
        PENDING.clear();
        BUFFERS.clear();
    }

    public static void flush(ServerLevel level) {
        if (!BoostConfig.get().nativeWireGraph || FLUSHING.get()
                || NativeWireGraphEvaluator.forceVanilla) {
            return;
        }
        NativeEngine engine = BoostServer.engine(level);
        if (engine == null) {
            PENDING.remove(level);
            return;
        }
        LongOpenHashSet pending = PENDING.remove(level);
        LongOpenHashSet fallback = pending == null ? new LongOpenHashSet() : new LongOpenHashSet(pending);
        if (pending != null && !pending.isEmpty()) {
            long[] positions = pending.toLongArray();
            if (engine.wireGraphEnqueueBatch(positions, positions.length) < 0) {
                return;
            }
        }
        ByteBuffer output = BUFFERS.computeIfAbsent(level,
                ignored -> ByteBuffer.allocateDirect(BATCH * 16)
                        .order(ByteOrder.nativeOrder()));
        FLUSHING.set(true);
        engine.setSuppressWireCallbacks(true);
        try {
            while (true) {
                int count = engine.wireGraphDrain(output, BATCH);
                if (count <= 0) {
                    if (count < 0) {
                        // The graph hit an unsupported signal/unknown state.
                        // Fall back to vanilla for the wires that were pending.
                        for (long packed : fallback) {
                            NativeWireGraphEvaluator.fallback(level, BlockPos.of(packed));
                        }
                        // Rebuild from the authoritative section mirror next time.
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
                    if (state.is(Blocks.REDSTONE_WIRE)
                            && (int) state.getValue(RedstoneWireBlock.POWER) != power) {
                        level.setBlock(pos,
                                state.setValue(RedstoneWireBlock.POWER, power), 2);
                        changed.add(pos.immutable());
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
            engine.setSuppressWireCallbacks(false);
            FLUSHING.set(false);
        }
    }
}
