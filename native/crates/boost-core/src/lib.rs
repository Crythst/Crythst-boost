//! Pure-Rust core of the Crythst Boost block-update engine.
//!
//! The engine mirrors the *scheduling* half of vanilla's
//! `CollectingNeighborUpdater` exactly (stack, per-layer additions, chained
//! update limit and direction order). Actual block behaviour stays in Java;
//! the engine only decides which positions need a callback and skips updates
//! that provably cannot do anything (air positions).
//!
//! Keeping this crate free of JNI makes the ordering and filtering rules
//! testable on their own and usable by a future region-tick host.

mod engine;
mod fasthash;
mod mask;
mod pos;
mod record;
mod stats;
mod tick;
pub mod wiregraph;
pub mod wire;

pub use engine::{Engine, Exec, StepResult};
pub use mask::SectionMask;
pub use pos::{pack, unpack, Direction, SECTION_SHIFT};
pub use record::{
    RawRecord, EXEC_FULL, EXEC_MULTI_DIR, EXEC_MULTI_INIT, EXEC_SHAPE, EXEC_SIMPLE, KIND_FULL,
    KIND_MULTI, KIND_SHAPE, KIND_SIMPLE, RECORD_BYTES, RECORD_FIELDS,
};
pub use stats::Stats;
pub use tick::TickIndex;
