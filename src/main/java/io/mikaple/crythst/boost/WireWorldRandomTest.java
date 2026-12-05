package io.mikaple.crythst.boost;

import io.mikaple.crythst.boost.optimization.NativeWireGraphEvaluator;
import io.mikaple.crythst.boost.optimization.NativeWireNetworkEvaluator;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Random final-state and per-operation comparison for the experimental
 * native wire evaluators. Builds identical circuits, then applies the same
 * source toggles one at a time and compares every block state after each
 * operation.
 */
public final class WireWorldRandomTest {
    public record Result(boolean passed, String message) {
    }

    private static final int SIZE_X = 7;
    private static final int SIZE_Y = 3;
    private static final int SIZE_Z = 7;
    private static final int OPS = 8;
    private static final BlockPos NATIVE_ORIGIN = new BlockPos(12000, 100, 12000);
    private static final BlockPos VANILLA_ORIGIN = new BlockPos(12000, 100, 12040);

    private WireWorldRandomTest() {
    }

    public static Result run(ServerLevel level, int cases) {
        if (!BoostConfig.get().nativeWireNetwork && !BoostConfig.get().nativeWireGraph) {
            return new Result(false, "nativeWireNetwork/nativeWireGraph is disabled");
        }
        Random random = new Random(0xC0FFEE_1234L ^ cases);
        try {
            for (int test = 0; test < cases; test++) {
                byte[] spec = randomSpec(random);
                NativeWireNetworkEvaluator.forceVanilla = true;
                NativeWireGraphEvaluator.forceVanilla = true;
                build(level, NATIVE_ORIGIN, spec);
                build(level, VANILLA_ORIGIN, spec);

                List<Integer> toggles = new ArrayList<>();
                for (int i = 0; i < spec.length; i++) {
                    if (spec[i] != 1) {
                        toggles.add(i);
                    }
                }
                if (toggles.isEmpty()) {
                    continue;
                }
                for (int op = 0; op < OPS; op++) {
                    int cell = toggles.get(random.nextInt(toggles.size()));
                    int x = cell % SIZE_X;
                    int z = (cell / SIZE_X) % SIZE_Z;
                    int y = cell / (SIZE_X * SIZE_Z);

                    // Native graph operation.
                    NativeWireNetworkEvaluator.forceVanilla = false;
                    NativeWireGraphEvaluator.forceVanilla = false;
                    applyToggle(level, NATIVE_ORIGIN, x, y, z);
                    int[] nativeStates = sample(level, NATIVE_ORIGIN);

                    // Vanilla operation on the second circuit.
                    NativeWireNetworkEvaluator.forceVanilla = true;
                    NativeWireGraphEvaluator.forceVanilla = true;
                    applyToggle(level, VANILLA_ORIGIN, x, y, z);
                    int[] vanillaStates = sample(level, VANILLA_ORIGIN);

                    for (int index = 0; index < nativeStates.length; index++) {
                        if (nativeStates[index] != vanillaStates[index]) {
                            int lx = index % SIZE_X;
                            int lz = (index / SIZE_X) % SIZE_Z;
                            int ly = index / (SIZE_X * SIZE_Z);
                            net.minecraft.world.level.block.state.BlockState nativeState =
                                    net.minecraft.world.level.block.Block.stateById(nativeStates[index]);
                            net.minecraft.world.level.block.state.BlockState vanillaState =
                                    net.minecraft.world.level.block.Block.stateById(vanillaStates[index]);
                            CrythstBoost.LOGGER.error("WIREGRAPH mismatch spec={} local={},{},{}"
                                            + " native={} vanilla={} nativeId={} vanillaId={}",
                                    java.util.Arrays.toString(spec), lx, ly, lz,
                                    nativeState, vanillaState, nativeStates[index], vanillaStates[index]);
                            return new Result(false, "case " + test + " op " + op
                                    + " mismatch at local " + lx + "," + ly + "," + lz
                                    + ": native=" + nativeStates[index]
                                    + " vanilla=" + vanillaStates[index]);
                        }
                    }
                }
            }
        } finally {
            NativeWireNetworkEvaluator.forceVanilla = false;
            NativeWireGraphEvaluator.forceVanilla = false;
        }
        return new Result(true, cases + " random circuits matched after every operation");
    }

    private static byte[] randomSpec(Random random) {
        byte[] cells = new byte[SIZE_X * SIZE_Y * SIZE_Z];
        for (int index = 0; index < cells.length; index++) {
            int roll = random.nextInt(100);
            cells[index] = roll < 35 ? (byte) 1 : roll < 55 ? (byte) 2 : 0;
        }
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

    private static void build(ServerLevel level, BlockPos origin, byte[] spec) {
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
    }

    private static void applyToggle(ServerLevel level, BlockPos origin, int x, int y, int z) {
        BlockPos pos = origin.offset(x, y, z);
        BlockState state = level.getBlockState(pos);
        level.setBlock(pos, state.is(Blocks.REDSTONE_BLOCK)
                ? Blocks.AIR.defaultBlockState()
                : Blocks.REDSTONE_BLOCK.defaultBlockState(), 3);
    }

    private static int[] sample(ServerLevel level, BlockPos origin) {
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
