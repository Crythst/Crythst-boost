package io.mikaple.crythst.boost.nativebridge;

import java.nio.ByteBuffer;

/**
 * Raw JNI surface. All state is addressed by an opaque {@code long} handle;
 * no Java object is retained natively.
 */
public final class NativeBridge {
    public static final boolean AVAILABLE;
    public static final String LOAD_ERROR;

    private NativeBridge() {
    }

    public static boolean available() {
        return AVAILABLE;
    }

    public static native long createEngine(int maxChained, boolean skipAir, boolean skipNoop,
                                           boolean redstoneExperiments);

    public static native void destroyEngine(long handle);

    public static native int setSectionMask(long handle, int sectionX, int sectionY, int sectionZ, long[] mask);

    public static native int setSectionStates(long handle, int sectionX, int sectionY, int sectionZ, int[] states);

    public static native int setStateFlags(long handle, byte[] flags);

    public static native int setStatePowers(long handle, byte[] powers);

    public static native void setWireCallbackCache(long handle, boolean enabled);

    public static native void setSuppressWireCallbacks(long handle, boolean enabled);

    public static native void setWireGraphEnabled(long handle, boolean enabled);

    public static native void wireGraphEnqueue(long handle, long packedPos);

    public static native int wireGraphEnqueueBatch(long handle, long[] positions, int count);

    public static native int wireGraphPositions(long handle, long[] output);

    public static native void wireGraphRemove(long handle, long packedPos);

    public static native int wireGraphDrain(long handle, ByteBuffer output, int capacity);

    public static native int wireTargetPower(long handle, long packedPos, int blockSignal);

    public static native int wireTargetFull(long handle, long packedPos);

    public static native void removeSection(long handle, int sectionX, int sectionY, int sectionZ);

    public static native void clearSections(long handle);

    public static native boolean hasSection(long handle, int sectionX, int sectionY, int sectionZ);

    public static native void setBlock(long handle, long packedPos, int stateId, boolean air);

    public static native void setConfig(long handle, boolean skipAir, boolean skipNoop, int maxChained);

    /**
     * Ingests {@code inputCount} records from {@code input} and writes at most
     * one executable record to {@code output}.
     *
     * @return {@code 1} when a record was written, {@code 0} when the cascade
     *         is idle, {@code -1} on a native/protocol error
     */
    public static native int step(long handle, ByteBuffer input, int inputCount, ByteBuffer output);

    /**
     * Supplies the lazily initialised orientation index for the top
     * {@code MultiNeighborUpdate}. Returns {@code 0} on success.
     */
    public static native int resolveMultiOrientation(long handle, int orientationIndex);

    public static native void reset(long handle);

    public static native int getStats(long handle, ByteBuffer output);

    // ------------------------------------------------------------------
    // Optional scheduled-tick next-index (LevelChunkTicks stays authoritative)
    // ------------------------------------------------------------------

    public static native long tickIndexCreate();

    public static native void tickIndexDestroy(long handle);

    public static native void tickIndexPut(long handle, long chunkKey, long triggerTick);

    public static native void tickIndexRemove(long handle, long chunkKey);

    public static native void tickIndexClear(long handle);

    /** Input is `count` pairs of `(chunkKey, triggerTick)` as native longs. */
    public static native int tickIndexRebuild(long handle, ByteBuffer input, int count);

    public static native int tickIndexBeginDue(long handle, long currentTick);

    /** Output is up to `capacity` pairs of `(chunkKey, triggerTick)` as native longs. */
    public static native int tickIndexPollPending(long handle, ByteBuffer output, int capacity);

    public static native int tickIndexSize(long handle);

    public static native long[] wireSourceOrder(long packedPos);

    public static native int wireSolve(ByteBuffer input, ByteBuffer output);

    public static native int recordBytes();

    public static native int recordFields();

    static {
        boolean available = false;
        String error = "not loaded";
        try {
            NativeLoader.load();
            available = NativeLoader.isLoaded();
            // A tiny sanity check guards against a stale binary with a
            // different record layout.
            if (available && recordBytes() != UpdateRecord.BYTES) {
                error = "native record size mismatch: " + recordBytes() + " != " + UpdateRecord.BYTES;
                available = false;
            }
        } catch (Throwable t) {
            error = t.getMessage();
            if (error == null || error.isBlank()) {
                error = t.toString();
            }
        }
        AVAILABLE = available;
        LOAD_ERROR = error;
    }
}
