//! Fixed-size counters exported to Java.

#[repr(C)]
#[derive(Clone, Copy, Debug, Default)]
pub struct Stats {
    /// Number of update records accepted from Java.
    pub pushes: u64,
    /// Number of executable records returned to Java.
    pub executed: u64,
    /// Updates skipped because the target position is air.
    pub skipped_air: u64,
    /// Updates skipped by the chained-update limit.
    pub skipped_limit: u64,
    /// Deepest value of the pending stack observed.
    pub max_depth: u64,
    /// Number of mirrored sections.
    pub sections: u64,
    /// Air checks that had no mirrored section (executed conservatively).
    pub unknown_sections: u64,
    /// Explicit resets (exceptions / configuration changes).
    pub resets: u64,
    /// Number of `step` calls that ingested input.
    pub batches: u64,
    /// Records ingested by the most recent batch.
    pub last_batch: u64,
    /// Records ingested across all batches.
    pub total_batch: u64,
    /// Updates skipped because the target block's vanilla method is a no-op.
    pub skipped_noop: u64,
    pub reserved1: u64,
    pub reserved2: u64,
    pub reserved3: u64,
    pub reserved4: u64,
}

pub const STATS_WORDS: usize = 16;
const _: () = assert!(core::mem::size_of::<Stats>() == STATS_WORDS * 8);
