package io.mikaple.crythst.boost.nativebridge;

import java.nio.ByteBuffer;

/** Read-only snapshot of the Rust engine counters. */
public record NativeStats(
        long pushes,
        long executed,
        long skippedAir,
        long skippedLimit,
        long maxDepth,
        long sections,
        long unknownSections,
        long resets,
        long batches,
        long lastBatch,
        long totalBatch,
        long skippedNoop
) {
    public static final int BYTES = 16 * 8;

    public static NativeStats read(ByteBuffer buffer) {
        return new NativeStats(
                buffer.getLong(0),
                buffer.getLong(8),
                buffer.getLong(16),
                buffer.getLong(24),
                buffer.getLong(32),
                buffer.getLong(40),
                buffer.getLong(48),
                buffer.getLong(56),
                buffer.getLong(64),
                buffer.getLong(72),
                buffer.getLong(80),
                buffer.getLong(88)
        );
    }

    public NativeStats plus(NativeStats other) {
        return new NativeStats(
                pushes + other.pushes,
                executed + other.executed,
                skippedAir + other.skippedAir,
                skippedLimit + other.skippedLimit,
                Math.max(maxDepth, other.maxDepth),
                sections + other.sections,
                unknownSections + other.unknownSections,
                resets + other.resets,
                batches + other.batches,
                Math.max(lastBatch, other.lastBatch),
                totalBatch + other.totalBatch,
                skippedNoop + other.skippedNoop
        );
    }
}
