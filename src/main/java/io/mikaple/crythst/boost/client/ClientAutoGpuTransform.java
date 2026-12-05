package io.mikaple.crythst.boost.client;

import io.mikaple.crythst.boost.BoostConfig;
import io.mikaple.crythst.boost.CrythstBoost;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Automatically benchmarks the optional GPU transform paths.
 *
 * <p>Moving the pose transform to a GPU compute pass is a win while the CPU is
 * the frame-time limiter, but a loss once the GPU is saturated: it adds a
 * compute pass on a queue that is already behind. Rather than guessing from a
 * single profile, this governor periodically measures the average frame time
 * with the paths on and off and keeps the faster choice.</p>
 *
 * <p>The measurement is a plain A/B over consecutive short windows on the
 * render thread. Both paths are visually identical to the CPU fallback, so
 * switching them at a frame boundary is invisible. The decision is only ever
 * relaxed below the user's configured toggles: if a path is disabled in the
 * config it stays disabled.</p>
 */
public final class ClientAutoGpuTransform {
    /** Let the world settle after joining before the first measurement. */
    private static final long INITIAL_DELAY_NANOS = 8_000_000_000L;
    /** Length of one A/B window. */
    private static final long MEASURE_NANOS = 1_200_000_000L;
    /** How long to trust a decision before measuring again. */
    private static final long HOLD_NANOS = 60_000_000_000L;
    /** Ignore hitches longer than this so loading does not skew the average. */
    private static final long MAX_FRAME_NANOS = 200_000_000L;
    /** Minimum samples for a window to count. */
    private static final int MIN_FRAMES = 15;
    /** Require the disabled path to be at least this much faster. */
    private static final double MARGIN = 0.03;

    private enum Phase {
        HOLD,
        MEASURE_ON,
        MEASURE_OFF
    }

    private static volatile boolean allowed = true;
    private static Phase phase = Phase.HOLD;
    private static boolean decided;
    private static long phaseStart;
    private static long frameStart;
    private static long windowNanos;
    private static int windowFrames;
    private static long onNanos;
    private static long offNanos;
    private static boolean lastLoggedAllowed = true;
    private static boolean loggedFirstDecision;

    private static final Path STATE_PATH = FabricLoader.getInstance().getConfigDir()
            .resolve("crythst-boost-gpu-state.txt");

    static {
        // Start from the previous session's decision so a GPU-bound scene does
        // not pay for the transforms during the first measurement delay.
        allowed = loadPersisted();
        lastLoggedAllowed = allowed;
    }

    private ClientAutoGpuTransform() {
    }

    /** Whether the GPU transform paths may run this frame. */
    public static boolean allowed() {
        return allowed;
    }

    /** Drops the measurement state, e.g. after leaving a world. */
    public static void reset() {
        phase = Phase.HOLD;
        decided = false;
        phaseStart = 0;
        frameStart = 0;
        windowNanos = 0;
        windowFrames = 0;
    }

    /**
     * Advances the governor. Called once per frame before any transform
     * capture, so the on/off choice stays fixed for the whole frame.
     */
    public static void beginFrame() {
        if (!enabled()) {
            if (!allowed) {
                allowed = true;
            }
            phase = Phase.HOLD;
            decided = false;
            phaseStart = 0;
            frameStart = 0;
            windowNanos = 0;
            windowFrames = 0;
            return;
        }
        long now = System.nanoTime();
        if (frameStart != 0) {
            long dt = now - frameStart;
            if (dt > 0 && dt < MAX_FRAME_NANOS) {
                windowNanos += dt;
                windowFrames++;
            }
        }
        frameStart = now;
        if (phaseStart == 0) {
            phaseStart = now;
        }
        switch (phase) {
            case HOLD -> {
                long hold = decided ? HOLD_NANOS : INITIAL_DELAY_NANOS;
                if (now - phaseStart >= hold) {
                    start(Phase.MEASURE_ON, now);
                }
            }
            case MEASURE_ON -> {
                if (now - phaseStart >= MEASURE_NANOS) {
                    finishWindow(now, true);
                }
            }
            case MEASURE_OFF -> {
                if (now - phaseStart >= MEASURE_NANOS) {
                    finishWindow(now, false);
                }
            }
        }
    }

    private static void finishWindow(long now, boolean on) {
        if (windowFrames < MIN_FRAMES) {
            // Too few samples (loading screen, hitch); restart this window.
            windowNanos = 0;
            windowFrames = 0;
            phaseStart = now;
            return;
        }
        long avg = windowNanos / windowFrames;
        if (on) {
            onNanos = avg;
            start(Phase.MEASURE_OFF, now);
            return;
        }
        offNanos = avg;
        boolean offFaster = offNanos + (long) (offNanos * MARGIN) < onNanos;
        allowed = !offFaster;
        decided = true;
        start(Phase.HOLD, now);
        if (allowed != lastLoggedAllowed || !loggedFirstDecision) {
            lastLoggedAllowed = allowed;
            loggedFirstDecision = true;
            persist(allowed);
            CrythstBoost.LOGGER.info(
                    "Auto GPU transform: {} (on={}ms off={}ms)",
                    allowed ? "enabled" : "disabled (GPU-bound)",
                    onNanos / 1_000_000.0, offNanos / 1_000_000.0);
        }
    }

    private static boolean loadPersisted() {
        try {
            if (Files.isRegularFile(STATE_PATH)) {
                String value = Files.readString(STATE_PATH).trim();
                if (value.equalsIgnoreCase("off") || value.equalsIgnoreCase("false")) {
                    return false;
                }
                if (value.equalsIgnoreCase("on") || value.equalsIgnoreCase("true")) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
            // Fall back to the safe default.
        }
        return true;
    }

    private static void persist(boolean value) {
        try {
            Files.createDirectories(STATE_PATH.getParent());
            Files.writeString(STATE_PATH, value ? "on" : "off");
        } catch (Throwable ignored) {
            // The governor still works in-memory.
        }
    }

    private static void start(Phase next, long now) {
        if (next == Phase.MEASURE_ON) {
            allowed = true;
        } else if (next == Phase.MEASURE_OFF) {
            allowed = false;
        }
        phase = next;
        phaseStart = now;
        windowNanos = 0;
        windowFrames = 0;
        // Skip the transition frame so the switch itself is not measured.
        frameStart = 0;
    }

    private static boolean enabled() {
        BoostConfig config = BoostConfig.get();
        return config.clientAutoGpuTransform
                && (config.clientModelGpuTransform || config.clientTextGpuTransform);
    }
}
