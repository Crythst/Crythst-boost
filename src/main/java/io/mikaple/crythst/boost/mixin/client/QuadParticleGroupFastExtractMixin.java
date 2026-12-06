package io.mikaple.crythst.boost.mixin.client;

import io.mikaple.crythst.boost.BoostConfig;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.QuadParticleGroup;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.util.Collections;
import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.Queue;

/**
 * Iterates the particle queue through a reusable array snapshot while
 * extracting particles.
 *
 * <p>{@code QuadParticleGroup.extractRenderState} iterates the group's
 * {@link java.util.ArrayDeque} with its iterator, whose per-element
 * {@code nonNullElementAt} dominates extraction in very large particle scenes.
 * Copying the queue with {@code toArray} is a single {@code arraycopy}; the
 * following plain array walk is much cheaper. Extraction is read-only and runs
 * on the render thread, so one scratch array is safe.</p>
 */
@Mixin(QuadParticleGroup.class)
public abstract class QuadParticleGroupFastExtractMixin {
    @Unique
    private static Particle[] crythstboost$snapshot = new Particle[0];
    @Unique
    private static int crythstboost$snapshotSize;

    @Redirect(method = "extractRenderState", at = @At(value = "INVOKE",
            target = "Ljava/util/Queue;iterator()Ljava/util/Iterator;"))
    private static Iterator<Particle> crythstboost$fastIterator(Queue<Particle> queue) {
        if (!BoostConfig.get().clientParticleOptimizations) {
            return queue.iterator();
        }
        final int size = queue.size();
        if (size == 0) {
            return Collections.emptyIterator();
        }
        Particle[] snapshot = crythstboost$snapshot;
        if (snapshot.length < size) {
            snapshot = new Particle[size + (size >> 1) + 1];
            crythstboost$snapshot = snapshot;
        }
        final int previous = crythstboost$snapshotSize;
        queue.toArray(snapshot);
        if (previous > size) {
            java.util.Arrays.fill(snapshot, size, previous, null);
        }
        crythstboost$snapshotSize = size;
        return new SnapshotIterator(snapshot, size);
    }

    private static final class SnapshotIterator implements Iterator<Particle> {
        private final Particle[] snapshot;
        private final int size;
        private int cursor;

        private SnapshotIterator(Particle[] snapshot, int size) {
            this.snapshot = snapshot;
            this.size = size;
        }

        @Override
        public boolean hasNext() {
            return cursor < size;
        }

        @Override
        public Particle next() {
            if (cursor >= size) {
                throw new NoSuchElementException();
            }
            return snapshot[cursor++];
        }
    }
}
