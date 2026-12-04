package io.mikaple.crythst.boost.nativebridge;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class UpdateRecordTest {
    @Test
    void layoutIsTwelveLittleEndianNativeLongs() {
        assertEquals(12, UpdateRecord.FIELDS);
        assertEquals(96, UpdateRecord.BYTES);
        assertEquals(0, UpdateRecord.offset(UpdateRecord.KIND));
        assertEquals(8, UpdateRecord.offset(UpdateRecord.POS));
        assertEquals(88, UpdateRecord.offset(UpdateRecord.RESERVED));

        ByteBuffer buffer = ByteBuffer.allocateDirect(UpdateRecord.BYTES)
                .order(ByteOrder.nativeOrder());
        buffer.putLong(UpdateRecord.offset(UpdateRecord.KIND), UpdateRecord.KIND_SHAPE);
        buffer.putLong(UpdateRecord.offset(UpdateRecord.POS), 0x1122334455667788L);
        assertEquals(UpdateRecord.KIND_SHAPE,
                buffer.getLong(UpdateRecord.offset(UpdateRecord.KIND)));
        assertEquals(0x1122334455667788L,
                buffer.getLong(UpdateRecord.offset(UpdateRecord.POS)));
    }

    @Test
    void kindsAreDistinct() {
        assertNotEquals(UpdateRecord.KIND_SIMPLE, UpdateRecord.KIND_FULL);
        assertNotEquals(UpdateRecord.KIND_FULL, UpdateRecord.KIND_MULTI);
        assertNotEquals(UpdateRecord.KIND_MULTI, UpdateRecord.KIND_SHAPE);
        assertNotEquals(UpdateRecord.EXEC_SIMPLE, UpdateRecord.EXEC_MULTI_INIT);
    }
}
