package io.mikaple.crythst.boost.nativebridge;

import java.nio.ByteBuffer;

/** Java wrapper for the Rust redstone-wire helpers. */
public final class NativeWire {
    public static final byte KIND_AIR = 0;
    public static final byte KIND_WIRE = 1;
    public static final byte KIND_CONDUCTOR = 2;
    public static final byte KIND_OTHER = 3;

    private NativeWire() {
    }

    /** Exact JDK HashSet iteration order for `{pos} ∪ pos.relative(Direction.values())`. */
    public static long[] sourceOrder(long packedPos) {
        try {
            return NativeBridge.wireSourceOrder(packedPos);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Solves a fixed-point wire grid.
     *
     * <p>Input: 8 native longs (minX,minY,minZ,sizeX,sizeY,sizeZ,cellCount,0)
     * followed by `cellCount` 4-byte cells `(kind, blockSignal, power, pad)`.
     * Output: `cellCount` bytes, one final power per cell.</p>
     *
     * @return the number of cells, or -1 on error
     */
    public static int solve(ByteBuffer input, ByteBuffer output) {
        return NativeBridge.wireSolve(input, output);
    }
}
