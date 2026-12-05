package io.mikaple.crythst.boost.nativebridge;

import io.mikaple.crythst.boost.CrythstBoost;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.redstone.NeighborUpdater;

import java.util.Arrays;

/**
 * Mirrors a conservative "is this position air?" bit for every 16x16x16
 * section that the native engine has actually seen.
 *
 * <p>Only loaded sections are mirrored, and only on demand. A section that is
 * not mirrored is treated as unknown by Rust, which then lets Java execute the
 * update. This makes the fast path opt-in per section and keeps correctness
 * when chunks unload or mods write directly to section storage.</p>
 *
 * <p>The mirror is a pure read cache: it never changes world state and never
 * consumes the level random. It is updated from the vanilla
 * {@code LevelChunk.setBlockState} return hook, i.e. after every accepted
 * block write.</p>
 */
public final class SectionMirror {
    private final ServerLevel level;
    private final long handle;
    private final boolean mirrorStates;
    private final LongOpenHashSet known = new LongOpenHashSet();
    private final long[] scratch = new long[64];
    private final int[] stateScratch;
    private final boolean graphEnabled;
    private boolean disabled;

    public SectionMirror(ServerLevel level, long handle, boolean mirrorStates, boolean graphEnabled) {
        this.level = level;
        this.handle = handle;
        this.mirrorStates = mirrorStates;
        this.stateScratch = mirrorStates ? new int[4096] : null;
        this.graphEnabled = graphEnabled;
    }

    /** Ensures the section containing {@code pos} is mirrored, if loaded. */
    public void ensure(BlockPos pos) {
        ensure(
                SectionPos.blockToSectionCoord(pos.getX()),
                SectionPos.blockToSectionCoord(pos.getY()),
                SectionPos.blockToSectionCoord(pos.getZ())
        );
    }

    /** Ensures the six neighbours of a multi-neighbour update are mirrored. */
    public void ensureAround(BlockPos pos) {
        int x = pos.getX();
        int y = pos.getY();
        int z = pos.getZ();
        ensure(SectionPos.blockToSectionCoord(x),
                SectionPos.blockToSectionCoord(y),
                SectionPos.blockToSectionCoord(z));
        // Avoid six BlockPos allocations on the hot path. Adjusting the block
        // coordinate and converting to a section coordinate is equivalent to
        // `pos.relative(direction)`.
        for (Direction direction : NeighborUpdater.UPDATE_ORDER) {
            ensure(SectionPos.blockToSectionCoord(x + direction.getStepX()),
                    SectionPos.blockToSectionCoord(y + direction.getStepY()),
                    SectionPos.blockToSectionCoord(z + direction.getStepZ()));
        }
    }

    /** Ensures one section by section coordinates. */
    public void ensure(int sectionX, int sectionY, int sectionZ) {
        if (disabled) {
            return;
        }
        long key = SectionPos.asLong(sectionX, sectionY, sectionZ);
        if (known.contains(key)) {
            return;
        }

        LevelChunk chunk = level.getChunkSource().getChunkNow(sectionX, sectionZ);
        if (chunk == null) {
            return;
        }
        int sectionIndex = chunk.getSectionIndexFromSectionY(sectionY);
        LevelChunkSection[] sections = chunk.getSections();
        if (sectionIndex < 0 || sectionIndex >= sections.length) {
            return;
        }
        LevelChunkSection section = sections[sectionIndex];
        LongArrayList unsupportedWires = new LongArrayList();

        Arrays.fill(scratch, 0L);
        if (mirrorStates) {
            Arrays.fill(stateScratch, 0);
        }
        if (!section.hasOnlyAir() && section.maybeHas(state -> !state.isAir())) {
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        BlockState state = section.getBlockState(x, y, z);
                        int index = (y << 8) | (z << 4) | x;
                        if (mirrorStates) {
                            stateScratch[index] = Block.getId(state);
                        }
                        if (state.is(Blocks.REDSTONE_WIRE)) {
                            BlockPos worldPos = new BlockPos(
                                    sectionX * 16 + x, sectionY * 16 + y, sectionZ * 16 + z);
                            if (!state.canSurvive(level, worldPos)) {
                                unsupportedWires.add(worldPos.asLong());
                            }
                        }
                        if (!state.isAir()) {
                            scratch[index >>> 6] |= 1L << (index & 63);
                        }
                    }
                }
            }
        } else if (mirrorStates) {
            // Air-only section: all state ids are the air state.
            int airId = Block.getId(section.getBlockState(0, 0, 0));
            Arrays.fill(stateScratch, airId);
        }

        int result = NativeBridge.setSectionMask(handle, sectionX, sectionY, sectionZ, scratch);
        if (result == 0 && mirrorStates) {
            result = NativeBridge.setSectionStates(handle, sectionX, sectionY, sectionZ, stateScratch);
        }
        if (result == 0) {
            known.add(key);
            for (int i = 0; i < unsupportedWires.size(); i++) {
                NativeBridge.wireGraphRemove(handle, unsupportedWires.getLong(i));
            }
        } else {
            disable("setSectionMask/setSectionStates returned " + result);
        }
    }

    /** Updates the bit and mirrored state id for an accepted block write. */
    public void onBlockChanged(BlockPos pos, BlockState state) {
        if (disabled) {
            return;
        }
        int sectionX = SectionPos.blockToSectionCoord(pos.getX());
        int sectionY = SectionPos.blockToSectionCoord(pos.getY());
        int sectionZ = SectionPos.blockToSectionCoord(pos.getZ());
        if (!known.contains(SectionPos.asLong(sectionX, sectionY, sectionZ))) {
            return;
        }
        NativeBridge.setBlock(handle, pos.asLong(),
                mirrorStates ? Block.getId(state) : 0, state.isAir());
        if (graphEnabled) {
            if (state.is(Blocks.REDSTONE_WIRE) && !state.canSurvive(level, pos)) {
                NativeBridge.wireGraphRemove(handle, pos.asLong());
            }
            BlockPos above = pos.above();
            BlockState aboveState = level.getBlockState(above);
            if (aboveState.is(Blocks.REDSTONE_WIRE) && !aboveState.canSurvive(level, above)) {
                NativeBridge.wireGraphRemove(handle, above.asLong());
            }
        }
    }

    /** Drops every mirrored section of an unloading chunk. */
    public void onChunkUnload(LevelChunk chunk) {
        if (disabled) {
            return;
        }
        int chunkX = chunk.getPos().x();
        int chunkZ = chunk.getPos().z();
        for (int sectionY = level.getMinSectionY(); sectionY <= level.getMaxSectionY(); sectionY++) {
            long key = SectionPos.asLong(chunkX, sectionY, chunkZ);
            if (known.remove(key)) {
                NativeBridge.removeSection(handle, chunkX, sectionY, chunkZ);
            }
        }
    }

    /** Forgets everything. The next access rebuilds masks lazily. */
    public void clear() {
        if (!disabled) {
            NativeBridge.clearSections(handle);
        }
        known.clear();
    }

    public int knownSections() {
        return known.size();
    }

    private void disable(String reason) {
        if (disabled) {
            return;
        }
        disabled = true;
        CrythstBoost.LOGGER.error("Crythst Boost section mirror disabled ({}); "
                + "air fast-path falls back to conservative execution", reason);
    }
}
