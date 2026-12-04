package io.mikaple.crythst.boost.nativebridge;

/**
 * Field indices and kind constants for the fixed-size record shared with Rust.
 *
 * <p>The Rust side is authoritative for the layout; this class only mirrors it.
 * Every field is a 64-bit integer and the buffer must use
 * {@link java.nio.ByteOrder#nativeOrder()}.</p>
 */
public final class UpdateRecord {
    public static final int FIELDS = 12;
    public static final int BYTES = FIELDS * 8;

    public static final int KIND = 0;
    public static final int POS = 1;
    public static final int AUX_POS = 2;
    public static final int STATE_ID = 3;
    public static final int BLOCK_ID = 4;
    public static final int ORIENTATION = 5;
    public static final int DIRECTION = 6;
    public static final int UPDATE_FLAGS = 7;
    public static final int UPDATE_LIMIT = 8;
    public static final int MOVED_BY_PISTON = 9;
    public static final int STATE_AIR = 10;
    public static final int RESERVED = 11;

    /** Java -> native. */
    public static final int KIND_SIMPLE = 1;
    public static final int KIND_FULL = 2;
    public static final int KIND_MULTI = 3;
    public static final int KIND_SHAPE = 4;

    /** Native -> Java. */
    public static final int EXEC_SIMPLE = 1;
    public static final int EXEC_FULL = 2;
    public static final int EXEC_MULTI_DIR = 3;
    public static final int EXEC_SHAPE = 4;
    public static final int EXEC_MULTI_INIT = 5;

    private UpdateRecord() {
    }

    public static int offset(int field) {
        return field * 8;
    }
}
