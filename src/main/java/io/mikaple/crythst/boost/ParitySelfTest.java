package io.mikaple.crythst.boost;

import io.mikaple.crythst.boost.nativebridge.NativeEngine;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.List;

/**
 * Deterministic end-to-end parity check: build the same redstone circuit once
 * with the native updater and once with vanilla, then compare every block state
 * in the test volume.
 *
 * <p>This covers immediate neighbour/shape propagation (redstone wire). It is
 * not a substitute for a full tick-by-tick trace, but it catches record layout,
 * direction order, orientation and air-mirror regressions on a running server.</p>
 */
public final class ParitySelfTest {
    private static final int SIZE_X = 8;
    private static final int SIZE_Y = 4;
    private static final int SIZE_Z = 6;

    public record Result(boolean passed, String message) {
    }

    private ParitySelfTest() {
    }

    public static Result run(ServerLevel level) {
        NativeEngine engine = BoostServer.engine(level);
        if (engine == null) {
            return new Result(false, "native engine is not installed");
        }

        BlockPos nativeOrigin = new BlockPos(10000, 100, 10000);
        BlockPos vanillaOrigin = new BlockPos(10000, 100, 10040);
        List<Integer> nativeStates;
        try {
            nativeStates = buildAndSample(level, nativeOrigin);
        } catch (Throwable t) {
            return new Result(false, "native circuit build failed: " + t);
        }
        var nativeStats = engine.stats();

        BoostServer.uninstall(level);
        List<Integer> vanillaStates;
        try {
            vanillaStates = buildAndSample(level, vanillaOrigin);
        } finally {
            BoostServer.install(level);
        }

        if (nativeStates.size() != vanillaStates.size()) {
            return new Result(false, "snapshot size differs: native="
                    + nativeStates.size() + " vanilla=" + vanillaStates.size());
        }
        for (int index = 0; index < nativeStates.size(); index++) {
            int nativeState = nativeStates.get(index);
            int vanillaState = vanillaStates.get(index);
            if (nativeState != vanillaState) {
                int x = index % SIZE_X;
                int z = (index / SIZE_X) % SIZE_Z;
                int y = index / (SIZE_X * SIZE_Z);
                return new Result(false, "mismatch at local " + x + "," + y + "," + z
                        + ": native=" + nativeState + " vanilla=" + vanillaState);
            }
        }
        return new Result(true, "native and vanilla produced identical states for "
                + nativeStates.size() + " positions (native pushes=" + nativeStats.pushes()
                + ", executed=" + nativeStats.executed()
                + ", airSkipped=" + nativeStats.skippedAir() + ")");
    }

    private static List<Integer> buildAndSample(ServerLevel level, BlockPos origin) {
        // Force the chunk to be loaded synchronously; the selftest is an
        // explicit diagnostic command and may pay this cost.
        level.getChunkAt(origin);

        // Clear the working volume and the floor below it.
        for (int x = -1; x <= SIZE_X; x++) {
            for (int z = -1; z <= SIZE_Z; z++) {
                level.setBlock(origin.offset(x, -1, z), Blocks.STONE.defaultBlockState(), 3);
                for (int y = 0; y < SIZE_Y; y++) {
                    level.setBlock(origin.offset(x, y, z), Blocks.AIR.defaultBlockState(), 3);
                }
            }
        }

        // A line of wire with one end powered by a redstone block. Wire
        // propagation is immediate and deterministic, so no scheduled ticks
        // are involved.
        for (int x = 0; x < 6; x++) {
            level.setBlock(origin.offset(x, 0, 2), Blocks.REDSTONE_WIRE.defaultBlockState(), 3);
        }
        level.setBlock(origin.offset(6, 0, 2), Blocks.REDSTONE_BLOCK.defaultBlockState(), 3);

        // A few independent shape-update targets next to the wire.
        level.setBlock(origin.offset(0, 0, 3), Blocks.OBSIDIAN.defaultBlockState(), 3);
        level.setBlock(origin.offset(2, 0, 1), Blocks.STONE.defaultBlockState(), 3);
        level.setBlock(origin.offset(2, 0, 3), Blocks.STONE.defaultBlockState(), 3);

        List<Integer> states = new ArrayList<>(SIZE_X * SIZE_Y * SIZE_Z);
        for (int y = 0; y < SIZE_Y; y++) {
            for (int z = 0; z < SIZE_Z; z++) {
                for (int x = 0; x < SIZE_X; x++) {
                    BlockState state = level.getBlockState(origin.offset(x, y, z));
                    states.add(net.minecraft.world.level.block.Block.getId(state));
                }
            }
        }
        return states;
    }
}
