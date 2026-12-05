package io.mikaple.crythst.boost;

import io.mikaple.crythst.boost.optimization.NativeWireNetworkEvaluator;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.Random;

/**
 * Random final-state test for the experimental native wire-network evaluator.
 *
 * <p>Builds the same random wire/stone/redstone-block circuit twice, once with
 * the native network evaluator and once forced through vanilla, then compares
 * every block state in the test box. It deliberately does not compare callback
 * micro-timing.</p>
 */
public final class WireWorldRandomTest {
    public record Result(boolean passed, String message) {
    }

    private static final int SIZE_X = 7;
    private static final int SIZE_Y = 3;
    private static final int SIZE_Z = 7;
    private static final BlockPos NATIVE_ORIGIN = new BlockPos(12000, 100, 12000);
    private static final BlockPos VANILLA_ORIGIN = new BlockPos(12000, 100, 12040);

    private WireWorldRandomTest() {
    }

    public static Result run(ServerLevel level, int cases) {
        if (!BoostConfig.get().nativeWireNetwork && !BoostConfig.get().nativeWireGraph) {
            return new Result(false, "nativeWireNetwork/nativeWireGraph is disabled");
        }
        Random random = new Random(0xC0FFEE_1234L ^ cases);
        for (int test = 0; test < cases; test++) {
            byte[] spec = randomSpec(random);
            int[] nativeStates;
            int[] vanillaStates;
            try {
                NativeWireNetworkEvaluator.forceVanilla = false;
                io.mikaple.crythst.boost.optimization.NativeWireGraphEvaluator.forceVanilla = false;
                nativeStates = buildAndSample(level, NATIVE_ORIGIN, spec);
                NativeWireNetworkEvaluator.forceVanilla = true;
                io.mikaple.crythst.boost.optimization.NativeWireGraphEvaluator.forceVanilla = true;
                vanillaStates = buildAndSample(level, VANILLA_ORIGIN, spec);
            } finally {
                NativeWireNetworkEvaluator.forceVanilla = false;
                io.mikaple.crythst.boost.optimization.NativeWireGraphEvaluator.forceVanilla = false;
            }
            for (int index = 0; index < nativeStates.length; index++) {
                if (nativeStates[index] != vanillaStates[index]) {
                    int x = index % SIZE_X;
                    int z = (index / SIZE_X) % SIZE_Z;
                    int y = index / (SIZE_X * SIZE_Z);
                    return new Result(false, "case " + test + " mismatch at local "
                            + x + "," + y + "," + z + ": native=" + nativeStates[index]
                            + " vanilla=" + vanillaStates[index]);
                }
            }
        }
        return new Result(true, cases + " random wire circuits matched (final states)");
    }

    private static byte[] randomSpec(Random random) {
        byte[] cells = new byte[SIZE_X * SIZE_Y * SIZE_Z];
        for (int index = 0; index < cells.length; index++) {
            int roll = random.nextInt(100);
            cells[index] = roll < 35 ? (byte) 1 : roll < 55 ? (byte) 2 : 0;
        }
        // Guarantee some wire and at least one redstone-block source.
        for (int i = 0; i < 8; i++) {
            cells[random.nextInt(cells.length)] = 1;
        }
        for (int source = 0; source < 1 + random.nextInt(2); source++) {
            int index = random.nextInt(cells.length);
            if (cells[index] != 1) {
                cells[index] = 3;
            }
        }
        return cells;
    }

    private static int[] buildAndSample(ServerLevel level, BlockPos origin, byte[] spec) {
        level.getChunkAt(origin);
        for (int x = -1; x <= SIZE_X; x++) {
            for (int z = -1; z <= SIZE_Z; z++) {
                level.setBlock(origin.offset(x, -1, z), Blocks.STONE.defaultBlockState(), 3);
                for (int y = 0; y < SIZE_Y; y++) {
                    level.setBlock(origin.offset(x, y, z), Blocks.AIR.defaultBlockState(), 3);
                }
            }
        }
        for (int y = 0; y < SIZE_Y; y++) {
            for (int z = 0; z < SIZE_Z; z++) {
                for (int x = 0; x < SIZE_X; x++) {
                    byte kind = spec[(y * SIZE_Z + z) * SIZE_X + x];
                    BlockState state = switch (kind) {
                        case 1 -> Blocks.REDSTONE_WIRE.defaultBlockState();
                        case 2 -> Blocks.STONE.defaultBlockState();
                        case 3 -> Blocks.REDSTONE_BLOCK.defaultBlockState();
                        default -> Blocks.AIR.defaultBlockState();
                    };
                    level.setBlock(origin.offset(x, y, z), state, 3);
                }
            }
        }
        int[] states = new int[SIZE_X * SIZE_Y * SIZE_Z];
        int index = 0;
        for (int y = 0; y < SIZE_Y; y++) {
            for (int z = 0; z < SIZE_Z; z++) {
                for (int x = 0; x < SIZE_X; x++) {
                    states[index++] = net.minecraft.world.level.block.Block.getId(
                            level.getBlockState(origin.offset(x, y, z)));
                }
            }
        }
        return states;
    }
}
