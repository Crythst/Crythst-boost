package io.mikaple.crythst.boost.optimization;

import io.mikaple.crythst.boost.BoostServer;
import io.mikaple.crythst.boost.nativebridge.NativeBridge;
import io.mikaple.crythst.boost.nativebridge.NativeEngine;
import io.mikaple.crythst.boost.nativebridge.NativeWire;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RedstoneWireBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.redstone.DefaultRedstoneWireEvaluator;
import net.minecraft.world.level.redstone.Orientation;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;

/**
 * Experimental native wire-network evaluator.
 *
 * <p>It snapshots a bounded connected wire component, lets Rust solve the
 * fixed-point power distribution, applies all power changes with flag 2, then
 * issues the seven-source neighbour updates in the exact per-wire JDK HashSet
 * order.</p>
 *
 * <p>This is <strong>not</strong> micro-timing equivalent to vanilla: vanilla
 * interleaves per-wire power changes and neighbour callbacks. It is intended
 * for final-state random parity testing and is off by default.</p>
 */
public class NativeWireNetworkEvaluator extends DefaultRedstoneWireEvaluator {
    private static final int MAX_WIRES = 4096;
    private static final int MAX_VOLUME = 32768;
    private static final ThreadLocal<Boolean> SOLVING = ThreadLocal.withInitial(() -> false);

    public NativeWireNetworkEvaluator(RedstoneWireBlock wireBlock) {
        super(wireBlock);
    }

    /** Used by the random world test to force the vanilla path. */
    public static volatile boolean forceVanilla;

    @Override
    public void updatePowerStrength(Level level, BlockPos pos, BlockState state,
                                    Orientation orientation, boolean skipShapeUpdates) {
        if (forceVanilla
                || !NativeBridge.AVAILABLE
                || SOLVING.get()
                || level.enabledFeatures().contains(net.minecraft.world.flag.FeatureFlags.REDSTONE_EXPERIMENTS)
                || !state.is(Blocks.REDSTONE_WIRE)) {
            super.updatePowerStrength(level, pos, state, orientation, skipShapeUpdates);
            return;
        }
        try {
            SOLVING.set(true);
            solveNetwork(level, pos);
        } catch (Throwable t) {
            // Never let the experimental path break the world; fall back for
            // this update and leave the vanilla evaluator to handle it.
            super.updatePowerStrength(level, pos, state, orientation, skipShapeUpdates);
        } finally {
            SOLVING.set(false);
        }
    }

    private void solveNetwork(Level level, BlockPos start) {
        LongOpenHashSet seen = new LongOpenHashSet();
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        Set<BlockPos> wires = new HashSet<>();
        queue.add(start.immutable());
        seen.add(start.asLong());
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

        while (!queue.isEmpty()) {
            BlockPos wire = queue.removeFirst();
            wires.add(wire);
            if (wires.size() > MAX_WIRES) {
                super.updatePowerStrength(level, start, level.getBlockState(start), null, false);
                return;
            }
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        if (dx == 0 && dy == 0 && dz == 0) {
                            continue;
                        }
                        cursor.setWithOffset(wire, dx, dy, dz);
                        if (!level.isInValidBounds(cursor)) {
                            continue;
                        }
                        long packed = cursor.asLong();
                        if (!seen.add(packed)) {
                            continue;
                        }
                        if (level.getBlockState(cursor).is(Blocks.REDSTONE_WIRE)) {
                            queue.add(cursor.immutable());
                        }
                    }
                }
            }
        }

        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (BlockPos wire : wires) {
            minX = Math.min(minX, wire.getX());
            minY = Math.min(minY, wire.getY());
            minZ = Math.min(minZ, wire.getZ());
            maxX = Math.max(maxX, wire.getX());
            maxY = Math.max(maxY, wire.getY());
            maxZ = Math.max(maxZ, wire.getZ());
        }
        minX--;
        minY--;
        minZ--;
        maxX++;
        maxY++;
        maxZ++;
        int sizeX = maxX - minX + 1;
        int sizeY = maxY - minY + 1;
        int sizeZ = maxZ - minZ + 1;
        long volume = (long) sizeX * sizeY * sizeZ;
        if (volume <= 0 || volume > MAX_VOLUME) {
            super.updatePowerStrength(level, start, level.getBlockState(start), null, false);
            return;
        }
        int count = (int) volume;

        ByteBuffer input = ByteBuffer.allocateDirect(64 + count * 4)
                .order(ByteOrder.nativeOrder());
        input.putLong(0, minX);
        input.putLong(8, minY);
        input.putLong(16, minZ);
        input.putLong(24, sizeX);
        input.putLong(32, sizeY);
        input.putLong(40, sizeZ);
        input.putLong(48, count);
        input.putLong(56, 0);

        int[] wireCell = new int[count];
        int[] oldPower = new int[count];
        java.util.Arrays.fill(wireCell, -1);

        int slot = 0;
        for (int y = 0; y < sizeY; y++) {
            for (int z = 0; z < sizeZ; z++) {
                for (int x = 0; x < sizeX; x++) {
                    int offset = 64 + slot * 4;
                    BlockPos cellPos = new BlockPos(minX + x, minY + y, minZ + z);
                    BlockState cellState = level.getBlockState(cellPos);
                    byte kind;
                    byte signal = 0;
                    byte power = 0;
                    if (cellState.is(Blocks.REDSTONE_WIRE)) {
                        kind = NativeWire.KIND_WIRE;
                        signal = (byte) this.getBlockSignal(level, cellPos);
                        power = (byte) (int) cellState.getValue(RedstoneWireBlock.POWER);
                        wireCell[slot] = slot;
                        oldPower[slot] = power;
                    } else if (cellState.isRedstoneConductor(level, cellPos)) {
                        kind = NativeWire.KIND_CONDUCTOR;
                    } else {
                        kind = cellState.isAir() ? NativeWire.KIND_AIR : NativeWire.KIND_OTHER;
                    }
                    input.put(offset, kind);
                    input.put(offset + 1, signal);
                    input.put(offset + 2, power);
                    input.put(offset + 3, (byte) 0);
                    slot++;
                }
            }
        }

        ByteBuffer output = ByteBuffer.allocateDirect(count).order(ByteOrder.nativeOrder());
        int solved = NativeWire.solve(input, output);
        if (solved != count) {
            super.updatePowerStrength(level, start, level.getBlockState(start), null, false);
            return;
        }

        NativeEngine engine = level instanceof net.minecraft.server.level.ServerLevel serverLevel
                ? BoostServer.engine(serverLevel) : null;
        if (engine != null) {
            engine.setSuppressWireCallbacks(true);
        }
        try {
            applySolved(level, input, output, count, minX, minY, minZ, sizeX, sizeY, sizeZ,
                    wireCell, oldPower);
        } finally {
            if (engine != null) {
                engine.setSuppressWireCallbacks(false);
            }
        }
    }

    private void applySolved(Level level, ByteBuffer input, ByteBuffer output, int count,
                             int minX, int minY, int minZ, int sizeX, int sizeY, int sizeZ,
                             int[] wireCell, int[] oldPower) {
        // First set all powers, then issue the seven-source updates. This is
        // the intentionally different (batch) stage-2 behaviour.
        java.util.List<BlockPos> changed = new java.util.ArrayList<>();
        int slot = 0;
        for (int y = 0; y < sizeY; y++) {
            for (int z = 0; z < sizeZ; z++) {
                for (int x = 0; x < sizeX; x++) {
                    if (wireCell[slot] >= 0) {
                        int newPower = output.get(slot) & 0xff;
                        if (newPower != oldPower[slot]) {
                            BlockPos cellPos = new BlockPos(minX + x, minY + y, minZ + z);
                            BlockState cellState = level.getBlockState(cellPos);
                            if (cellState.is(Blocks.REDSTONE_WIRE)) {
                                level.setBlock(cellPos,
                                        cellState.setValue(RedstoneWireBlock.POWER, newPower), 2);
                                changed.add(cellPos.immutable());
                            }
                        }
                    }
                    slot++;
                }
            }
        }

        for (BlockPos changedPos : changed) {
            long[] order = NativeWire.sourceOrder(changedPos.asLong());
            if (order == null) {
                Set<BlockPos> fallback = new HashSet<>();
                fallback.add(changedPos);
                for (Direction direction : Direction.values()) {
                    fallback.add(changedPos.relative(direction));
                }
                for (BlockPos updatePos : fallback) {
                    level.updateNeighborsAt(updatePos, this.wireBlock);
                }
                continue;
            }
            for (long packed : order) {
                level.updateNeighborsAt(BlockPos.of(packed), this.wireBlock);
            }
        }
    }
}
