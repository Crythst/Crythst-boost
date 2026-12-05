//! Native helpers for vanilla redstone wire.
//!
//! `source_order` reproduces the exact `HashSet<BlockPos>` iteration order used
//! by `DefaultRedstoneWireEvaluator.updatePowerStrength`. `solve` is a
//! fixed-point wire-network solver used by the experimental evaluator and the
//! random parity test.

use crate::pos::{pack, unpack};

/// `Direction.values()` order in 26.3: DOWN, UP, NORTH, SOUTH, WEST, EAST.
const JAVA_DIRECTIONS: [(i32, i32, i32); 6] = [
    (0, -1, 0),
    (0, 1, 0),
    (0, 0, -1),
    (0, 0, 1),
    (-1, 0, 0),
    (1, 0, 0),
];

#[inline]
fn block_pos_hash(x: i32, y: i32, z: i32) -> u32 {
    ((y.wrapping_add(z.wrapping_mul(31))).wrapping_mul(31).wrapping_add(x)) as u32
}

/// Exact order of `Set<BlockPos> = {pos, pos.relative(Direction.values())}`
/// iterated by a default JDK `HashSet`.
///
/// Seven entries never resize a default HashSet; the table has 16 buckets.
/// Java 8+ appends collisions at the bucket tail, so insertion order inside a
/// bucket is stable. Iteration is bucket index 0..15, head to tail.
pub fn source_order(pos: i64) -> [i64; 7] {
    let (x, y, z) = unpack(pos);
    let mut values = [0i64; 7];
    let mut buckets = [0u8; 7];
    let mut insert = |index: usize, px: i32, py: i32, pz: i32| {
        let hash = block_pos_hash(px, py, pz);
        let spread = hash ^ (hash >> 16);
        values[index] = pack(px, py, pz);
        buckets[index] = (spread & 15) as u8;
    };
    insert(0, x, y, z);
    for (index, (dx, dy, dz)) in JAVA_DIRECTIONS.iter().enumerate() {
        insert(index + 1, x + dx, y + dy, z + dz);
    }
    let mut order = [0i64; 7];
    let mut slot = 0;
    // Seven entries never resize a default HashSet; iterating its 16 buckets
    // in order is equivalent to a stable bucketed sort of the insertion list.
    for bucket in 0..16u8 {
        for index in 0..7 {
            if buckets[index] == bucket {
                order[slot] = values[index];
                slot += 1;
            }
        }
    }
    order
}

pub const KIND_AIR: u8 = 0;
pub const KIND_WIRE: u8 = 1;
pub const KIND_CONDUCTOR: u8 = 2;
pub const KIND_OTHER: u8 = 3;

#[derive(Clone, Copy, Debug)]
pub struct Cell {
    pub kind: u8,
    pub block_signal: u8,
    pub power: u8,
}

#[derive(Clone, Debug)]
pub struct WireGrid {
    pub min_x: i32,
    pub min_y: i32,
    pub min_z: i32,
    pub size_x: usize,
    pub size_y: usize,
    pub size_z: usize,
    pub cells: Vec<Cell>,
}

impl WireGrid {
    #[inline]
    fn index(&self, x: i32, y: i32, z: i32) -> Option<usize> {
        let lx = x.checked_sub(self.min_x)?;
        let ly = y.checked_sub(self.min_y)?;
        let lz = z.checked_sub(self.min_z)?;
        if lx < 0 || ly < 0 || lz < 0 {
            return None;
        }
        let (lx, ly, lz) = (lx as usize, ly as usize, lz as usize);
        if lx >= self.size_x || ly >= self.size_y || lz >= self.size_z {
            return None;
        }
        Some((ly * self.size_z + lz) * self.size_x + lx)
    }

    #[inline]
    fn get(&self, x: i32, y: i32, z: i32) -> Option<Cell> {
        self.index(x, y, z).map(|index| self.cells[index])
    }

    #[inline]
    fn wire_power(&self, x: i32, y: i32, z: i32) -> u8 {
        match self.get(x, y, z) {
            Some(cell) if cell.kind == KIND_WIRE => cell.power,
            _ => 0,
        }
    }

    fn target_power(&self, x: i32, y: i32, z: i32, block_signal: u8) -> u8 {
        if block_signal == 15 {
            return 15;
        }
        let mut incoming = 0u8;
        for (dx, dz) in [(-1, 0), (1, 0), (0, -1), (0, 1)] {
            let nx = x + dx;
            let nz = z + dz;
            let Some(neighbor) = self.get(nx, y, nz) else {
                continue;
            };
            // Direct horizontal wire.
            if neighbor.kind == KIND_WIRE {
                incoming = incoming.max(neighbor.power);
            }
            let above_conductor = self
                .get(x, y + 1, z)
                .map(|cell| cell.kind == KIND_CONDUCTOR)
                .unwrap_or(false);
            if neighbor.kind == KIND_CONDUCTOR && !above_conductor {
                incoming = incoming.max(self.wire_power(nx, y + 1, nz));
            } else if neighbor.kind != KIND_CONDUCTOR {
                incoming = incoming.max(self.wire_power(nx, y - 1, nz));
            }
        }
        block_signal.max(incoming.saturating_sub(1))
    }

    /// Iterates to a fixed point. This is the experimental network solver; it
    /// does not claim to reproduce vanilla's interleaved callback order.
    pub fn solve(&mut self) -> usize {
        let mut changed_total = 0;
        for _ in 0..16 {
            let mut changed = 0;
            let snapshot = self.clone();
            for y in 0..self.size_y {
                for z in 0..self.size_z {
                    for x in 0..self.size_x {
                        let index = (y * self.size_z + z) * self.size_x + x;
                        let cell = self.cells[index];
                        if cell.kind != KIND_WIRE {
                            continue;
                        }
                        let wx = self.min_x + x as i32;
                        let wy = self.min_y + y as i32;
                        let wz = self.min_z + z as i32;
                        let target = snapshot.target_power(wx, wy, wz, cell.block_signal);
                        if target != cell.power {
                            self.cells[index].power = target;
                            changed += 1;
                        }
                    }
                }
            }
            changed_total += changed;
            if changed == 0 {
                break;
            }
        }
        changed_total
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::pos::pack;

    fn java_hash_set_order(pos: i64) -> [i64; 7] {
        // Independent re-implementation with the same JDK rules, used as a
        // second check on the bucket construction.
        let (x, y, z) = unpack(pos);
        let mut order = Vec::new();
        let mut buckets: Vec<Vec<i64>> = vec![Vec::new(); 16];
        let mut add = |px: i32, py: i32, pz: i32| {
            let h = ((py.wrapping_add(pz.wrapping_mul(31)))
                .wrapping_mul(31)
                .wrapping_add(px)) as u32;
            let h = h ^ (h >> 16);
            buckets[(h & 15) as usize].push(pack(px, py, pz));
        };
        add(x, y, z);
        for (dx, dy, dz) in JAVA_DIRECTIONS {
            add(x + dx, y + dy, z + dz);
        }
        for bucket in buckets {
            order.extend(bucket);
        }
        order.try_into().unwrap()
    }

    #[test]
    fn source_order_matches_jdk_bucket_model() {
        for x in -8..8 {
            for y in -2..2 {
                for z in -8..8 {
                    let pos = pack(x, y, z);
                    assert_eq!(source_order(pos), java_hash_set_order(pos));
                }
            }
        }
    }

    #[test]
    fn solver_propagates_power_and_turns_off() {
        // 5x1x1 line: source power 15 at x=0, wires x=0..4.
        let mut grid = WireGrid {
            min_x: 0,
            min_y: 0,
            min_z: 0,
            size_x: 5,
            size_y: 1,
            size_z: 1,
            cells: (0..5)
                .map(|x| Cell {
                    kind: KIND_WIRE,
                    block_signal: if x == 0 { 15 } else { 0 },
                    power: if x == 0 { 15 } else { 0 },
                })
                .collect(),
        };
        grid.solve();
        assert_eq!(
            grid.cells.iter().map(|cell| cell.power).collect::<Vec<_>>(),
            vec![15, 14, 13, 12, 11]
        );

        // Remove the source; all wire powers fall to zero.
        grid.cells[0].block_signal = 0;
        grid.solve();
        assert!(grid.cells.iter().all(|cell| cell.power == 0));
    }

    #[test]
    fn solver_uses_second_order_above_and_below_connections() {
        // Wire at (0,0,0), conductor at (1,0,0), wire at (1,1,0).
        let mut grid = WireGrid {
            min_x: 0,
            min_y: 0,
            min_z: 0,
            size_x: 2,
            size_y: 2,
            size_z: 1,
            cells: vec![
                Cell { kind: KIND_WIRE, block_signal: 0, power: 0 }, // (0,0,0)
                Cell { kind: KIND_CONDUCTOR, block_signal: 0, power: 0 }, // (1,0,0)
                Cell { kind: KIND_WIRE, block_signal: 0, power: 0 }, // (0,1,0)
                Cell { kind: KIND_WIRE, block_signal: 10, power: 10 }, // (1,1,0)
            ],
        };
        grid.solve();
        // Vanilla: neighbor at (1,0,0) is a conductor and above (0,1,0) is not
        // a conductor, so the wire at (1,1,0) feeds (0,0,0) with power 9.
        assert_eq!(grid.cells[0].power, 9);
    }
}
