package io.mikaple.crythst.boost.nativebridge;

import io.mikaple.crythst.boost.BoostConfig;
import io.mikaple.crythst.boost.BoostServer;
import io.mikaple.crythst.boost.CrythstBoost;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.redstone.ExperimentalRedstoneUtils;
import net.minecraft.world.level.redstone.NeighborUpdater;
import net.minecraft.world.level.redstone.Orientation;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.function.Consumer;

/**
 * One native engine per {@link ServerLevel}.
 *
 * <p>The engine owns the scheduling stack and the per-section air mirror. It
 * returns compact executable records; this class performs the actual vanilla
 * block callbacks. Every record maps one-to-one to a vanilla
 * {@code NeighborUpdates.runNext()} step, so the callback order is unchanged.</p>
 */
public final class NativeEngine {
    private static final int INITIAL_RECORDS = 256;
    private static final int MAX_RECORDS = 1 << 16;

    private final ServerLevel level;
    private final int maxChained;
    private final SectionMirror sections;
    private final boolean wireGraphEnabled;
    private long handle;
    private ByteBuffer input;
    private ByteBuffer output;
    private ByteBuffer statsBuffer;
    private int pending;
    private boolean active;
    private boolean failed;
    private boolean destroyed;
    private boolean skipAir;
    private final boolean skipNoop;
    private Consumer<BlockPos> debugListener;

    public NativeEngine(ServerLevel level, int maxChained, BoostConfig config) {
        this.level = level;
        this.maxChained = maxChained;
        this.skipAir = config.skipAirUpdates();
        this.skipNoop = config.skipNoopBlockUpdates();
        boolean experiments = level.enabledFeatures().contains(FeatureFlags.REDSTONE_EXPERIMENTS);
        this.handle = NativeBridge.createEngine(maxChained, skipAir, skipNoop, experiments);
        if (this.handle == 0) {
            throw new IllegalStateException("native createEngine returned a null handle");
        }
        this.input = allocate(INITIAL_RECORDS);
        this.output = ByteBuffer.allocateDirect(UpdateRecord.BYTES).order(ByteOrder.nativeOrder());
        this.statsBuffer = ByteBuffer.allocateDirect(NativeStats.BYTES).order(ByteOrder.nativeOrder());
        boolean mirrorStates = skipNoop || config.nativeWireTarget
                || config.nativeWireCallbackCache || config.nativeWireGraph;
        this.wireGraphEnabled = config.nativeWireGraph;
        this.sections = new SectionMirror(level, handle, mirrorStates, wireGraphEnabled);
        if (skipNoop || config.nativeWireTarget || config.nativeWireCallbackCache
                || config.nativeWireGraph) {
            int result = NativeBridge.setStateFlags(handle, BlockStateFlags.build());
            if (result == 0) {
                result = NativeBridge.setStatePowers(handle, BlockStateFlags.buildPowers());
            }
            if (result != 0) {
                CrythstBoost.LOGGER.warn("Could not install block-state flags/powers; "
                        + "native wire target/no-op fast paths will fall back");
            }
        }
        NativeBridge.setWireCallbackCache(handle, config.nativeWireCallbackCache);
        NativeBridge.setWireGraphEnabled(handle, config.nativeWireGraph);
    }

    public ServerLevel level() {
        return level;
    }

    public int maxChained() {
        return maxChained;
    }

    public boolean isFailed() {
        return failed;
    }

    public boolean isDestroyed() {
        return destroyed;
    }

    public SectionMirror sections() {
        return sections;
    }

    public void setDebugListener(Consumer<BlockPos> listener) {
        this.debugListener = listener;
    }

    /**
     * While a wire-network evaluator batches a component, suppress wire
     * callbacks in the neighbour scheduler; non-wire callbacks still run.
     */
    public void setSuppressWireCallbacks(boolean enabled) {
        if (!failed && !destroyed && handle != 0) {
            NativeBridge.setSuppressWireCallbacks(handle, enabled);
        }
    }

    /** Native incoming-wire-signal target, or -1 when a fallback is required. */
    public int wireTargetPower(BlockPos pos, int blockSignal) {
        if (failed || destroyed || handle == 0) {
            return -1;
        }
        return NativeBridge.wireTargetPower(handle, pos.asLong(), blockSignal);
    }

    public void setWireGraphEnabled(boolean enabled) {
        if (!failed && !destroyed && handle != 0) {
            NativeBridge.setWireGraphEnabled(handle, enabled);
        }
    }

    public void wireGraphEnqueue(BlockPos pos) {
        if (!failed && !destroyed && handle != 0) {
            NativeBridge.wireGraphEnqueue(handle, pos.asLong());
        }
    }

    public int wireGraphEnqueueBatch(long[] positions, int count) {
        if (failed || destroyed || handle == 0) {
            return -1;
        }
        return NativeBridge.wireGraphEnqueueBatch(handle, positions, count);
    }

    public int wireGraphPositions(long[] output) {
        if (failed || destroyed || handle == 0) {
            return -1;
        }
        return NativeBridge.wireGraphPositions(handle, output);
    }

    public void wireGraphRemove(long packedPos) {
        if (!failed && !destroyed && handle != 0) {
            NativeBridge.wireGraphRemove(handle, packedPos);
        }
    }

    public int wireGraphDrain(ByteBuffer output, int capacity) {
        if (failed || destroyed || handle == 0) {
            return -1;
        }
        return NativeBridge.wireGraphDrain(handle, output, capacity);
    }

    /** Full native target (assumes block signal 0), or -1 on fallback. */
    public int wireTargetFull(BlockPos pos) {
        if (failed || destroyed || handle == 0) {
            return -1;
        }
        return NativeBridge.wireTargetFull(handle, pos.asLong());
    }

    public void setBlockChanged(BlockPos pos, BlockState state) {
        if (failed || destroyed) {
            return;
        }
        sections.onBlockChanged(pos, state);
    }

    public void onChunkUnload(net.minecraft.world.level.chunk.LevelChunk chunk) {
        if (failed || destroyed) {
            return;
        }
        sections.onChunkUnload(chunk);
    }

    /**
     * Coupling point for Crythst-style region ticks: pre-warms the mirror for
     * every loaded section intersecting an inclusive block region.
     */
    public void ensureRegion(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        if (failed || destroyed) {
            return;
        }
        int minSectionX = minX >> 4;
        int minSectionY = Math.max(level.getMinSectionY(), minY >> 4);
        int minSectionZ = minZ >> 4;
        int maxSectionX = maxX >> 4;
        int maxSectionY = Math.min(level.getMaxSectionY(), maxY >> 4);
        int maxSectionZ = maxZ >> 4;
        for (int sectionX = minSectionX; sectionX <= maxSectionX; sectionX++) {
            for (int sectionZ = minSectionZ; sectionZ <= maxSectionZ; sectionZ++) {
                for (int sectionY = minSectionY; sectionY <= maxSectionY; sectionY++) {
                    sections.ensure(sectionX, sectionY, sectionZ);
                }
            }
        }
    }

    public void setSkipAir(boolean value) {
        this.skipAir = value;
        if (!failed && !destroyed) {
            NativeBridge.setConfig(handle, value, skipNoop, maxChained);
        }
    }

    public NativeStats stats() {
        if (failed || destroyed) {
            return new NativeStats(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        }
        int result = NativeBridge.getStats(handle, statsBuffer);
        if (result != 0) {
            return new NativeStats(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        }
        return NativeStats.read(statsBuffer);
    }

    public void destroy() {
        if (destroyed) {
            return;
        }
        destroyed = true;
        sections.clear();
        if (handle != 0) {
            NativeBridge.destroyEngine(handle);
            handle = 0;
        }
        input = null;
        output = null;
        statsBuffer = null;
    }

    // ------------------------------------------------------------------
    // Submission (called from the mixin-installed NeighborUpdater)
    // ------------------------------------------------------------------

    public boolean submitShape(Direction direction, BlockState neighborState, BlockPos pos,
                               BlockPos neighborPos, int updateFlags, int updateLimit) {
        if (unavailable()) {
            return false;
        }
        sections.ensure(pos);
        int offset = beginRecord();
        input.putLong(offset + UpdateRecord.offset(UpdateRecord.KIND), UpdateRecord.KIND_SHAPE);
        input.putLong(offset + UpdateRecord.offset(UpdateRecord.POS), pos.asLong());
        input.putLong(offset + UpdateRecord.offset(UpdateRecord.AUX_POS), neighborPos.asLong());
        input.putLong(offset + UpdateRecord.offset(UpdateRecord.STATE_ID), Block.getId(neighborState));
        input.putLong(offset + UpdateRecord.offset(UpdateRecord.DIRECTION), directionIndex(direction));
        input.putLong(offset + UpdateRecord.offset(UpdateRecord.UPDATE_FLAGS), updateFlags);
        input.putLong(offset + UpdateRecord.offset(UpdateRecord.UPDATE_LIMIT), updateLimit);
        return finishRecord();
    }

    public boolean submitSimple(BlockPos pos, Block changedBlock, Orientation orientation) {
        if (unavailable()) {
            return false;
        }
        sections.ensure(pos);
        int offset = beginRecord();
        input.putLong(offset + UpdateRecord.offset(UpdateRecord.KIND), UpdateRecord.KIND_SIMPLE);
        input.putLong(offset + UpdateRecord.offset(UpdateRecord.POS), pos.asLong());
        input.putLong(offset + UpdateRecord.offset(UpdateRecord.BLOCK_ID), BuiltInRegistries.BLOCK.getId(changedBlock));
        input.putLong(offset + UpdateRecord.offset(UpdateRecord.ORIENTATION), orientationIndex(orientation));
        return finishRecord();
    }

    public boolean submitFull(BlockState state, BlockPos pos, Block changedBlock,
                              Orientation orientation, boolean movedByPiston) {
        if (unavailable()) {
            return false;
        }
        int offset = beginRecord();
        input.putLong(offset + UpdateRecord.offset(UpdateRecord.KIND), UpdateRecord.KIND_FULL);
        input.putLong(offset + UpdateRecord.offset(UpdateRecord.POS), pos.asLong());
        input.putLong(offset + UpdateRecord.offset(UpdateRecord.STATE_ID), Block.getId(state));
        input.putLong(offset + UpdateRecord.offset(UpdateRecord.BLOCK_ID), BuiltInRegistries.BLOCK.getId(changedBlock));
        input.putLong(offset + UpdateRecord.offset(UpdateRecord.ORIENTATION), orientationIndex(orientation));
        input.putLong(offset + UpdateRecord.offset(UpdateRecord.MOVED_BY_PISTON), movedByPiston ? 1 : 0);
        input.putLong(offset + UpdateRecord.offset(UpdateRecord.STATE_AIR), state.isAir() ? 1 : 0);
        return finishRecord();
    }

    public boolean submitMulti(BlockPos pos, Block changedBlock, Direction skipDirection,
                               Orientation orientation) {
        if (unavailable()) {
            return false;
        }
        sections.ensureAround(pos);
        int offset = beginRecord();
        input.putLong(offset + UpdateRecord.offset(UpdateRecord.KIND), UpdateRecord.KIND_MULTI);
        input.putLong(offset + UpdateRecord.offset(UpdateRecord.POS), pos.asLong());
        input.putLong(offset + UpdateRecord.offset(UpdateRecord.BLOCK_ID), BuiltInRegistries.BLOCK.getId(changedBlock));
        input.putLong(offset + UpdateRecord.offset(UpdateRecord.ORIENTATION), orientationIndex(orientation));
        input.putLong(offset + UpdateRecord.offset(UpdateRecord.DIRECTION),
                skipDirection == null ? -1 : directionIndex(skipDirection));
        return finishRecord();
    }

    // ------------------------------------------------------------------
    // Scheduling loop
    // ------------------------------------------------------------------

    private boolean unavailable() {
        return failed || destroyed || handle == 0;
    }

    private int beginRecord() {
        if ((long) (pending + 1) * UpdateRecord.BYTES > input.capacity()) {
            growInput();
        }
        return pending * UpdateRecord.BYTES;
    }

    private boolean finishRecord() {
        pending++;
        if (!active) {
            drain();
        }
        return !failed;
    }

    private void drain() {
        active = true;
        try {
            while (true) {
                int produced;
                try {
                    produced = NativeBridge.step(handle, input, pending, output);
                } catch (Throwable t) {
                    fail(t);
                    return;
                }
                pending = 0;
                if (produced < 0) {
                    fail(new IllegalStateException("native step returned " + produced));
                    return;
                }
                if (produced == 0) {
                    return;
                }
                try {
                    execute(output);
                } catch (Throwable t) {
                    fail(t);
                    throw t;
                }
            }
        } finally {
            active = false;
            if (failed) {
                pending = 0;
                if (handle != 0) {
                    NativeBridge.reset(handle);
                }
            }
            if (wireGraphEnabled && !failed && !destroyed) {
                io.mikaple.crythst.boost.optimization.WireGraphRuntime.flush(level);
            }
        }
    }

    private void execute(ByteBuffer record) {
        int kind = (int) record.getLong(UpdateRecord.offset(UpdateRecord.KIND));
        long packedPos = record.getLong(UpdateRecord.offset(UpdateRecord.POS));
        long packedAux = record.getLong(UpdateRecord.offset(UpdateRecord.AUX_POS));
        BlockPos pos = BlockPos.of(packedPos);
        Block changedBlock = BuiltInRegistries.BLOCK.byId(
                (int) record.getLong(UpdateRecord.offset(UpdateRecord.BLOCK_ID)));

        switch (kind) {
            case UpdateRecord.EXEC_SIMPLE -> {
                Orientation orientation = orientationFromIndex(
                        (int) record.getLong(UpdateRecord.offset(UpdateRecord.ORIENTATION)));
                BlockState state = level.getBlockState(pos);
                notifyDebug(pos);
                NeighborUpdater.executeUpdate(level, state, pos, changedBlock, orientation, false);
            }
            case UpdateRecord.EXEC_FULL -> {
                Orientation orientation = orientationFromIndex(
                        (int) record.getLong(UpdateRecord.offset(UpdateRecord.ORIENTATION)));
                BlockState state = Block.stateById(
                        (int) record.getLong(UpdateRecord.offset(UpdateRecord.STATE_ID)));
                boolean moved = record.getLong(UpdateRecord.offset(UpdateRecord.MOVED_BY_PISTON)) != 0;
                notifyDebug(pos);
                NeighborUpdater.executeUpdate(level, state, pos, changedBlock, orientation, moved);
            }
            case UpdateRecord.EXEC_MULTI_INIT -> {
                Direction direction = directionFromIndex(
                        (int) record.getLong(UpdateRecord.offset(UpdateRecord.DIRECTION)));
                int skipIndex = (int) record.getLong(UpdateRecord.offset(UpdateRecord.UPDATE_LIMIT));
                Direction skip = skipIndex < 0 ? null : directionFromIndex(skipIndex);
                boolean first = record.getLong(UpdateRecord.offset(UpdateRecord.UPDATE_FLAGS)) != 0;
                BlockPos sourcePos = BlockPos.of(packedAux);
                if (first) {
                    notifyDebugMulti(sourcePos, skip);
                }

                // Vanilla `MultiNeighborUpdate.runNext` order:
                // neighbourPos -> getBlockState -> initialOrientation -> execute.
                BlockState state = level.getBlockState(pos);
                Orientation base = ExperimentalRedstoneUtils.initialOrientation(
                        level, skip == null ? null : skip.getOpposite(), null);
                int orientationIndex = base == null ? -1 : base.getIndex();
                if (NativeBridge.resolveMultiOrientation(handle, orientationIndex) < 0) {
                    throw new IllegalStateException("native resolveMultiOrientation rejected the update");
                }
                Orientation orientation = base == null ? null : base.withFront(direction);
                NeighborUpdater.executeUpdate(level, state, pos, changedBlock, orientation, false);
            }
            case UpdateRecord.EXEC_MULTI_DIR -> {
                Direction direction = directionFromIndex(
                        (int) record.getLong(UpdateRecord.offset(UpdateRecord.DIRECTION)));
                Orientation base = orientationFromIndex(
                        (int) record.getLong(UpdateRecord.offset(UpdateRecord.ORIENTATION)));
                int stateId = (int) record.getLong(UpdateRecord.offset(UpdateRecord.STATE_ID));
                int skipIndex = (int) record.getLong(UpdateRecord.offset(UpdateRecord.UPDATE_LIMIT));
                Direction skip = skipIndex < 0 ? null : directionFromIndex(skipIndex);
                boolean first = record.getLong(UpdateRecord.offset(UpdateRecord.UPDATE_FLAGS)) != 0;
                BlockPos sourcePos = BlockPos.of(packedAux);
                if (first) {
                    notifyDebugMulti(sourcePos, skip);
                }
                BlockState state = stateId == -1 ? level.getBlockState(pos) : Block.stateById(stateId);
                Orientation orientation = null;
                if (level.enabledFeatures().contains(FeatureFlags.REDSTONE_EXPERIMENTS) && base != null) {
                    orientation = base.withFront(direction);
                }
                NeighborUpdater.executeUpdate(level, state, pos, changedBlock, orientation, false);
            }
            case UpdateRecord.EXEC_SHAPE -> {
                Direction direction = directionFromIndex(
                        (int) record.getLong(UpdateRecord.offset(UpdateRecord.DIRECTION)));
                BlockState neighborState = Block.stateById(
                        (int) record.getLong(UpdateRecord.offset(UpdateRecord.STATE_ID)));
                int updateFlags = (int) record.getLong(UpdateRecord.offset(UpdateRecord.UPDATE_FLAGS));
                int updateLimit = (int) record.getLong(UpdateRecord.offset(UpdateRecord.UPDATE_LIMIT));
                BlockPos neighborPos = BlockPos.of(packedAux);
                notifyDebug(pos);
                NeighborUpdater.executeShapeUpdate(level, direction, pos, neighborPos,
                        neighborState, updateFlags, updateLimit);
            }
            default -> throw new IllegalStateException("unknown native executable record kind " + kind);
        }
    }

    private void notifyDebug(BlockPos pos) {
        Consumer<BlockPos> listener = debugListener;
        if (listener != null) {
            listener.accept(pos);
        }
    }

    private void notifyDebugMulti(BlockPos sourcePos, Direction skip) {
        Consumer<BlockPos> listener = debugListener;
        if (listener == null) {
            return;
        }
        for (Direction direction : NeighborUpdater.UPDATE_ORDER) {
            if (direction != skip) {
                listener.accept(sourcePos.relative(direction));
            }
        }
    }

    private void fail(Throwable cause) {
        if (failed) {
            return;
        }
        failed = true;
        if (BoostConfig.get().logEngineErrors) {
            CrythstBoost.LOGGER.error("Crythst Boost native engine failed for {}; "
                    + "falling back to vanilla neighbour updates for the rest of this level",
                    level.dimension().identifier(), cause);
        } else {
            CrythstBoost.LOGGER.error("Crythst Boost native engine failed for {}: {}",
                    level.dimension().identifier(), cause.toString());
        }
        BoostServer.onEngineFailed(level, this);
    }

    private void growInput() {
        int currentRecords = input.capacity() / UpdateRecord.BYTES;
        int nextRecords = Math.max(currentRecords * 2, INITIAL_RECORDS);
        if (nextRecords > MAX_RECORDS) {
            throw new IllegalStateException("block-update burst exceeded " + MAX_RECORDS + " records");
        }
        ByteBuffer next = allocate(nextRecords);
        for (int index = 0; index < pending * UpdateRecord.BYTES; index++) {
            next.put(index, input.get(index));
        }
        input = next;
    }

    private static ByteBuffer allocate(int records) {
        return ByteBuffer.allocateDirect(records * UpdateRecord.BYTES)
                .order(ByteOrder.nativeOrder());
    }

    private static int directionIndex(Direction direction) {
        for (int index = 0; index < NeighborUpdater.UPDATE_ORDER.length; index++) {
            if (NeighborUpdater.UPDATE_ORDER[index] == direction) {
                return index;
            }
        }
        throw new IllegalArgumentException("unknown direction " + direction);
    }

    private static Direction directionFromIndex(int index) {
        if (index < 0 || index >= NeighborUpdater.UPDATE_ORDER.length) {
            throw new IllegalArgumentException("invalid direction index " + index);
        }
        return NeighborUpdater.UPDATE_ORDER[index];
    }

    private static long orientationIndex(Orientation orientation) {
        return orientation == null ? -1 : orientation.getIndex();
    }

    private static Orientation orientationFromIndex(int index) {
        return index < 0 ? null : Orientation.fromIndex(index);
    }
}
