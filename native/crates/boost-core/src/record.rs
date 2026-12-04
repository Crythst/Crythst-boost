//! Fixed-size records shared with Java through a direct `ByteBuffer`.
//!
//! Every field is a 64-bit little/native-endian integer so the layout is
//! identical on every supported JVM/CPU combination. Java writes the same
//! order with `ByteBuffer.order(ByteOrder.nativeOrder())`.

use core::ptr;

pub const RECORD_FIELDS: usize = 12;
pub const RECORD_BYTES: usize = RECORD_FIELDS * 8;

// Input kinds (Java -> native).
pub const KIND_SIMPLE: u64 = 1;
pub const KIND_FULL: u64 = 2;
pub const KIND_MULTI: u64 = 3;
pub const KIND_SHAPE: u64 = 4;

// Executable output kinds (native -> Java).
pub const EXEC_SIMPLE: u64 = 1;
pub const EXEC_FULL: u64 = 2;
pub const EXEC_MULTI_DIR: u64 = 3;
pub const EXEC_SHAPE: u64 = 4;
/// Java must lazily initialise the `MultiNeighborUpdate` orientation exactly
/// once (vanilla consumes `level.getRandom()` here) and then call
/// `resolveMultiOrientation`.
pub const EXEC_MULTI_INIT: u64 = 5;

/// `repr(C)` with twelve `u64` fields: size 96, alignment 8.
#[repr(C)]
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct RawRecord {
    pub kind: u64,
    pub pos: i64,
    pub aux_pos: i64,
    pub state_id: u64,
    pub block_id: u64,
    pub orientation: i64,
    pub direction: i64,
    pub update_flags: u64,
    pub update_limit: i64,
    pub moved_by_piston: u64,
    pub state_air: u64,
    pub reserved: u64,
}

impl RawRecord {
    /// Reads one record from a native-memory address. The caller guarantees
    /// that at least `RECORD_BYTES` bytes are readable.
    ///
    /// # Safety
    /// `ptr` must be valid for `RECORD_BYTES` bytes for the duration of the
    /// copy. The source is treated as plain bytes; no alignment is required.
    #[inline]
    pub unsafe fn read(ptr: *const u8) -> Self {
        let mut record = Self::default();
        ptr::copy_nonoverlapping(
            ptr,
            &mut record as *mut Self as *mut u8,
            RECORD_BYTES,
        );
        record
    }

    /// Writes one record to a native-memory address.
    ///
    /// # Safety
    /// `ptr` must be valid for writes of `RECORD_BYTES` bytes. No alignment
    /// is required.
    #[inline]
    pub unsafe fn write(&self, ptr: *mut u8) {
        ptr::copy_nonoverlapping(
            self as *const Self as *const u8,
            ptr,
            RECORD_BYTES,
        );
    }
}

const _: () = assert!(core::mem::size_of::<RawRecord>() == RECORD_BYTES);

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn record_is_packed_c_layout() {
        assert_eq!(core::mem::size_of::<RawRecord>(), 96);
        assert_eq!(core::mem::align_of::<RawRecord>(), 8);
        let record = RawRecord {
            kind: KIND_FULL,
            pos: 123,
            aux_pos: -456,
            state_id: 7,
            block_id: 9,
            orientation: -1,
            direction: 2,
            update_flags: 3,
            update_limit: 4,
            moved_by_piston: 1,
            state_air: 0,
            reserved: 0,
        };
        let mut bytes = [0u8; RECORD_BYTES];
        unsafe { record.write(bytes.as_mut_ptr()) };
        let copy = unsafe { RawRecord::read(bytes.as_ptr()) };
        assert_eq!(record, copy);
    }
}
