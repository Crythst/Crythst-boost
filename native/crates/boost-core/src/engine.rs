//! Native scheduling engine with the same observable order as vanilla's
//! `CollectingNeighborUpdater`.

use std::collections::HashMap;

use crate::mask::SectionMask;
use crate::pos::{
    direction, local_index, pack, relative, section_x, section_y, section_z, unpack, Direction,
    UPDATE_ORDER,
};
use crate::record::{
    RawRecord, EXEC_FULL, EXEC_MULTI_DIR, EXEC_MULTI_INIT, EXEC_SHAPE, EXEC_SIMPLE, KIND_FULL,
    KIND_MULTI, KIND_SHAPE, KIND_SIMPLE,
};
use crate::stats::Stats;
use crate::wiregraph::WireGraph;

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
struct SectionKey {
    x: i32,
    y: i32,
    z: i32,
}

#[derive(Clone, Debug)]
struct SectionData {
    mask: SectionMask,
    /// Global `Block.getId(state)` for every position. Empty until Java
    /// supplies the section snapshot.
    states: Vec<u32>,
}

pub const FLAG_AIR: u8 = 1;
pub const FLAG_NEIGHBOR_NOOP: u8 = 2;
pub const FLAG_SHAPE_NOOP: u8 = 4;
pub const FLAG_REDSTONE_WIRE: u8 = 8;
pub const FLAG_CONDUCTOR_KNOWN: u8 = 16;
pub const FLAG_CONDUCTOR: u8 = 32;
pub const FLAG_SIGNAL_SOURCE: u8 = 64;
pub const FLAG_SIGNAL_15: u8 = 128;

impl SectionKey {
    #[inline]
    fn from_pos(packed: i64) -> Self {
        Self {
            x: section_x(packed),
            y: section_y(packed),
            z: section_z(packed),
        }
    }
}

#[derive(Clone, Copy, Debug)]
enum Pending {
    Simple {
        pos: i64,
        block_id: u32,
        orientation: i32,
    },
    Full {
        state_id: u32,
        pos: i64,
        block_id: u32,
        orientation: i32,
        moved_by_piston: bool,
        state_air: bool,
    },
    Multi {
        pos: i64,
        block_id: u32,
        /// Base orientation, or the lazily resolved one once Java supplied it.
        orientation: i32,
        /// Vanilla calls `ExperimentalRedstoneUtils.initialOrientation` lazily
        /// on the first `runNext` of this update. We ask Java for it at the
        /// same logical point so `level.getRandom()` sees the same sequence.
        orientation_pending: bool,
        /// Whether the debug listener has already been told about all six
        /// positions of this update. Vanilla reports them once per update.
        debug_reported: bool,
        skip: i32,
        idx: u8,
    },
    Shape {
        direction: u8,
        neighbor_state_id: u32,
        pos: i64,
        neighbor_pos: i64,
        update_flags: u32,
        update_limit: i32,
    },
}

impl Pending {
    #[inline]
    fn debug_reported(&self) -> bool {
        match self {
            Pending::Multi { debug_reported, .. } => *debug_reported,
            _ => true,
        }
    }

    #[inline]
    fn mark_debug_reported(&mut self) {
        if let Pending::Multi { debug_reported, .. } = self {
            *debug_reported = true;
        }
    }

    #[inline]
    fn next_multi_direction(&mut self) -> Option<Direction> {
        if let Pending::Multi { skip, idx, .. } = self {
            while (*idx as i32) < UPDATE_ORDER.len() as i32 && *idx as i32 == *skip {
                *idx += 1;
            }
            if (*idx as usize) >= UPDATE_ORDER.len() {
                return None;
            }
            let direction = UPDATE_ORDER[*idx as usize];
            *idx += 1;
            Some(direction)
        } else {
            None
        }
    }
}

/// One executable record for Java.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Exec {
    /// Look up the current state at `pos` and call `executeUpdate`.
    SimpleLookup {
        pos: i64,
        block_id: u32,
        orientation: i32,
    },
    /// Call `executeUpdate` with the state captured when the update was queued.
    Full {
        state_id: u32,
        pos: i64,
        block_id: u32,
        orientation: i32,
        moved_by_piston: bool,
    },
    /// First direction of a `MultiNeighborUpdate` whose orientation is still
    /// uninitialised. Java must (in this order, exactly like vanilla):
    /// read the neighbour state, call
    /// `ExperimentalRedstoneUtils.initialOrientation`, report the orientation
    /// back with `resolveMultiOrientation`, then execute the update.
    MultiInitAndRun {
        source_pos: i64,
        neighbor_pos: i64,
        block_id: u32,
        skip_direction: i32,
        direction: u8,
        first: bool,
    },
    /// One direction of a vanilla `MultiNeighborUpdate`.
    MultiDir {
        source_pos: i64,
        neighbor_pos: i64,
        block_id: u32,
        orientation: i32,
        skip_direction: i32,
        direction: u8,
        /// Mirrored state at the neighbour, or `None` when the section is
        /// unknown and Java must look it up.
        state_id: Option<u32>,
        /// True when Java should report the update's six positions to the
        /// vanilla debug listener before executing this direction.
        first: bool,
    },
    /// Call `executeShapeUpdate`.
    Shape {
        direction: u8,
        neighbor_state_id: u32,
        pos: i64,
        neighbor_pos: i64,
        update_flags: u32,
        update_limit: i32,
    },
}

impl Exec {
    pub fn to_record(self) -> RawRecord {
        match self {
            Exec::SimpleLookup {
                pos,
                block_id,
                orientation,
            } => RawRecord {
                kind: EXEC_SIMPLE,
                pos,
                block_id: block_id as u64,
                orientation: orientation as i64,
                ..RawRecord::default()
            },
            Exec::Full {
                state_id,
                pos,
                block_id,
                orientation,
                moved_by_piston,
            } => RawRecord {
                kind: EXEC_FULL,
                pos,
                state_id: state_id as u64,
                block_id: block_id as u64,
                orientation: orientation as i64,
                moved_by_piston: moved_by_piston as u64,
                ..RawRecord::default()
            },
            Exec::MultiInitAndRun {
                source_pos,
                neighbor_pos,
                block_id,
                skip_direction,
                direction,
                first,
            } => RawRecord {
                kind: EXEC_MULTI_INIT,
                pos: neighbor_pos,
                aux_pos: source_pos,
                block_id: block_id as u64,
                orientation: -1,
                direction: direction as i64,
                update_limit: skip_direction as i64,
                update_flags: first as u64,
                ..RawRecord::default()
            },
            Exec::MultiDir {
                source_pos,
                neighbor_pos,
                block_id,
                orientation,
                skip_direction,
                direction,
                state_id,
                first,
            } => RawRecord {
                kind: EXEC_MULTI_DIR,
                pos: neighbor_pos,
                aux_pos: source_pos,
                state_id: state_id.unwrap_or(u32::MAX) as u64,
                block_id: block_id as u64,
                orientation: orientation as i64,
                direction: direction as i64,
                update_limit: skip_direction as i64,
                update_flags: first as u64,
                ..RawRecord::default()
            },
            Exec::Shape {
                direction,
                neighbor_state_id,
                pos,
                neighbor_pos,
                update_flags,
                update_limit,
            } => RawRecord {
                kind: EXEC_SHAPE,
                pos,
                aux_pos: neighbor_pos,
                state_id: neighbor_state_id as u64,
                direction: direction as i64,
                update_flags: update_flags as u64,
                update_limit: update_limit as i64,
                ..RawRecord::default()
            },
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum StepResult {
    Idle,
    Exec(Exec),
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Air {
    Air,
    Solid,
    Unknown,
}

/// Per-`ServerLevel` engine.
pub struct Engine {
    max_chained: i32,
    skip_air: bool,
    skip_noop: bool,
    wire_callback_cache: bool,
    suppress_wire_callbacks: bool,
    wire_graph_enabled: bool,
    wire_graph: WireGraph,
    /// Whether `FeatureFlags.REDSTONE_EXPERIMENTS` is on for this level.
    redstone_experiments: bool,
    active: bool,
    count: i32,
    stack: Vec<Pending>,
    added: Vec<Pending>,
    sections: HashMap<SectionKey, SectionData>,
    section_versions: HashMap<SectionKey, u64>,
    wire_signatures: HashMap<i64, u64>,
    /// Indexed by global block-state id. Zero means "unknown, execute".
    state_flags: Vec<u8>,
    /// `RedstoneWireBlock.POWER` for wire states, zero otherwise.
    state_powers: Vec<u8>,
    stats: Stats,
}

impl Engine {
    pub fn new(
        max_chained: i32,
        skip_air: bool,
        skip_noop: bool,
        redstone_experiments: bool,
    ) -> Self {
        Self {
            max_chained,
            skip_air,
            skip_noop,
            wire_callback_cache: false,
            suppress_wire_callbacks: false,
            wire_graph_enabled: false,
            wire_graph: WireGraph::new(),
            redstone_experiments,
            active: false,
            count: 0,
            stack: Vec::with_capacity(64),
            added: Vec::with_capacity(64),
            sections: HashMap::new(),
            section_versions: HashMap::new(),
            wire_signatures: HashMap::new(),
            state_flags: Vec::new(),
            state_powers: Vec::new(),
            stats: Stats::default(),
        }
    }

    #[inline]
    pub fn is_active(&self) -> bool {
        self.active
    }

    #[inline]
    pub fn stats(&self) -> Stats {
        self.stats
    }

    pub fn set_skip_air(&mut self, skip_air: bool) {
        self.skip_air = skip_air;
    }

    pub fn set_skip_noop(&mut self, skip_noop: bool) {
        self.skip_noop = skip_noop;
    }

    pub fn set_wire_callback_cache(&mut self, enabled: bool) {
        self.wire_callback_cache = enabled;
    }

    pub fn set_suppress_wire_callbacks(&mut self, enabled: bool) {
        self.suppress_wire_callbacks = enabled;
    }

    pub fn set_state_flags(&mut self, flags: Vec<u8>) {
        self.state_flags = flags;
    }

    pub fn set_state_powers(&mut self, powers: Vec<u8>) {
        self.state_powers = powers;
    }

    pub fn set_max_chained(&mut self, max_chained: i32) {
        self.max_chained = max_chained;
    }

    // ------------------------------------------------------------------
    // Section occupancy mirror
    // ------------------------------------------------------------------

    pub fn set_section_mask(&mut self, sx: i32, sy: i32, sz: i32, mask: SectionMask) {
        let key = SectionKey {
            x: sx,
            y: sy,
            z: sz,
        };
        if let Some(data) = self.sections.get_mut(&key) {
            data.mask = mask;
        } else {
            self.sections.insert(
                key,
                SectionData {
                    mask,
                    states: Vec::new(),
                },
            );
        }
        self.stats.sections = self.sections.len() as u64;
    }

    pub fn set_section_states(&mut self, sx: i32, sy: i32, sz: i32, states: Vec<u32>) {
        if states.len() != 4096 {
            return;
        }
        if self.wire_graph_enabled {
            for (index, state_id) in states.iter().enumerate() {
                if self.flags(*state_id) & FLAG_REDSTONE_WIRE != 0 {
                    let x = sx * 16 + (index & 15) as i32;
                    let z = sz * 16 + ((index >> 4) & 15) as i32;
                    let y = sy * 16 + (index >> 8) as i32;
                    self.wire_graph.insert_wire(
                        pack(x, y, z),
                        self.wire_power(*state_id),
                    );
                }
            }
        }
        let key = SectionKey {
            x: sx,
            y: sy,
            z: sz,
        };
        if let Some(data) = self.sections.get_mut(&key) {
            data.states = states;
        } else {
            self.sections.insert(
                key,
                SectionData {
                    mask: SectionMask::default(),
                    states,
                },
            );
        }
        self.stats.sections = self.sections.len() as u64;
    }

    pub fn remove_section(&mut self, sx: i32, sy: i32, sz: i32) {
        let key = SectionKey {
            x: sx,
            y: sy,
            z: sz,
        };
        self.sections.remove(&key);
        self.section_versions.remove(&key);
        self.wire_signatures.clear();
        self.stats.sections = self.sections.len() as u64;
    }

    pub fn has_section(&self, sx: i32, sy: i32, sz: i32) -> bool {
        self.sections.contains_key(&SectionKey {
            x: sx,
            y: sy,
            z: sz,
        })
    }

    pub fn clear_sections(&mut self) {
        self.sections.clear();
        self.section_versions.clear();
        self.wire_signatures.clear();
        self.stats.sections = 0;
    }

    /// Updates the occupancy bit and mirrored state id for one position.
    /// Unknown sections are ignored: they will be filled with the live section
    /// state when first needed.
    pub fn set_block(&mut self, pos: i64, state_id: u32, air: bool) {
        let key = SectionKey::from_pos(pos);
        *self.section_versions.entry(key).or_insert(0) += 1;
        let index = local_index(pos);
        if let Some(data) = self.sections.get_mut(&key) {
            data.mask.set_solid(index, !air);
            if data.states.len() == 4096 {
                data.states[index] = state_id;
            }
        }
        if self.wire_graph_enabled {
            if self.flags(state_id) & FLAG_REDSTONE_WIRE != 0 {
                self.wire_graph.set_power(pos, self.wire_power(state_id));
                self.wire_graph.enqueue(pos);
            } else {
                self.wire_graph.remove_wire(pos);
            }
            self.enqueue_wire_neighbourhood(pos);
        }
    }

    pub fn enable_wire_graph(&mut self, enabled: bool) {
        self.wire_graph_enabled = enabled;
        self.rebuild_wire_graph();
    }

    pub fn wire_graph_positions(&self, output: &mut Vec<i64>) {
        if self.wire_graph_enabled {
            self.wire_graph.positions(output);
        }
    }

    pub fn wire_graph_remove(&mut self, pos: i64) {
        self.wire_graph.remove_wire(pos);
    }

    pub fn wire_graph_enqueue(&mut self, pos: i64) {
        if self.wire_graph_enabled && self.wire_graph.is_wire(pos) {
            self.wire_graph.enqueue(pos);
        }
    }

    fn rebuild_wire_graph(&mut self) {
        self.wire_graph.clear();
        if !self.wire_graph_enabled {
            return;
        }
        let keys: Vec<SectionKey> = self.sections.keys().copied().collect();
        for key in keys {
            let Some(data) = self.sections.get(&key) else {
                continue;
            };
            if data.states.len() != 4096 {
                continue;
            }
            for index in 0..4096 {
                let state_id = data.states[index];
                if self.flags(state_id) & FLAG_REDSTONE_WIRE != 0 {
                    let x = key.x * 16 + (index & 15) as i32;
                    let z = key.z * 16 + ((index >> 4) & 15) as i32;
                    let y = key.y * 16 + (index >> 8) as i32;
                    self.wire_graph.insert_wire(
                        pack(x, y, z),
                        self.wire_power(state_id),
                    );
                }
            }
        }
    }

    fn enqueue_wire_neighbourhood(&mut self, pos: i64) {
        // Conservative 5x5x5 box: getBestNeighborSignal reads six neighbours
        // and getIncomingWireSignal reads horizontal + above/below second-order
        // positions. Enqueuing every wire in a two-block radius guarantees the
        // dirty worklist cannot miss a dependent wire.
        let (x, y, z) = unpack(pos);
        for dx in -2..=2 {
            for dy in -2..=2 {
                for dz in -2..=2 {
                    if dx == 0 && dy == 0 && dz == 0 {
                        continue;
                    }
                    let candidate = pack(x + dx, y + dy, z + dz);
                    if self.wire_graph.is_wire(candidate) {
                        self.wire_graph.enqueue(candidate);
                    }
                }
            }
        }
    }

    /// Drains incremental wire changes. Returns -1 when a fallback is needed;
    /// the graph is then rebuilt from the section mirror on the next call.
    pub fn drain_wire_graph(&mut self, max_changes: usize, output: &mut Vec<(i64, u8)>) -> i32 {
        if !self.wire_graph_enabled {
            return 0;
        }
        if self.wire_graph.is_empty() && !self.sections.is_empty() {
            self.rebuild_wire_graph();
        }
        while output.len() < max_changes {
            let Some(pos) = self.wire_graph.next_dirty() else {
                break;
            };
            let Some(state_id) = self.state_at(pos) else {
                self.wire_graph.remove_wire(pos);
                continue;
            };
            if self.flags(state_id) & FLAG_REDSTONE_WIRE == 0 {
                self.wire_graph.remove_wire(pos);
                continue;
            }
            let target = self.wire_target_full_graph(pos);
            if target < 0 {
                // Discard partially-advanced graph state; Java falls back to
                // vanilla for the pending wires and the graph is rebuilt.
                self.wire_graph.clear();
                return -1;
            }
            let old = self.wire_graph.power(pos).unwrap_or(0);
            let new = target as u8;
            if new != old {
                self.wire_graph.set_power(pos, new);
                self.enqueue_wire_neighbourhood(pos);
                output.push((pos, new));
            }
        }
        output.len() as i32
    }

    #[inline]
    fn state_at(&self, pos: i64) -> Option<u32> {
        let key = SectionKey::from_pos(pos);
        let data = self.sections.get(&key)?;
        if data.states.len() != 4096 {
            return None;
        }
        Some(data.states[local_index(pos)])
    }

    #[inline]
    fn flags(&self, state_id: u32) -> u8 {
        self.state_flags
            .get(state_id as usize)
            .copied()
            .unwrap_or(0)
    }

    #[inline]
    fn noop_neighbor(&self, state_id: u32) -> bool {
        self.skip_noop
            && (self.flags(state_id) & (FLAG_AIR | FLAG_NEIGHBOR_NOOP)) != 0
    }

    #[inline]
    fn noop_shape(&self, state_id: u32) -> bool {
        self.skip_noop && (self.flags(state_id) & (FLAG_AIR | FLAG_SHAPE_NOOP)) != 0
    }

    #[inline]
    fn wire_power(&self, state_id: u32) -> u8 {
        if self.flags(state_id) & FLAG_REDSTONE_WIRE != 0 {
            self.state_powers
                .get(state_id as usize)
                .copied()
                .unwrap_or(0)
        } else {
            0
        }
    }

    #[inline]
    fn wire_power_at(&self, pos: i64, state_id: u32, graph: Option<&WireGraph>) -> u8 {
        if self.flags(state_id) & FLAG_REDSTONE_WIRE == 0 {
            return 0;
        }
        graph
            .and_then(|graph| graph.power(pos))
            .unwrap_or_else(|| self.wire_power(state_id))
    }

    #[inline]
    fn conductor(&self, state_id: u32) -> Option<bool> {
        let flags = self.flags(state_id);
        if flags & FLAG_CONDUCTOR_KNOWN != 0 {
            Some(flags & FLAG_CONDUCTOR != 0)
        } else {
            None
        }
    }

    fn wire_signature(&self, pos: i64) -> u64 {
        let base = SectionKey::from_pos(pos);
        let mut signature = 0x9E3779B97F4A7C15u64;
        for dx in -1..=1 {
            for dy in -1..=1 {
                for dz in -1..=1 {
                    let version = self
                        .section_versions
                        .get(&SectionKey {
                            x: base.x + dx,
                            y: base.y + dy,
                            z: base.z + dz,
                        })
                        .copied()
                        .unwrap_or(0);
                    signature ^= version
                        .wrapping_add(0x9E3779B97F4A7C15)
                        .wrapping_add(signature << 6)
                        .wrapping_add(signature >> 2);
                }
            }
        }
        signature
    }

    /// Callback-level cache: if no block write happened in the 3x3x3 sections
    /// around a wire since its previous callback, the wire's neighbourChanged
    /// would recompute the same target and do nothing. Returns true to skip.
    fn should_skip_wire_callback(&mut self, pos: i64) -> bool {
        if self.redstone_experiments {
            return false;
        }
        let Some(state_id) = self.state_at(pos) else {
            return false;
        };
        if self.flags(state_id) & FLAG_REDSTONE_WIRE == 0 {
            return false;
        }
        if self.suppress_wire_callbacks {
            return true;
        }
        if !self.wire_callback_cache {
            return false;
        }
        let signature = self.wire_signature(pos);
        if self.wire_signatures.get(&pos) == Some(&signature) {
            return true;
        }
        self.wire_signatures.insert(pos, signature);
        false
    }

    /// Full native target calculation when no adjacent block can emit a signal.
    /// `RedstoneWireBlock.getBlockSignal` temporarily disables wire signalling,
    /// so wire neighbours are not signal sources here. Any real signal-source
    /// neighbour makes this return -1 and Java falls back.
    pub fn wire_target_full(&self, pos: i64) -> i32 {
        self.wire_target_full_impl(pos, None)
    }

    pub fn wire_target_full_graph(&self, pos: i64) -> i32 {
        self.wire_target_full_impl(pos, Some(&self.wire_graph))
    }

    fn wire_target_full_impl(&self, pos: i64, graph: Option<&WireGraph>) -> i32 {
        let mut block_signal = 0u8;
        for direction in [
            Direction::West,
            Direction::East,
            Direction::Down,
            Direction::Up,
            Direction::North,
            Direction::South,
        ] {
            let Some(state_id) = self.state_at(relative(pos, direction)) else {
                return -1;
            };
            let flags = self.flags(state_id);
            if flags & FLAG_REDSTONE_WIRE != 0 {
                continue;
            }
            if flags & FLAG_SIGNAL_15 != 0 {
                block_signal = 15;
                continue;
            }
            if flags & FLAG_SIGNAL_SOURCE != 0 {
                return -1;
            }
        }
        self.wire_target_power_impl(pos, block_signal, graph)
    }

    /// Native equivalent of `RedstoneWireEvaluator.getIncomingWireSignal`.
    /// Returns `-1` when any required section/state/conductor flag is unknown,
    /// so Java can fall back to the authoritative lookup.
    pub fn wire_target_power(&self, pos: i64, block_signal: u8) -> i32 {
        self.wire_target_power_impl(pos, block_signal, None)
    }

    fn wire_target_power_impl(
        &self,
        pos: i64,
        block_signal: u8,
        graph: Option<&WireGraph>,
    ) -> i32 {
        if block_signal == 15 {
            return 15;
        }
        let Some(above_state) = self.state_at(relative(pos, Direction::Up)) else {
            return -1;
        };
        let Some(above_conductor) = self.conductor(above_state) else {
            return -1;
        };

        let mut incoming = 0u8;
        for direction in [
            Direction::West,
            Direction::East,
            Direction::North,
            Direction::South,
        ] {
            let neighbor_pos = relative(pos, direction);
            let Some(neighbor_state) = self.state_at(neighbor_pos) else {
                return -1;
            };
            if self.flags(neighbor_state) & FLAG_REDSTONE_WIRE != 0 {
                incoming = incoming.max(self.wire_power_at(neighbor_pos, neighbor_state, graph));
            }
            let Some(neighbor_conductor) = self.conductor(neighbor_state) else {
                return -1;
            };
            if neighbor_conductor && !above_conductor {
                let above_neighbor_pos = relative(neighbor_pos, Direction::Up);
                let Some(state) = self.state_at(above_neighbor_pos) else {
                    return -1;
                };
                incoming = incoming.max(self.wire_power_at(above_neighbor_pos, state, graph));
            } else if !neighbor_conductor {
                let below_neighbor_pos = relative(neighbor_pos, Direction::Down);
                let Some(state) = self.state_at(below_neighbor_pos) else {
                    return -1;
                };
                incoming = incoming.max(self.wire_power_at(below_neighbor_pos, state, graph));
            }
        }
        block_signal.max(incoming.saturating_sub(1)) as i32
    }

    // ------------------------------------------------------------------
    // Input
    // ------------------------------------------------------------------

    /// Enqueues one record. Returns `false` for an unknown record kind.
    pub fn push_record(&mut self, record: RawRecord) -> bool {
        let update = match record.kind {
            KIND_SIMPLE => Pending::Simple {
                pos: record.pos,
                block_id: record.block_id as u32,
                orientation: record.orientation as i32,
            },
            KIND_FULL => Pending::Full {
                state_id: record.state_id as u32,
                pos: record.pos,
                block_id: record.block_id as u32,
                orientation: record.orientation as i32,
                moved_by_piston: record.moved_by_piston != 0,
                state_air: record.state_air != 0,
            },
            KIND_MULTI => {
                let skip = record.direction as i32;
                if skip < -1 || skip >= UPDATE_ORDER.len() as i32 {
                    return false;
                }
                let orientation = record.orientation as i32;
                let mut pending = Pending::Multi {
                    pos: record.pos,
                    block_id: record.block_id as u32,
                    orientation,
                    orientation_pending: orientation < 0 && self.redstone_experiments,
                    debug_reported: false,
                    skip,
                    idx: 0,
                };
                // Vanilla skips the excluded direction at construction time
                // as well as after each direction.
                if let Pending::Multi { idx, .. } = &mut pending {
                    if *idx as i32 == skip {
                        *idx += 1;
                    }
                }
                pending
            }
            KIND_SHAPE => {
                let dir = record.direction as i32;
                if direction(dir).is_none() {
                    return false;
                }
                Pending::Shape {
                    direction: dir as u8,
                    neighbor_state_id: record.state_id as u32,
                    pos: record.pos,
                    neighbor_pos: record.aux_pos,
                    update_flags: record.update_flags as u32,
                    update_limit: record.update_limit as i32,
                }
            }
            _ => return false,
        };
        self.enqueue(update);
        true
    }

    fn enqueue(&mut self, update: Pending) {
        let running_already = self.active || self.count > 0;
        let too_many = self.max_chained >= 0 && self.count >= self.max_chained;
        self.count += 1;
        self.stats.pushes += 1;

        if too_many {
            self.stats.skipped_limit += 1;
            if !running_already {
                // Vanilla's `runUpdates` finally-block resets the counter even
                // when nothing was queued.
                self.count = 0;
            }
            return;
        }

        if running_already {
            self.added.push(update);
        } else {
            self.stack.push(update);
            self.active = true;
        }
        let depth = (self.stack.len() + self.added.len()) as u64;
        if depth > self.stats.max_depth {
            self.stats.max_depth = depth;
        }
    }

    /// Called once per `step` batch by the JNI layer.
    pub fn note_batch(&mut self, records: usize) {
        self.stats.batches += 1;
        self.stats.last_batch = records as u64;
        self.stats.total_batch += records as u64;
    }

    // ------------------------------------------------------------------
    // Scheduling
    // ------------------------------------------------------------------

    /// Produces the next executable record, skipping updates that are
    /// provably no-ops. Returns `Idle` when the whole cascade has drained.
    pub fn step(&mut self) -> StepResult {
        if !self.active {
            return StepResult::Idle;
        }

        loop {
            if self.stack.is_empty() && self.added.is_empty() {
                self.finish();
                return StepResult::Idle;
            }

            // Vanilla pushes `addedThisLayer` in reverse iteration order onto
            // the front of an ArrayDeque; with a Vec-as-stack, popping the
            // added list and pushing onto the stack is equivalent.
            if !self.added.is_empty() {
                while let Some(update) = self.added.pop() {
                    self.stack.push(update);
                }
            }

            let top = *self.stack.last().expect("stack checked non-empty");
            match top {
                Pending::Simple {
                    pos,
                    block_id,
                    orientation,
                } => {
                    self.stack.pop();
                    if self.should_skip_wire_callback(pos) {
                        continue;
                    }
                    match self.air_at(pos) {
                        Air::Air => {
                            self.stats.skipped_air += 1;
                            continue;
                        }
                        Air::Unknown => self.stats.unknown_sections += 1,
                        Air::Solid => {}
                    }
                    if self.skip_noop {
                        if let Some(state_id) = self.state_at(pos) {
                            if self.noop_neighbor(state_id) {
                                self.stats.skipped_noop += 1;
                                continue;
                            }
                        }
                    }
                    self.stats.executed += 1;
                    return StepResult::Exec(Exec::SimpleLookup {
                        pos,
                        block_id,
                        orientation,
                    });
                }
                Pending::Full {
                    state_id,
                    pos,
                    block_id,
                    orientation,
                    moved_by_piston,
                    state_air,
                } => {
                    self.stack.pop();
                    if self.should_skip_wire_callback(pos) {
                        continue;
                    }
                    if state_air {
                        self.stats.skipped_air += 1;
                        continue;
                    }
                    if self.skip_noop && (self.flags(state_id) & FLAG_NEIGHBOR_NOOP) != 0 {
                        self.stats.skipped_noop += 1;
                        continue;
                    }
                    self.stats.executed += 1;
                    return StepResult::Exec(Exec::Full {
                        state_id,
                        pos,
                        block_id,
                        orientation,
                        moved_by_piston,
                    });
                }
                Pending::Shape { .. } => {
                    // Shape updates need the current state at `pos`; vanilla
                    // performs the lookup at execution time. The mirror is
                    // current because every block write updates it.
                    let pos = if let Pending::Shape { pos, .. } = top {
                        pos
                    } else {
                        unreachable!()
                    };
                    self.stack.pop();
                    match self.air_at(pos) {
                        Air::Air => {
                            self.stats.skipped_air += 1;
                            continue;
                        }
                        Air::Unknown => self.stats.unknown_sections += 1,
                        Air::Solid => {}
                    }
                    if let Some(state_id) = self.state_at(pos) {
                        if self.noop_shape(state_id) {
                            self.stats.skipped_noop += 1;
                            continue;
                        }
                    }
                    if let Pending::Shape {
                        direction,
                        neighbor_state_id,
                        pos,
                        neighbor_pos,
                        update_flags,
                        update_limit,
                    } = top
                    {
                        self.stats.executed += 1;
                        return StepResult::Exec(Exec::Shape {
                            direction,
                            neighbor_state_id,
                            pos,
                            neighbor_pos,
                            update_flags,
                            update_limit,
                        });
                    }
                    unreachable!()
                }
                Pending::Multi { .. } => {
                    let mut multi = top;

                    // Vanilla initialises the orientation lazily on the first
                    // `runNext`, before reading the neighbour state. That call
                    // consumes `level.getRandom()`, so it must happen here and
                    // exactly once.
                    let first = !multi.debug_reported();

                    if let Pending::Multi {
                        orientation_pending: true,
                        pos,
                        block_id,
                        skip,
                        ..
                    } = multi
                    {
                        let Some(dir) = multi.next_multi_direction() else {
                            self.stack.pop();
                            continue;
                        };
                        multi.mark_debug_reported();
                        // Keep the advanced cursor and the pending orientation
                        // on the stack. Java executes this direction as part of
                        // the initialisation callback.
                        *self.stack.last_mut().expect("stack checked non-empty") = multi;
                        return StepResult::Exec(Exec::MultiInitAndRun {
                            source_pos: pos,
                            neighbor_pos: relative(pos, dir),
                            block_id,
                            skip_direction: skip,
                            direction: dir.index(),
                            first,
                        });
                    }

                    let Some(dir) = multi.next_multi_direction() else {
                        self.stack.pop();
                        continue;
                    };
                    multi.mark_debug_reported();
                    *self.stack.last_mut().expect("stack checked non-empty") = multi;

                    let Pending::Multi {
                        pos,
                        block_id,
                        orientation,
                        skip,
                        ..
                    } = multi
                    else {
                        unreachable!()
                    };
                    let neighbor_pos = relative(pos, dir);
                    if self.should_skip_wire_callback(neighbor_pos) {
                        continue;
                    }
                    let state_id = if self.skip_noop {
                        self.state_at(neighbor_pos)
                    } else {
                        None
                    };
                    match self.air_at(neighbor_pos) {
                        Air::Air => {
                            // Vanilla would call `executeUpdate` on an air
                            // state, whose `handleNeighborChanged` is a no-op.
                            self.stats.skipped_air += 1;
                            continue;
                        }
                        Air::Unknown => self.stats.unknown_sections += 1,
                        Air::Solid => {}
                    }
                    if let Some(id) = state_id {
                        if self.noop_neighbor(id) {
                            self.stats.skipped_noop += 1;
                            continue;
                        }
                    }
                    self.stats.executed += 1;
                    return StepResult::Exec(Exec::MultiDir {
                        source_pos: pos,
                        neighbor_pos,
                        block_id,
                        orientation,
                        skip_direction: skip,
                        direction: dir.index(),
                        // Keep the authoritative Java lookup for the actual
                        // callback. The mirror is only used for the no-op
                        // decision above.
                        state_id: None,
                        first,
                    });
                }
            }
        }
    }

    /// Supplies the orientation Java obtained from
    /// `ExperimentalRedstoneUtils.initialOrientation` for the current top
    /// `MultiNeighborUpdate`. Returns `false` if the top update is not waiting
    /// for an orientation.
    pub fn resolve_multi_orientation(&mut self, index: i32) -> bool {
        if let Some(Pending::Multi {
            orientation,
            orientation_pending,
            ..
        }) = self.stack.last_mut()
        {
            if *orientation_pending {
                *orientation = index;
                *orientation_pending = false;
                return true;
            }
        }
        false
    }

    fn finish(&mut self) {
        self.active = false;
        self.count = 0;
        self.stack.clear();
        self.added.clear();
    }

    /// Aborts an in-flight cascade after an exception or a configuration
    /// change. Mirrors vanilla's `finally` cleanup.
    pub fn reset(&mut self) {
        self.finish();
        self.stats.resets += 1;
    }

    #[inline]
    fn air_at(&self, pos: i64) -> Air {
        if !self.skip_air {
            return Air::Unknown;
        }
        let key = SectionKey::from_pos(pos);
        match self.sections.get(&key) {
            Some(data) => {
                if data.mask.is_air(local_index(pos)) {
                    Air::Air
                } else {
                    Air::Solid
                }
            }
            None => Air::Unknown,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::pos::pack;

    fn solid_section(engine: &mut Engine, pos: i64) {
        let key = SectionKey::from_pos(pos);
        engine.set_section_mask(key.x, key.y, key.z, SectionMask::from_words([u64::MAX; 64]));
    }

    fn record(kind: u64, pos: i64) -> RawRecord {
        RawRecord {
            kind,
            pos,
            ..RawRecord::default()
        }
    }

    #[test]
    fn simple_update_runs_once() {
        let mut engine = Engine::new(-1, true, false, false);
        let pos = pack(1, 2, 3);
        solid_section(&mut engine, pos);
        assert!(engine.push_record(record(KIND_SIMPLE, pos)));
        assert_eq!(
            engine.step(),
            StepResult::Exec(Exec::SimpleLookup {
                pos,
                block_id: 0,
                orientation: 0,
            })
        );
        assert_eq!(engine.step(), StepResult::Idle);
        assert_eq!(engine.stats().executed, 1);
        assert_eq!(engine.stats().skipped_air, 0);
        assert!(!engine.is_active());
    }

    #[test]
    fn air_update_is_skipped_without_java() {
        let mut engine = Engine::new(-1, true, false, false);
        let pos = pack(1, 2, 3);
        // Section is mirrored but all bits are zero (empty section).
        let key = SectionKey::from_pos(pos);
        engine.set_section_mask(
            key.x,
            key.y,
            key.z,
            SectionMask::from_words([0u64; 64]),
        );
        engine.push_record(record(KIND_SIMPLE, pos));
        assert_eq!(engine.step(), StepResult::Idle);
        assert_eq!(engine.stats().skipped_air, 1);
        assert_eq!(engine.stats().executed, 0);
    }

    #[test]
    fn unknown_section_is_executed_conservatively() {
        let mut engine = Engine::new(-1, true, false, false);
        let pos = pack(1, 2, 3);
        engine.push_record(record(KIND_SIMPLE, pos));
        assert!(matches!(engine.step(), StepResult::Exec(_)));
        assert_eq!(engine.stats().unknown_sections, 1);
    }

    #[test]
    fn full_update_with_air_state_is_skipped() {
        let mut engine = Engine::new(-1, true, false, false);
        let pos = pack(4, 5, 6);
        engine.push_record(RawRecord {
            kind: KIND_FULL,
            pos,
            state_air: 1,
            ..RawRecord::default()
        });
        assert_eq!(engine.step(), StepResult::Idle);
        assert_eq!(engine.stats().skipped_air, 1);
    }

    #[test]
    fn multi_orientation_is_lazily_requested_when_experiments_are_on() {
        let mut engine = Engine::new(-1, true, false, true);
        let pos = pack(10, 20, 30);
        solid_section(&mut engine, pos);
        engine.push_record(RawRecord {
            kind: KIND_MULTI,
            pos,
            block_id: 7,
            orientation: -1,
            direction: 3,
            ..RawRecord::default()
        });

        match engine.step() {
            StepResult::Exec(Exec::MultiInitAndRun {
                source_pos,
                direction,
                skip_direction,
                ..
            }) => {
                assert_eq!(source_pos, pos);
                assert_eq!(direction, 0);
                assert_eq!(skip_direction, 3);
            }
            other => panic!("unexpected {other:?}"),
        }
        assert!(engine.resolve_multi_orientation(42));
        assert!(!engine.resolve_multi_orientation(43));

        match engine.step() {
            StepResult::Exec(Exec::MultiDir {
                direction,
                orientation,
                skip_direction,
                ..
            }) => {
                assert_eq!(orientation, 42);
                assert_eq!(skip_direction, 3);
                assert_ne!(direction, 3);
            }
            other => panic!("unexpected {other:?}"),
        }
    }

    #[test]
    fn multi_orientation_is_not_requested_when_experiments_are_off() {
        let mut engine = Engine::new(-1, true, false, false);
        let pos = pack(10, 20, 30);
        solid_section(&mut engine, pos);
        engine.push_record(RawRecord {
            kind: KIND_MULTI,
            pos,
            block_id: 7,
            orientation: -1,
            direction: -1,
            ..RawRecord::default()
        });
        match engine.step() {
            StepResult::Exec(Exec::MultiDir { orientation, .. }) => assert_eq!(orientation, -1),
            other => panic!("unexpected {other:?}"),
        }
    }

    #[test]
    fn multi_orientation_is_requested_even_when_all_neighbours_are_air() {
        let mut engine = Engine::new(-1, true, false, true);
        // Keep all six neighbours inside the mirrored section.
        let pos = pack(8, 8, 8);
        let key = SectionKey::from_pos(pos);
        engine.set_section_mask(
            key.x,
            key.y,
            key.z,
            SectionMask::from_words([0u64; 64]),
        );
        engine.push_record(RawRecord {
            kind: KIND_MULTI,
            pos,
            block_id: 7,
            orientation: -1,
            direction: -1,
            ..RawRecord::default()
        });
        assert!(matches!(
            engine.step(),
            StepResult::Exec(Exec::MultiInitAndRun { .. })
        ));
        engine.resolve_multi_orientation(-1);
        assert_eq!(engine.step(), StepResult::Idle);
        // The first direction is executed as part of initialisation; the
        // remaining five are skipped as air.
        assert_eq!(engine.stats().skipped_air, 5);
    }

    #[test]
    fn multi_update_walks_vanilla_order() {
        let mut engine = Engine::new(-1, true, false, false);
        let pos = pack(10, 20, 30);
        solid_section(&mut engine, pos);
        engine.push_record(RawRecord {
            kind: KIND_MULTI,
            pos,
            block_id: 7,
            orientation: -1,
            direction: -1,
            ..RawRecord::default()
        });
        let mut directions = Vec::new();
        loop {
            match engine.step() {
                StepResult::Exec(Exec::MultiDir { direction, .. }) => directions.push(direction),
                StepResult::Idle => break,
                other => panic!("unexpected {other:?}"),
            }
        }
        assert_eq!(directions, vec![0, 1, 2, 3, 4, 5]);
    }

    #[test]
    fn multi_update_skips_excluded_direction() {
        let mut engine = Engine::new(-1, true, false, false);
        let pos = pack(10, 20, 30);
        solid_section(&mut engine, pos);
        engine.push_record(RawRecord {
            kind: KIND_MULTI,
            pos,
            block_id: 7,
            orientation: -1,
            direction: 3,
            ..RawRecord::default()
        });
        let mut directions = Vec::new();
        loop {
            match engine.step() {
                StepResult::Exec(Exec::MultiDir { direction, .. }) => directions.push(direction),
                StepResult::Idle => break,
                other => panic!("unexpected {other:?}"),
            }
        }
        assert_eq!(directions, vec![0, 1, 2, 4, 5]);
    }

    #[test]
    fn reentrant_update_is_processed_after_current_one() {
        let mut engine = Engine::new(-1, true, false, false);
        let first = pack(1, 2, 3);
        let second = pack(4, 5, 6);
        solid_section(&mut engine, first);
        solid_section(&mut engine, second);
        engine.push_record(record(KIND_SIMPLE, first));
        assert_eq!(
            engine.step(),
            StepResult::Exec(Exec::SimpleLookup {
                pos: first,
                block_id: 0,
                orientation: 0,
            })
        );
        // Simulates Java executing the first update and calling back into the
        // updater before asking for the next record.
        engine.push_record(record(KIND_SIMPLE, second));
        assert_eq!(
            engine.step(),
            StepResult::Exec(Exec::SimpleLookup {
                pos: second,
                block_id: 0,
                orientation: 0,
            })
        );
        assert_eq!(engine.step(), StepResult::Idle);
    }

    #[test]
    fn chained_limit_drops_excess_updates() {
        let mut engine = Engine::new(2, true, false, false);
        let a = pack(1, 2, 3);
        let b = pack(4, 5, 6);
        let c = pack(7, 8, 9);
        solid_section(&mut engine, a);
        solid_section(&mut engine, b);
        solid_section(&mut engine, c);
        engine.push_record(record(KIND_SIMPLE, a));
        engine.push_record(record(KIND_SIMPLE, b));
        engine.push_record(record(KIND_SIMPLE, c));
        assert!(matches!(engine.step(), StepResult::Exec(_)));
        assert!(matches!(engine.step(), StepResult::Exec(_)));
        assert_eq!(engine.step(), StepResult::Idle);
        assert_eq!(engine.stats().skipped_limit, 1);
    }

    #[test]
    fn reset_clears_in_flight_state() {
        let mut engine = Engine::new(-1, true, false, false);
        let pos = pack(1, 2, 3);
        solid_section(&mut engine, pos);
        engine.push_record(record(KIND_SIMPLE, pos));
        engine.reset();
        assert!(!engine.is_active());
        assert_eq!(engine.step(), StepResult::Idle);
        assert_eq!(engine.stats().resets, 1);
    }

    #[test]
    fn section_block_updates_change_air_decision() {
        let mut engine = Engine::new(-1, true, false, false);
        let pos = pack(0, 0, 0);
        let key = SectionKey::from_pos(pos);
        engine.set_section_mask(
            key.x,
            key.y,
            key.z,
            SectionMask::from_words([0u64; 64]),
        );
        engine.push_record(record(KIND_SIMPLE, pos));
        assert_eq!(engine.step(), StepResult::Idle);

        engine.set_block(pos, 0, false);
        engine.push_record(record(KIND_SIMPLE, pos));
        assert!(matches!(engine.step(), StepResult::Exec(_)));
    }

    #[derive(Clone, Copy, Debug, PartialEq, Eq)]
    enum RefItem {
        Simple { pos: i64, block_id: u32 },
        Full { pos: i64, block_id: u32 },
        Multi {
            pos: i64,
            block_id: u32,
            skip: i32,
            idx: u8,
        },
        Shape { pos: i64, direction: u8 },
    }

    #[derive(Clone, Copy, Debug, PartialEq, Eq)]
    enum RefOut {
        Simple { pos: i64 },
        Full { pos: i64 },
        Multi { neighbor: i64, direction: u8 },
        Shape { pos: i64, direction: u8 },
    }

    struct RefModel {
        max: i32,
        count: i32,
        stack: Vec<RefItem>,
        added: Vec<RefItem>,
    }

    impl RefModel {
        fn new(max: i32) -> Self {
            Self {
                max,
                count: 0,
                stack: Vec::new(),
                added: Vec::new(),
            }
        }

        fn add(&mut self, item: RefItem) {
            let running_already = self.count > 0;
            let too_many = self.max >= 0 && self.count >= self.max;
            self.count += 1;
            if too_many {
                if !running_already {
                    self.count = 0;
                }
                return;
            }
            if running_already {
                self.added.push(item);
            } else {
                self.stack.push(item);
            }
        }

        fn step(&mut self) -> Option<RefOut> {
            if self.count == 0 {
                return None;
            }
            loop {
                if self.stack.is_empty() && self.added.is_empty() {
                    self.count = 0;
                    return None;
                }
                if !self.added.is_empty() {
                    while let Some(item) = self.added.pop() {
                        self.stack.push(item);
                    }
                }
                let top = *self.stack.last().unwrap();
                match top {
                    RefItem::Simple { pos, .. } => {
                        self.stack.pop();
                        return Some(RefOut::Simple { pos });
                    }
                    RefItem::Full { pos, .. } => {
                        self.stack.pop();
                        return Some(RefOut::Full { pos });
                    }
                    RefItem::Shape { pos, direction } => {
                        self.stack.pop();
                        return Some(RefOut::Shape { pos, direction });
                    }
                    RefItem::Multi {
                        pos,
                        block_id,
                        skip,
                        idx,
                    } => {
                        let mut next_index = idx;
                        while (next_index as i32) < 6 && next_index as i32 == skip {
                            next_index += 1;
                        }
                        if next_index as usize >= 6 {
                            self.stack.pop();
                            continue;
                        }
                        let direction = next_index;
                        next_index += 1;
                        *self.stack.last_mut().unwrap() = RefItem::Multi {
                            pos,
                            block_id,
                            skip,
                            idx: next_index,
                        };
                        let neighbor = relative(pos, UPDATE_ORDER[direction as usize]);
                        return Some(RefOut::Multi {
                            neighbor,
                            direction,
                        });
                    }
                }
            }
        }
    }

    fn engine_key(result: StepResult) -> Option<RefOut> {
        match result {
            StepResult::Idle => None,
            StepResult::Exec(Exec::SimpleLookup { pos, .. }) => Some(RefOut::Simple { pos }),
            StepResult::Exec(Exec::Full { pos, .. }) => Some(RefOut::Full { pos }),
            StepResult::Exec(Exec::MultiDir {
                neighbor_pos,
                direction,
                ..
            }) => Some(RefOut::Multi {
                neighbor: neighbor_pos,
                direction,
            }),
            StepResult::Exec(Exec::Shape {
                pos, direction, ..
            }) => Some(RefOut::Shape { pos, direction }),
            StepResult::Exec(Exec::MultiInitAndRun { .. }) => {
                panic!("experiments are off in this test")
            }
        }
    }

    fn ref_key(output: Option<RefOut>) -> Option<RefOut> {
        output
    }

    #[test]
    fn random_schedules_match_the_vanilla_reference_model() {
        let mut state = 0x9E3779B97F4A7C15u64;
        let mut next = || {
            state ^= state << 7;
            state ^= state >> 9;
            state ^= state << 8;
            state
        };

        for trial in 0..300u32 {
            let max = [-1, 0, 1, 2, 5, 10, 50][(next() as usize) % 7];
            let mut engine = Engine::new(max, false, false, false);
            let mut reference = RefModel::new(max);

            let initial = 1 + (next() as usize % 4);
            for _ in 0..initial {
                let (record, item) = random_update(&mut next);
                engine.push_record(record);
                reference.add(item);
            }

            let mut produced = 0;
            loop {
                let engine_result = engine_key(engine.step());
                let ref_result = ref_key(reference.step());
                assert_eq!(
                    engine_result, ref_result,
                    "trial {trial}, max {max}, step {produced}"
                );

                let Some(_) = engine_result else {
                    break;
                };
                produced += 1;
                assert!(produced < 10_000, "runaway schedule in trial {trial}");

                // Every vanilla callback may enqueue more updates. Keep the
                // branching factor below 1 so the random schedule terminates.
                let children = if next() % 100 < 30 {
                    (next() as usize) % 4
                } else {
                    0
                };
                for _ in 0..children {
                    let (record, item) = random_update(&mut next);
                    engine.push_record(record);
                    reference.add(item);
                }
            }
        }
    }

    fn random_update(next: &mut impl FnMut() -> u64) -> (RawRecord, RefItem) {
        let pos = pack(
            (next() as i32 % 32) - 16,
            (next() as i32 % 32) - 16,
            (next() as i32 % 32) - 16,
        );
        let block_id = (next() as u32 % 16) as u32;
        match next() % 4 {
            0 => (
                RawRecord {
                    kind: KIND_SIMPLE,
                    pos,
                    block_id: block_id as u64,
                    ..RawRecord::default()
                },
                RefItem::Simple { pos, block_id },
            ),
            1 => (
                RawRecord {
                    kind: KIND_FULL,
                    pos,
                    block_id: block_id as u64,
                    state_id: 1,
                    state_air: 0,
                    ..RawRecord::default()
                },
                RefItem::Full { pos, block_id },
            ),
            2 => {
                let skip = if next() % 3 == 0 {
                    (next() % 6) as i32
                } else {
                    -1
                };
                (
                    RawRecord {
                        kind: KIND_MULTI,
                        pos,
                        block_id: block_id as u64,
                        direction: skip as i64,
                        ..RawRecord::default()
                    },
                    RefItem::Multi {
                        pos,
                        block_id,
                        skip,
                        idx: 0,
                    },
                )
            }
            _ => {
                let direction = (next() % 6) as u8;
                (
                    RawRecord {
                        kind: KIND_SHAPE,
                        pos,
                        direction: direction as i64,
                        state_id: 1,
                        ..RawRecord::default()
                    },
                    RefItem::Shape { pos, direction },
                )
            }
        }
    }

    fn stateful_section(engine: &mut Engine, pos: i64, state_id: u32) {
        let key = SectionKey::from_pos(pos);
        engine.set_section_mask(
            key.x,
            key.y,
            key.z,
            SectionMask::from_words([u64::MAX; 64]),
        );
        engine.set_section_states(key.x, key.y, key.z, vec![state_id; 4096]);
    }

    #[test]
    fn noop_neighbor_flags_skip_simple_updates() {
        let mut engine = Engine::new(-1, true, true, false);
        let pos = pack(1, 2, 3);
        stateful_section(&mut engine, pos, 1);
        engine.set_state_flags(vec![0, FLAG_NEIGHBOR_NOOP]);
        engine.push_record(record(KIND_SIMPLE, pos));
        assert_eq!(engine.step(), StepResult::Idle);
        assert_eq!(engine.stats().skipped_noop, 1);
        assert_eq!(engine.stats().executed, 0);

        engine.set_state_flags(vec![0, 0]);
        engine.push_record(record(KIND_SIMPLE, pos));
        assert!(matches!(engine.step(), StepResult::Exec(_)));
        assert_eq!(engine.stats().executed, 1);
    }

    #[test]
    fn noop_shape_and_full_flags_are_distinct() {
        let mut engine = Engine::new(-1, true, true, false);
        let pos = pack(1, 2, 3);
        stateful_section(&mut engine, pos, 2);
        engine.set_state_flags(vec![0, 0, FLAG_SHAPE_NOOP]);

        engine.push_record(RawRecord {
            kind: KIND_FULL,
            pos,
            state_id: 2,
            state_air: 0,
            ..RawRecord::default()
        });
        assert!(matches!(engine.step(), StepResult::Exec(Exec::Full { .. })));

        engine.push_record(RawRecord {
            kind: KIND_SHAPE,
            pos,
            direction: 0,
            state_id: 2,
            ..RawRecord::default()
        });
        assert_eq!(engine.step(), StepResult::Idle);
        assert_eq!(engine.stats().skipped_noop, 1);
    }

    #[test]
    fn noop_multi_direction_is_skipped() {
        let mut engine = Engine::new(-1, true, true, false);
        let pos = pack(8, 8, 8);
        stateful_section(&mut engine, pos, 1);
        engine.set_state_flags(vec![0, FLAG_NEIGHBOR_NOOP]);
        engine.push_record(RawRecord {
            kind: KIND_MULTI,
            pos,
            direction: -1,
            ..RawRecord::default()
        });
        assert_eq!(engine.step(), StepResult::Idle);
        assert_eq!(engine.stats().skipped_noop, 6);
    }

    #[test]
    fn removed_section_becomes_unknown() {
        let mut engine = Engine::new(-1, true, false, false);
        let pos = pack(0, 0, 0);
        solid_section(&mut engine, pos);
        assert!(engine.has_section(0, 0, 0));
        engine.remove_section(0, 0, 0);
        assert!(!engine.has_section(0, 0, 0));
        engine.push_record(record(KIND_SIMPLE, pos));
        assert!(matches!(engine.step(), StepResult::Exec(_)));
    }
}
