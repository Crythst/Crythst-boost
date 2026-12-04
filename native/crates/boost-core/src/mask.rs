//! Per-section occupancy bitmask.
//!
//! One bit per block position; `1` means "not air". The mask is deliberately
//! conservative: a missing section means "unknown", and the engine then lets
//! Java execute the update instead of skipping it.

pub const SECTION_VOLUME: usize = 16 * 16 * 16;
pub const SECTION_WORDS: usize = SECTION_VOLUME / 64;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct SectionMask {
    words: [u64; SECTION_WORDS],
}

impl Default for SectionMask {
    fn default() -> Self {
        Self {
            words: [0; SECTION_WORDS],
        }
    }
}

impl SectionMask {
    pub fn from_words(words: [u64; SECTION_WORDS]) -> Self {
        Self { words }
    }

    #[inline]
    pub fn is_air(&self, index: usize) -> bool {
        let word = self.words[index >> 6];
        (word & (1u64 << (index & 63))) == 0
    }

    #[inline]
    pub fn set_solid(&mut self, index: usize, solid: bool) {
        let word = &mut self.words[index >> 6];
        let bit = 1u64 << (index & 63);
        if solid {
            *word |= bit;
        } else {
            *word &= !bit;
        }
    }

    #[inline]
    pub fn words(&self) -> &[u64; SECTION_WORDS] {
        &self.words
    }

    /// Number of non-air positions. Used by diagnostics and tests.
    pub fn solid_count(&self) -> u32 {
        self.words.iter().map(|word| word.count_ones()).sum()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn bits_round_trip() {
        let mut mask = SectionMask::default();
        assert!(mask.is_air(0));
        assert!(mask.is_air(4095));
        mask.set_solid(0, true);
        mask.set_solid(4095, true);
        assert!(!mask.is_air(0));
        assert!(!mask.is_air(4095));
        assert!(mask.is_air(1));
        assert_eq!(mask.solid_count(), 2);
        mask.set_solid(0, false);
        assert!(mask.is_air(0));
        assert_eq!(mask.solid_count(), 1);
    }
}
