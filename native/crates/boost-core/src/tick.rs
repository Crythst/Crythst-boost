//! Native next-tick index for vanilla `LevelTicks`.
//!
//! This deliberately does **not** replace `LevelChunkTicks`: that class remains
//! the source of truth for persistence and for the exact
//! `ScheduledTick.INTRA_TICK_DRAIN_ORDER`. The native index only replaces the
//! O(chunks) scan of `nextTickForContainer`, which is the expensive part when
//! many chunks are loaded.
//!
//! Entries are lazily invalidated: `put` may leave stale heap entries; `begin_due`
//! checks the authoritative map before moving an entry to the pending batch.

use std::cmp::{Ordering, Reverse};
use std::collections::{BinaryHeap, HashMap, VecDeque};

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
struct HeapEntry {
    tick: i64,
    key: i64,
    seq: u64,
}

impl Ord for HeapEntry {
    fn cmp(&self, other: &Self) -> Ordering {
        self.tick
            .cmp(&other.tick)
            .then_with(|| self.key.cmp(&other.key))
            .then_with(|| self.seq.cmp(&other.seq))
    }
}

impl PartialOrd for HeapEntry {
    fn partial_cmp(&self, other: &Self) -> Option<Ordering> {
        Some(self.cmp(other))
    }
}

#[derive(Default)]
pub struct TickIndex {
    heap: BinaryHeap<Reverse<HeapEntry>>,
    map: HashMap<i64, i64>,
    pending: VecDeque<(i64, i64)>,
    seq: u64,
    pub puts: u64,
    pub removes: u64,
    pub stale: u64,
    pub due: u64,
}

impl TickIndex {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn put(&mut self, key: i64, tick: i64) {
        if self.map.get(&key) == Some(&tick) {
            return;
        }
        self.map.insert(key, tick);
        self.seq = self.seq.wrapping_add(1);
        self.heap.push(Reverse(HeapEntry {
            tick,
            key,
            seq: self.seq,
        }));
        self.puts += 1;
    }

    pub fn remove(&mut self, key: i64) {
        if self.map.remove(&key).is_some() {
            self.removes += 1;
        }
    }

    pub fn clear(&mut self) {
        self.heap.clear();
        self.map.clear();
        self.pending.clear();
    }

    pub fn rebuild(&mut self, entries: impl IntoIterator<Item = (i64, i64)>) {
        self.clear();
        for (key, tick) in entries {
            self.map.insert(key, tick);
            self.seq = self.seq.wrapping_add(1);
            self.heap.push(Reverse(HeapEntry {
                tick,
                key,
                seq: self.seq,
            }));
        }
    }

    pub fn len(&self) -> usize {
        self.map.len()
    }

    pub fn is_empty(&self) -> bool {
        self.map.is_empty()
    }

    /// Snapshots every entry whose stored tick is `<= current_tick` into the
    /// pending batch. Entries are removed from the live index, matching
    /// vanilla `sortContainersToTick` moving due containers out of
    /// `nextTickForContainer`.
    pub fn begin_due(&mut self, current_tick: i64) -> usize {
        self.pending.clear();
        loop {
            let Some(&Reverse(entry)) = self.heap.peek() else {
                break;
            };
            if entry.tick > current_tick {
                break;
            }
            self.heap.pop();
            match self.map.get(&entry.key) {
                Some(&authoritative) if authoritative == entry.tick => {
                    self.map.remove(&entry.key);
                    self.pending.push_back((entry.tick, entry.key));
                    self.due += 1;
                }
                _ => {
                    self.stale += 1;
                }
            }
        }
        self.pending.len()
    }

    pub fn pending_len(&self) -> usize {
        self.pending.len()
    }

    /// Pops up to `capacity` pending `(tick, key)` pairs.
    pub fn poll_pending(&mut self, capacity: usize) -> Vec<(i64, i64)> {
        let count = capacity.min(self.pending.len());
        self.pending.drain(..count).collect()
    }

    /// Re-inserts a blocked entry (its chunk is not tickable this tick) without
    /// changing the authoritative map value.
    pub fn reinsert(&mut self, key: i64, tick: i64) {
        self.seq = self.seq.wrapping_add(1);
        self.heap.push(Reverse(HeapEntry {
            tick,
            key,
            seq: self.seq,
        }));
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn orders_by_tick_then_key() {
        let mut index = TickIndex::new();
        index.put(5, 10);
        index.put(10, 100);
        index.put(20, 100);
        assert_eq!(index.begin_due(100), 3);
        let mut pending = index.poll_pending(10);
        pending.sort();
        assert_eq!(pending, vec![(10, 5), (100, 10), (100, 20)]);
        assert!(index.is_empty());
    }

    #[test]
    fn stale_entry_is_ignored() {
        let mut index = TickIndex::new();
        index.put(1, 10);
        index.put(1, 20);
        assert_eq!(index.begin_due(30), 1);
        assert_eq!(index.poll_pending(10), vec![(20, 1)]);
        assert_eq!(index.stale, 1);
    }

    #[test]
    fn removed_entry_is_not_returned() {
        let mut index = TickIndex::new();
        index.put(1, 10);
        index.remove(1);
        assert_eq!(index.begin_due(30), 0);
        assert!(index.is_empty());
    }

    #[test]
    fn only_due_entries_are_snapshotted() {
        let mut index = TickIndex::new();
        index.put(1, 10);
        index.put(2, 20);
        index.put(3, 5);
        assert_eq!(index.begin_due(10), 2);
        let mut pending = index.poll_pending(10);
        pending.sort();
        assert_eq!(pending, vec![(5, 3), (10, 1)]);
        assert_eq!(index.pending_len(), 0);
        assert_eq!(index.len(), 1);
        assert_eq!(index.begin_due(20), 1);
        assert_eq!(index.poll_pending(10), vec![(20, 2)]);
        assert!(index.is_empty());
    }

    #[test]
    fn reinsert_does_not_change_authoritative_map() {
        let mut index = TickIndex::new();
        index.put(1, 10);
        assert_eq!(index.begin_due(10), 1);
        index.reinsert(1, 10);
        assert!(index.is_empty());
        assert_eq!(index.begin_due(10), 0);
    }

    #[test]
    fn rebuild_replaces_everything() {
        let mut index = TickIndex::new();
        index.put(1, 10);
        index.rebuild([(2, 5), (3, 6)]);
        assert_eq!(index.len(), 2);
        assert_eq!(index.begin_due(10), 2);
        let mut pending = index.poll_pending(10);
        pending.sort();
        assert_eq!(pending, vec![(5, 2), (6, 3)]);
    }
}
