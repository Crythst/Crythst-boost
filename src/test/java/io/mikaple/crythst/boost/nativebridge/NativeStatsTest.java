package io.mikaple.crythst.boost.nativebridge;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.assertEquals;

class NativeStatsTest {
    @Test
    void readsEveryCounterInOrder() {
        ByteBuffer buffer = ByteBuffer.allocateDirect(NativeStats.BYTES)
                .order(ByteOrder.nativeOrder());
        for (int index = 0; index < 16; index++) {
            buffer.putLong(index * 8, index);
        }
        NativeStats stats = NativeStats.read(buffer);
        assertEquals(0, stats.pushes());
        assertEquals(1, stats.executed());
        assertEquals(2, stats.skippedAir());
        assertEquals(3, stats.skippedLimit());
        assertEquals(4, stats.maxDepth());
        assertEquals(5, stats.sections());
        assertEquals(6, stats.unknownSections());
        assertEquals(7, stats.resets());
        assertEquals(8, stats.batches());
        assertEquals(9, stats.lastBatch());
        assertEquals(10, stats.totalBatch());
        assertEquals(11, stats.skippedNoop());
    }

    @Test
    void plusAggregatesCountersAndTakesMaximumBatch() {
        NativeStats a = new NativeStats(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12);
        NativeStats b = new NativeStats(10, 20, 30, 40, 3, 60, 70, 80, 90, 5, 110, 120);
        NativeStats sum = a.plus(b);
        assertEquals(11, sum.pushes());
        assertEquals(22, sum.executed());
        assertEquals(33, sum.skippedAir());
        assertEquals(44, sum.skippedLimit());
        assertEquals(5, sum.maxDepth());
        assertEquals(66, sum.sections());
        assertEquals(77, sum.unknownSections());
        assertEquals(88, sum.resets());
        assertEquals(99, sum.batches());
        assertEquals(10, sum.lastBatch());
        assertEquals(121, sum.totalBatch());
        assertEquals(132, sum.skippedNoop());
    }
}
