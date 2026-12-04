package io.mikaple.crythst.boost;

import io.mikaple.crythst.boost.nativebridge.NativeBridge;
import io.mikaple.crythst.boost.nativebridge.NativeWire;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashSet;
import java.util.Random;
import java.util.Set;

/**
 * Random checks for the Rust wire helper:
 *
 * <ul>
 *   <li>the seven-source order must match a real JDK {@code HashSet};</li>
 *   <li>the fixed-point solver must match an independent Java reference.</li>
 * </ul>
 */
public final class WireRandomTest {
    public record Result(boolean passed, String message) {
    }

    private WireRandomTest() {
    }

    public static Result run(int cases) {
        if (!NativeBridge.AVAILABLE) {
            return new Result(false, "native library unavailable: " + NativeBridge.LOAD_ERROR);
        }
        Random random = new Random(0x5EED_1234_ABCDL ^ cases);
        int orderCases = Math.max(100, cases * 10);
        for (int i = 0; i < orderCases; i++) {
            int x = random.nextInt(2001) - 1000;
            int y = random.nextInt(65) - 32;
            int z = random.nextInt(2001) - 1000;
            BlockPos pos = new BlockPos(x, y, z);

            Set<BlockPos> expectedSet = new HashSet<>();
            expectedSet.add(pos);
            for (Direction direction : Direction.values()) {
                expectedSet.add(pos.relative(direction));
            }
            long[] expected = new long[7];
            int slot = 0;
            for (BlockPos updatePos : expectedSet) {
                expected[slot++] = updatePos.asLong();
            }
            long[] actual = NativeWire.sourceOrder(pos.asLong());
            if (actual == null || actual.length != 7) {
                return new Result(false, "sourceOrder returned null/wrong length at " + pos);
            }
            for (int index = 0; index < 7; index++) {
                if (actual[index] != expected[index]) {
                    return new Result(false, "sourceOrder mismatch at " + pos + " index " + index
                            + ": native=" + actual[index] + " java=" + expected[index]);
                }
            }
        }

        int solverCases = Math.max(50, cases);
        for (int i = 0; i < solverCases; i++) {
            int sizeX = 1 + random.nextInt(5);
            int sizeY = 1 + random.nextInt(3);
            int sizeZ = 1 + random.nextInt(5);
            int minX = random.nextInt(101) - 50;
            int minY = random.nextInt(33) - 16;
            int minZ = random.nextInt(101) - 50;
            int count = sizeX * sizeY * sizeZ;
            byte[] kinds = new byte[count];
            byte[] signals = new byte[count];
            byte[] powers = new byte[count];
            for (int cell = 0; cell < count; cell++) {
                int kind = random.nextInt(4);
                kinds[cell] = (byte) kind;
                signals[cell] = (byte) (random.nextInt(16));
                powers[cell] = (byte) (kind == NativeWire.KIND_WIRE ? random.nextInt(16) : 0);
            }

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
            for (int cell = 0; cell < count; cell++) {
                int offset = 64 + cell * 4;
                input.put(offset, kinds[cell]);
                input.put(offset + 1, signals[cell]);
                input.put(offset + 2, powers[cell]);
                input.put(offset + 3, (byte) 0);
            }

            ByteBuffer output = ByteBuffer.allocateDirect(count).order(ByteOrder.nativeOrder());
            int solved = NativeWire.solve(input, output);
            if (solved != count) {
                return new Result(false, "wireSolve returned " + solved + " instead of " + count);
            }
            byte[] expectedPowers = referenceSolve(kinds, signals, powers,
                    minX, minY, minZ, sizeX, sizeY, sizeZ);
            for (int cell = 0; cell < count; cell++) {
                byte actual = output.get(cell);
                if (actual != expectedPowers[cell]) {
                    return new Result(false, "solver mismatch case " + i + " cell " + cell
                            + ": native=" + actual + " reference=" + expectedPowers[cell]);
                }
            }
        }
        return new Result(true, orderCases + " source-order cases and "
                + solverCases + " solver cases matched");
    }

    private static byte[] referenceSolve(byte[] kinds, byte[] signals, byte[] powers,
                                         int minX, int minY, int minZ,
                                         int sizeX, int sizeY, int sizeZ) {
        byte[] current = powers.clone();
        int count = kinds.length;
        for (int pass = 0; pass < 16; pass++) {
            byte[] snapshot = current.clone();
            boolean changed = false;
            for (int y = 0; y < sizeY; y++) {
                for (int z = 0; z < sizeZ; z++) {
                    for (int x = 0; x < sizeX; x++) {
                        int index = (y * sizeZ + z) * sizeX + x;
                        if (kinds[index] != NativeWire.KIND_WIRE) {
                            continue;
                        }
                        int signal = signals[index] & 0xff;
                        int target;
                        if (signal == 15) {
                            target = 15;
                        } else {
                            int incoming = 0;
                            boolean aboveConductor = kind(kinds, x, y + 1, z,
                                    sizeX, sizeY, sizeZ) == NativeWire.KIND_CONDUCTOR;
                            int[][] horizontal = {{-1, 0}, {1, 0}, {0, -1}, {0, 1}};
                            for (int[] offset : horizontal) {
                                int nx = x + offset[0];
                                int nz = z + offset[1];
                                int neighborKind = kind(kinds, nx, y, nz, sizeX, sizeY, sizeZ);
                                if (neighborKind < 0) {
                                    continue;
                                }
                                if (neighborKind == NativeWire.KIND_WIRE) {
                                    incoming = Math.max(incoming, power(snapshot, nx, y, nz,
                                            sizeX, sizeY, sizeZ));
                                }
                                if (neighborKind == NativeWire.KIND_CONDUCTOR && !aboveConductor) {
                                    incoming = Math.max(incoming, power(snapshot, nx, y + 1, nz,
                                            sizeX, sizeY, sizeZ));
                                } else if (neighborKind != NativeWire.KIND_CONDUCTOR) {
                                    incoming = Math.max(incoming, power(snapshot, nx, y - 1, nz,
                                            sizeX, sizeY, sizeZ));
                                }
                            }
                            target = Math.max(signal, incoming == 0 ? 0 : incoming - 1);
                        }
                        if ((current[index] & 0xff) != target) {
                            current[index] = (byte) target;
                            changed = true;
                        }
                    }
                }
            }
            if (!changed) {
                break;
            }
        }
        return current;
    }

    private static int kind(byte[] kinds, int x, int y, int z,
                            int sizeX, int sizeY, int sizeZ) {
        if (x < 0 || y < 0 || z < 0 || x >= sizeX || y >= sizeY || z >= sizeZ) {
            return -1;
        }
        return kinds[(y * sizeZ + z) * sizeX + x] & 0xff;
    }

    private static int power(byte[] powers, int x, int y, int z,
                             int sizeX, int sizeY, int sizeZ) {
        if (x < 0 || y < 0 || z < 0 || x >= sizeX || y >= sizeY || z >= sizeZ) {
            return 0;
        }
        int index = (y * sizeZ + z) * sizeX + x;
        return (powers[index] & 0xff);
    }
}
