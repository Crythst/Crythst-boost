package io.mikaple.crythst.boost;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Diagnostic redstone stress test used to profile block-update hot spots.
 *
 * <p>Builds a 31x31 redstone-wire grid and toggles a redstone block at its
 * centre once per server tick. The grid spans a 3x3 chunk area, so a single
 * toggle fans out through several chunks and exercises neighbour updates,
 * shape updates, section palette access and (optionally) scheduled ticks.</p>
 *
 * <p>This is a diagnostic command, not something that runs automatically.
 * Start a JFR recording with {@code -PboostJfr=/tmp/boost.jfr} while running
 * it to see where the time actually goes.</p>
 */
public final class StressTest {
    private static final int RADIUS = 15;
    private static final int GRID = RADIUS * 2 + 1;
    private static final BlockPos ORIGIN = new BlockPos(20000, 100, 20000);

    private StressTest() {
    }

    private record Run(ServerLevel level, BlockPos origin, int totalTicks, long startNanos) {
        static Run start(ServerLevel level, int totalTicks) {
            return new Run(level, ORIGIN, totalTicks, System.nanoTime());
        }
    }

    private static final class State {
        int tick;
        long previousNanos;
        long totalNanos;
        long maxNanos;
        boolean placingSource = true;
        int toggles;
    }

    private static final class ActiveRun {
        final Run run;
        final State state = new State();

        ActiveRun(Run run) {
            this.run = run;
        }
    }

    private static volatile ActiveRun activeRun;

    /** Builds the circuit and starts toggling once per server tick. */
    public static void start(ServerLevel level, int ticks) {
        if (activeRun != null) {
            CrythstBoost.LOGGER.warn("Crythst Boost stress test already running");
            return;
        }
        Run run = Run.start(level, Math.max(1, ticks));
        build(level, run.origin);
        ActiveRun active = new ActiveRun(run);
        active.state.previousNanos = System.nanoTime();
        activeRun = active;
        CrythstBoost.LOGGER.info("Crythst Boost stress test started: {} ticks, origin {}, grid {}x{}",
                run.totalTicks, run.origin, GRID, GRID);
    }

    /** Called from the global end-server-tick listener. */
    public static void tick() {
        ActiveRun active = activeRun;
        if (active == null) {
            return;
        }
        Run run = active.run;
        State state = active.state;

        long now = System.nanoTime();
        if (state.tick > 0) {
            long elapsed = now - state.previousNanos;
            state.totalNanos += elapsed;
            state.maxNanos = Math.max(state.maxNanos, elapsed);
        }
        state.previousNanos = now;
        state.tick++;

        BlockPos source = run.origin;
        BlockState next = state.placingSource
                ? Blocks.REDSTONE_BLOCK.defaultBlockState()
                : Blocks.AIR.defaultBlockState();
        run.level.setBlock(source, next, 3);
        state.placingSource = !state.placingSource;
        state.toggles++;

        if (state.tick >= run.totalTicks) {
            activeRun = null;
            double totalMs = state.totalNanos / 1_000_000.0;
            double avgMs = state.toggles == 0 ? 0.0 : totalMs / state.toggles;
            double maxMs = state.maxNanos / 1_000_000.0;
            double wallSeconds = (System.nanoTime() - run.startNanos) / 1_000_000_000.0;
            CrythstBoost.LOGGER.info(
                    "Crythst Boost stress test done: toggles={} total={}ms avg={}ms max={}ms wall={}s",
                    state.toggles,
                    String.format("%.2f", totalMs),
                    String.format("%.3f", avgMs),
                    String.format("%.3f", maxMs),
                    String.format("%.2f", wallSeconds));
        }
    }

    public static boolean isRunning() {
        return activeRun != null;
    }

    private static void build(ServerLevel level, BlockPos origin) {
        // Load every chunk touched by the grid synchronously.
        for (int chunkX = (origin.getX() - RADIUS) >> 4;
             chunkX <= (origin.getX() + RADIUS) >> 4; chunkX++) {
            for (int chunkZ = (origin.getZ() - RADIUS) >> 4;
                 chunkZ <= (origin.getZ() + RADIUS) >> 4; chunkZ++) {
                level.getChunk(chunkX, chunkZ);
            }
        }

        for (int x = -RADIUS - 1; x <= RADIUS + 1; x++) {
            for (int z = -RADIUS - 1; z <= RADIUS + 1; z++) {
                level.setBlock(origin.offset(x, -1, z), Blocks.STONE.defaultBlockState(), 3);
                level.setBlock(origin.offset(x, 0, z), Blocks.AIR.defaultBlockState(), 3);
            }
        }
        for (int x = -RADIUS; x <= RADIUS; x++) {
            for (int z = -RADIUS; z <= RADIUS; z++) {
                level.setBlock(origin.offset(x, 0, z), Blocks.REDSTONE_WIRE.defaultBlockState(), 3);
            }
        }
        level.setBlock(origin, Blocks.REDSTONE_BLOCK.defaultBlockState(), 3);
    }
}
