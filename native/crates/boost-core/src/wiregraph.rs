//! Persistent wire graph groundwork for the next architecture.
//!
//! The previous experiments rebuilt a BFS + grid snapshot on every wire
//! cascade. This module is the replacement core: a long-lived node map plus an
//! incremental dirty queue. The engine will feed block writes into it and drain
//! only the affected wires.
//!
//! This file intentionally contains no world access. `Engine` supplies target
//! power from its section mirror; the graph only owns the incremental
//! node/dirty state and ordering.

use std::collections::{HashMap, HashSet, VecDeque};

/// A persistent graph of redstone-wire positions.
#[derive(Default)]
pub struct WireGraph {
    powers: HashMap<i64, u8>,
    dirty: VecDeque<i64>,
    queued: HashSet<i64>,
}

impl WireGraph {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn insert_wire(&mut self, pos: i64, power: u8) {
        self.powers.insert(pos, power);
        self.enqueue(pos);
    }

    pub fn remove_wire(&mut self, pos: i64) {
        self.powers.remove(&pos);
        self.queued.remove(&pos);
    }

    pub fn set_power(&mut self, pos: i64, power: u8) {
        self.powers.insert(pos, power);
    }

    pub fn power(&self, pos: i64) -> Option<u8> {
        self.powers.get(&pos).copied()
    }

    pub fn is_wire(&self, pos: i64) -> bool {
        self.powers.contains_key(&pos)
    }

    /// Enqueues a wire at most once. Repeated neighbour updates collapse into
    /// one worklist entry; the actual target check still runs once.
    pub fn enqueue(&mut self, pos: i64) {
        if self.queued.insert(pos) {
            self.dirty.push_back(pos);
        }
    }

    pub fn next_dirty(&mut self) -> Option<i64> {
        while let Some(pos) = self.dirty.pop_front() {
            self.queued.remove(&pos);
            if self.powers.contains_key(&pos) {
                return Some(pos);
            }
        }
        None
    }

    pub fn pending(&self) -> usize {
        self.queued.len()
    }

    pub fn len(&self) -> usize {
        self.powers.len()
    }

    pub fn is_empty(&self) -> bool {
        self.powers.is_empty()
    }

    pub fn positions(&self, output: &mut Vec<i64>) {
        output.extend(self.powers.keys().copied());
    }

    pub fn clear(&mut self) {
        self.powers.clear();
        self.dirty.clear();
        self.queued.clear();
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::pos::pack;

    #[test]
    fn dirty_queue_deduplicates() {
        let mut graph = WireGraph::new();
        let a = pack(0, 0, 0);
        let b = pack(1, 0, 0);
        graph.insert_wire(a, 0);
        graph.insert_wire(b, 0);
        graph.enqueue(a);
        graph.enqueue(b);
        assert_eq!(graph.pending(), 2);
        assert_eq!(graph.next_dirty(), Some(a));
        assert_eq!(graph.next_dirty(), Some(b));
        assert_eq!(graph.next_dirty(), None);
    }

    #[test]
    fn remove_clears_pending() {
        let mut graph = WireGraph::new();
        let pos = pack(0, 0, 0);
        graph.insert_wire(pos, 15);
        graph.remove_wire(pos);
        assert!(!graph.is_wire(pos));
        assert_eq!(graph.pending(), 0);
        assert_eq!(graph.next_dirty(), None);
    }

    #[test]
    fn power_round_trip() {
        let mut graph = WireGraph::new();
        let pos = pack(-1, 2, 3);
        graph.insert_wire(pos, 3);
        assert_eq!(graph.power(pos), Some(3));
        graph.set_power(pos, 14);
        assert_eq!(graph.power(pos), Some(14));
    }
}
