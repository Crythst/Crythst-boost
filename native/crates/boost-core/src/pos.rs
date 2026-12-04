//! Position packing and vanilla neighbour direction order.

pub const PACKED_Y_LENGTH: i32 = 12;
pub const PACKED_HORIZONTAL_LENGTH: i32 = 26;
pub const PACKED_Y_MASK: i64 = (1i64 << PACKED_Y_LENGTH) - 1;
pub const PACKED_HORIZONTAL_MASK: i64 = (1i64 << PACKED_HORIZONTAL_LENGTH) - 1;
pub const SECTION_SHIFT: i32 = 4;

/// Packs a block position exactly like `BlockPos.asLong(int, int, int)`.
#[inline]
pub fn pack(x: i32, y: i32, z: i32) -> i64 {
    ((x as i64 & PACKED_HORIZONTAL_MASK) << 38)
        | (y as i64 & PACKED_Y_MASK)
        | ((z as i64 & PACKED_HORIZONTAL_MASK) << 12)
}

/// Unpacks a block position into `(x, y, z)`.
#[inline]
pub fn unpack(packed: i64) -> (i32, i32, i32) {
    let x = (packed >> 38) as i32;
    let y = ((packed << 52) >> 52) as i32;
    let z = ((packed << 26) >> 38) as i32;
    (x, y, z)
}

/// Direction indices in the exact order used by `NeighborUpdater.UPDATE_ORDER`:
/// WEST, EAST, DOWN, UP, NORTH, SOUTH.
pub const UPDATE_ORDER: [Direction; 6] = [
    Direction::West,
    Direction::East,
    Direction::Down,
    Direction::Up,
    Direction::North,
    Direction::South,
];

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Direction {
    West,
    East,
    Down,
    Up,
    North,
    South,
}

impl Direction {
    #[inline]
    pub fn index(self) -> u8 {
        match self {
            Direction::West => 0,
            Direction::East => 1,
            Direction::Down => 2,
            Direction::Up => 3,
            Direction::North => 4,
            Direction::South => 5,
        }
    }

    #[inline]
    pub fn offset(self) -> (i32, i32, i32) {
        match self {
            Direction::West => (-1, 0, 0),
            Direction::East => (1, 0, 0),
            Direction::Down => (0, -1, 0),
            Direction::Up => (0, 1, 0),
            Direction::North => (0, 0, -1),
            Direction::South => (0, 0, 1),
        }
    }
}

#[inline]
pub fn direction(index: i32) -> Option<Direction> {
    UPDATE_ORDER.get(index as usize).copied()
}

#[inline]
pub fn relative(packed: i64, direction: Direction) -> i64 {
    let (x, y, z) = unpack(packed);
    let (dx, dy, dz) = direction.offset();
    pack(x + dx, y + dy, z + dz)
}

#[inline]
pub fn section_x(packed: i64) -> i32 {
    unpack(packed).0 >> SECTION_SHIFT
}

#[inline]
pub fn section_y(packed: i64) -> i32 {
    unpack(packed).1 >> SECTION_SHIFT
}

#[inline]
pub fn section_z(packed: i64) -> i32 {
    unpack(packed).2 >> SECTION_SHIFT
}

/// Local index inside a 16x16x16 section, matching `y * 256 + z * 16 + x`.
#[inline]
pub fn local_index(packed: i64) -> usize {
    let (x, y, z) = unpack(packed);
    (((y & 15) << 8) | ((z & 15) << 4) | (x & 15)) as usize
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn packs_like_block_pos() {
        // Values from BlockPos.asLong: x in the high bits, y in the low 12,
        // z in bits 12..37.
        assert_eq!(pack(0, 0, 0), 0);
        assert_eq!(pack(1, 0, 0), 1i64 << 38);
        assert_eq!(pack(0, 1, 0), 1);
        assert_eq!(pack(0, 0, 1), 1i64 << 12);
        let p = pack(-1234, -64, 5678);
        assert_eq!(unpack(p), (-1234, -64, 5678));
        for x in [-30000000, -1, 0, 1, 30000000] {
            for y in [-2048, -64, 0, 319, 2047] {
                for z in [-30000000, -1, 0, 1, 30000000] {
                    assert_eq!(unpack(pack(x, y, z)), (x, y, z));
                }
            }
        }
    }

    #[test]
    fn relative_uses_vanilla_order() {
        let origin = pack(10, 20, 30);
        assert_eq!(unpack(relative(origin, Direction::West)), (9, 20, 30));
        assert_eq!(unpack(relative(origin, Direction::East)), (11, 20, 30));
        assert_eq!(unpack(relative(origin, Direction::Down)), (10, 19, 30));
        assert_eq!(unpack(relative(origin, Direction::Up)), (10, 21, 30));
        assert_eq!(unpack(relative(origin, Direction::North)), (10, 20, 29));
        assert_eq!(unpack(relative(origin, Direction::South)), (10, 20, 31));
    }

    #[test]
    fn local_index_matches_section_layout() {
        assert_eq!(local_index(pack(0, 0, 0)), 0);
        assert_eq!(local_index(pack(15, 0, 0)), 15);
        assert_eq!(local_index(pack(0, 0, 15)), 15 * 16);
        assert_eq!(local_index(pack(0, 15, 0)), 15 * 256);
        assert_eq!(local_index(pack(15, 15, 15)), 4095);
    }
}
