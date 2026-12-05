package io.mikaple.crythst.boost;

import io.mikaple.crythst.boost.bridge.LevelNeighborUpdaterBridge;
import io.mikaple.crythst.boost.mixin.CollectingNeighborUpdaterAccessor;
import io.mikaple.crythst.boost.mixin.ServerLevelTicksAccessor;
import io.mikaple.crythst.boost.nativebridge.NativeBridge;
import io.mikaple.crythst.boost.nativebridge.NativeCollectingNeighborUpdater;
import io.mikaple.crythst.boost.nativebridge.NativeEngine;
import io.mikaple.crythst.boost.nativebridge.NativeStats;
import io.mikaple.crythst.boost.nativebridge.NativeTickRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.redstone.CollectingNeighborUpdater;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Per-server lifecycle and registry for native engines.
 *
 * <p>All methods are expected to run on the server thread. Level construction,
 * chunk events, block writes and commands all satisfy that invariant.</p>
 */
public final class BoostServer {
    private static final Map<ServerLevel, NativeEngine> ENGINES = new IdentityHashMap<>();

    private BoostServer() {
    }

    /** Called from the {@code ServerLevel} constructor mixin. */
    public static void install(ServerLevel level) {
        BoostConfig config = BoostConfig.get();
        if (!config.isUsable() || !NativeBridge.AVAILABLE) {
            return;
        }

        LevelNeighborUpdaterBridge bridge = (LevelNeighborUpdaterBridge) (Object) level;
        CollectingNeighborUpdater current = bridge.crythstboost$getNeighborUpdater();
        if (current instanceof NativeCollectingNeighborUpdater existing) {
            if (!existing.failed()) {
                return;
            }
            // A failed engine left a vanilla-delegating shim in place. Replace
            // it with a fresh engine when the operator re-enables the mod.
            NativeEngine old = ENGINES.remove(level);
            if (old != null) {
                old.destroy();
            }
        }

        try {
            int maxChained = ((CollectingNeighborUpdaterAccessor) current)
                    .crythstboost$maxChainedNeighborUpdates();
            if (config.maxChainedUpdatesOverride >= 0) {
                maxChained = config.maxChainedUpdatesOverride;
            }
            NativeEngine engine = new NativeEngine(level, maxChained, config);
            bridge.crythstboost$setNeighborUpdater(
                    new NativeCollectingNeighborUpdater(level, maxChained, engine));
            ENGINES.put(level, engine);
            if (config.nativeScheduledTicks) {
                try {
                    ServerLevelTicksAccessor ticks = (ServerLevelTicksAccessor) (Object) level;
                    NativeTickRegistry.attach(ticks.crythstboost$blockTicks());
                    NativeTickRegistry.attach(ticks.crythstboost$fluidTicks());
                } catch (Throwable t) {
                    CrythstBoost.LOGGER.error("Could not attach native scheduled-tick indexes for {}; "
                            + "vanilla LevelTicks remains active", level.dimension().identifier(), t);
                }
            }
            CrythstBoost.LOGGER.info("Installed native block-update engine for {} (maxChained={}, skipAir={}, scheduledTicks={})",
                    level.dimension().identifier(), maxChained, config.skipAirUpdates,
                    config.nativeScheduledTicks);
        } catch (Throwable t) {
            CrythstBoost.LOGGER.error("Could not install the native block-update engine for {}; "
                    + "keeping vanilla neighbour updates", level.dimension().identifier(), t);
        }
    }

    /** Restores the vanilla updater and frees native resources. */
    public static void uninstall(ServerLevel level) {
        NativeEngine engine = ENGINES.remove(level);
        if (engine == null) {
            return;
        }
        LevelNeighborUpdaterBridge bridge = (LevelNeighborUpdaterBridge) (Object) level;
        if (bridge.crythstboost$getNeighborUpdater()
                instanceof NativeCollectingNeighborUpdater) {
            bridge.crythstboost$setNeighborUpdater(
                    new CollectingNeighborUpdater(level, engine.maxChained()));
        }
        try {
            ServerLevelTicksAccessor ticks = (ServerLevelTicksAccessor) (Object) level;
            NativeTickRegistry.detach(ticks.crythstboost$blockTicks());
            NativeTickRegistry.detach(ticks.crythstboost$fluidTicks());
        } catch (Throwable ignored) {
            // The accessor is available whenever the mixin is applied; this is
            // only defensive for unusual test environments.
        }
        engine.destroy();
    }

    /** Called after an accepted {@code LevelChunk.setBlockState}. */
    public static void onBlockChanged(ServerLevel level, BlockPos pos, BlockState state) {
        io.mikaple.crythst.boost.optimization.WireUpdateCache.onBlockChanged(level, pos);
        NativeEngine engine = ENGINES.get(level);
        if (engine != null) {
            engine.setBlockChanged(pos, state);
        }
    }

    public static void onChunkUnload(ServerLevel level, LevelChunk chunk) {
        io.mikaple.crythst.boost.optimization.WireUpdateCache.onChunkUnload(level);
        NativeEngine engine = ENGINES.get(level);
        if (engine != null) {
            engine.onChunkUnload(chunk);
        }
    }

    public static void onEngineFailed(ServerLevel level, NativeEngine engine) {
        if (ENGINES.get(level) == engine) {
            ENGINES.remove(level);
        }
        try {
            ServerLevelTicksAccessor ticks = (ServerLevelTicksAccessor) (Object) level;
            NativeTickRegistry.detach(ticks.crythstboost$blockTicks());
            NativeTickRegistry.detach(ticks.crythstboost$fluidTicks());
        } catch (Throwable ignored) {
            // Best-effort cleanup; shutdown() clears any remaining indexes.
        }
    }

    public static NativeEngine engine(ServerLevel level) {
        return ENGINES.get(level);
    }

    public static List<NativeEngine> engines() {
        return new ArrayList<>(ENGINES.values());
    }

    public static NativeStats aggregateStats() {
        NativeStats total = new NativeStats(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        for (NativeEngine engine : ENGINES.values()) {
            total = total.plus(engine.stats());
        }
        return total;
    }

    /** Idempotently installs every level that does not have an engine yet. */
    public static void ensureInstalled(MinecraftServer server) {
        if (server == null) {
            return;
        }
        for (ServerLevel level : server.getAllLevels()) {
            install(level);
        }
    }

    /** Reloads config and reinstalls every level, including auxiliary levels. */
    public static void reload(MinecraftServer server) {
        List<ServerLevel> levels = new ArrayList<>();
        if (server != null) {
            for (ServerLevel level : server.getAllLevels()) {
                levels.add(level);
            }
        }
        for (ServerLevel level : new ArrayList<>(ENGINES.keySet())) {
            if (!levels.contains(level)) {
                levels.add(level);
            }
        }
        for (ServerLevel level : levels) {
            uninstall(level);
        }
        for (ServerLevel level : levels) {
            install(level);
        }
    }

    /** Server-stopping hook: restore vanilla and free every native handle. */
    public static void shutdown() {
        for (ServerLevel level : new ArrayList<>(ENGINES.keySet())) {
            uninstall(level);
        }
        ENGINES.clear();
        NativeTickRegistry.shutdown();
        io.mikaple.crythst.boost.optimization.WireUpdateCache.shutdown();
        io.mikaple.crythst.boost.optimization.WireGraphRuntime.shutdown();
    }
}
