package io.mikaple.crythst.boost.mixin.client;

import io.mikaple.crythst.boost.BoostConfig;
import io.mikaple.crythst.boost.CrythstBoost;
import io.mikaple.crythst.boost.client.ClientParticleTickCulling;
import io.mikaple.crythst.boost.client.ParticleEngineCountAccessor;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.particle.ParticleGroup;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Arrays;
import java.util.Iterator;
import java.util.Queue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Ticks large particle groups on a small worker pool.
 *
 * <p>Particle ticking (movement, collision, light sampling) dominates very
 * dense scenes and is otherwise single-threaded. Each group is snapshotted on
 * the client thread, split into fixed ranges and ticked on daemon workers; the
 * client thread joins before removing dead particles and returning to vanilla
 * code, so the render/extract phase never sees a concurrently mutated queue.
 * New particles spawned by a tick go through the now-serialized
 * {@code ParticleEngine.add}.</p>
 *
 * <p>Only groups above {@code clientParticleParallelThreshold} are parallelized,
 * and {@code clientParticleParallelTick = false} restores vanilla behaviour.</p>
 */
@Mixin(ParticleGroup.class)
public abstract class ParticleGroupParallelTickMixin {
    @Unique
    private static final int CRYTHSTBOOST_MAX_THREADS = 8;

    @Unique
    private static ExecutorService crythstboost$executor;
    @Unique
    private static Particle[] crythstboost$snapshot = new Particle[0];
    @Unique
    private static int crythstboost$snapshotSize;
    @Unique
    private static boolean crythstboost$loggedFailure;

    @Shadow
    @Final
    protected Queue<Particle> particles;
    @Shadow
    @Final
    protected ParticleEngine engine;

    @Inject(method = "tickParticles", at = @At("HEAD"), cancellable = true)
    private void crythstboost$parallelTick(CallbackInfo ci) {
        final BoostConfig config = BoostConfig.get();
        if (!config.clientParticleOptimizations || !config.clientParticleParallelTick) {
            return;
        }
        final int size = particles.size();
        if (size < config.clientParticleParallelThreshold) {
            return;
        }
        ci.cancel();

        final Particle[] snapshot = crythstboost$takeSnapshot(size);
        final int threads = Math.min(crythstboost$threadCount(), size);
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        if (threads <= 1) {
            for (int index = 0; index < size; index++) {
                if (!ClientParticleTickCulling.shouldTick(snapshot[index])) {
                    continue;
                }
                try {
                    snapshot[index].tick();
                } catch (Throwable error) {
                    failure.compareAndSet(null, error);
                }
            }
        } else {
            final int chunk = (size + threads - 1) / threads;
            final CountDownLatch latch = new CountDownLatch(threads);
            for (int thread = 0; thread < threads; thread++) {
                final int start = thread * chunk;
                final int end = Math.min(size, start + chunk);
                if (start >= end) {
                    latch.countDown();
                    continue;
                }
                try {
                    crythstboost$executor().execute(() -> {
                        try {
                            for (int index = start; index < end; index++) {
                                if (!ClientParticleTickCulling.shouldTick(snapshot[index])) {
                                    continue;
                                }
                                try {
                                    snapshot[index].tick();
                                } catch (Throwable error) {
                                    failure.compareAndSet(null, error);
                                }
                            }
                        } finally {
                            latch.countDown();
                        }
                    });
                } catch (Throwable error) {
                    latch.countDown();
                    failure.compareAndSet(null, error);
                }
            }
            try {
                latch.await();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }

        if (failure.get() != null && !crythstboost$loggedFailure) {
            crythstboost$loggedFailure = true;
            CrythstBoost.LOGGER.error("Parallel particle tick failed; a particle skipped its tick",
                    failure.get());
        }

        final Iterator<Particle> iterator = particles.iterator();
        while (iterator.hasNext()) {
            final Particle particle = iterator.next();
            if (!particle.isAlive()) {
                particle.getParticleLimit().ifPresent(limit ->
                        ((ParticleEngineCountAccessor) engine)
                                .crythstboost$updateCount(limit, -1));
                iterator.remove();
            }
        }
    }

    @Unique
    private Particle[] crythstboost$takeSnapshot(int size) {
        Particle[] snapshot = crythstboost$snapshot;
        if (snapshot.length < size) {
            snapshot = new Particle[size + (size >> 1) + 1];
            crythstboost$snapshot = snapshot;
        }
        final int previous = crythstboost$snapshotSize;
        particles.toArray(snapshot);
        if (previous > size) {
            Arrays.fill(snapshot, size, previous, null);
        }
        crythstboost$snapshotSize = size;
        return snapshot;
    }

    @Unique
    private static ExecutorService crythstboost$executor() {
        ExecutorService executor = crythstboost$executor;
        if (executor == null) {
            final int threads = crythstboost$threadCount();
            executor = Executors.newFixedThreadPool(threads, runnable -> {
                final Thread thread = new Thread(runnable, "crythst-particle-tick");
                thread.setDaemon(true);
                return thread;
            });
            crythstboost$executor = executor;
        }
        return executor;
    }

    @Unique
    private static int crythstboost$threadCount() {
        return Math.max(1, Math.min(CRYTHSTBOOST_MAX_THREADS,
                Runtime.getRuntime().availableProcessors() / 2));
    }
}
