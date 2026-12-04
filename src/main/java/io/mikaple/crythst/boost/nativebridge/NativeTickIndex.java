package io.mikaple.crythst.boost.nativebridge;

import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.Long2LongMap.Entry;
import it.unimi.dsi.fastutil.longs.Long2LongMaps;
import it.unimi.dsi.fastutil.objects.ObjectIterator;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Java wrapper around the optional native next-tick min-heap.
 *
 * <p>The authoritative scheduled ticks remain in {@code LevelChunkTicks};
 * this index only replaces the O(chunks) scan of
 * {@code nextTickForContainer}. Each entry is a {@code (chunkKey, triggerTick)}
 * pair.</p>
 */
public final class NativeTickIndex {
    private static final int POLL_CAPACITY = 4096;
    private static final int PAIR_BYTES = 16;

    private long handle;
    private final ByteBuffer output = allocate(POLL_CAPACITY);

    public NativeTickIndex() {
        this.handle = NativeBridge.tickIndexCreate();
        if (this.handle == 0) {
            throw new IllegalStateException("native tickIndexCreate returned a null handle");
        }
    }

    public void put(long chunkKey, long triggerTick) {
        if (handle != 0) {
            NativeBridge.tickIndexPut(handle, chunkKey, triggerTick);
        }
    }

    public void remove(long chunkKey) {
        if (handle != 0) {
            NativeBridge.tickIndexRemove(handle, chunkKey);
        }
    }

    public void clear() {
        if (handle != 0) {
            NativeBridge.tickIndexClear(handle);
        }
    }

    public void rebuild(Long2LongMap source) {
        if (handle == 0) {
            return;
        }
        int count = source.size();
        ByteBuffer input = allocate(Math.max(1, count));
        ObjectIterator<Entry> iterator = Long2LongMaps.fastIterator(source);
        int slot = 0;
        while (iterator.hasNext()) {
            Entry entry = iterator.next();
            input.putLong(slot * PAIR_BYTES, entry.getLongKey());
            input.putLong(slot * PAIR_BYTES + 8, entry.getLongValue());
            slot++;
        }
        NativeBridge.tickIndexRebuild(handle, input, count);
    }

    public boolean beginDue(long currentTick) {
        return handle != 0 && NativeBridge.tickIndexBeginDue(handle, currentTick) >= 0;
    }

    /** Returns the number of pending pairs written to the internal buffer. */
    public int pollPending() {
        if (handle == 0) {
            return 0;
        }
        return NativeBridge.tickIndexPollPending(handle, output, POLL_CAPACITY);
    }

    public long keyAt(int index) {
        return output.getLong(index * PAIR_BYTES);
    }

    public long tickAt(int index) {
        return output.getLong(index * PAIR_BYTES + 8);
    }

    public int size() {
        return handle == 0 ? 0 : NativeBridge.tickIndexSize(handle);
    }

    public void destroy() {
        if (handle != 0) {
            NativeBridge.tickIndexDestroy(handle);
            handle = 0;
        }
    }

    private static ByteBuffer allocate(int pairs) {
        return ByteBuffer.allocateDirect(Math.max(1, pairs) * PAIR_BYTES)
                .order(ByteOrder.nativeOrder());
    }
}
