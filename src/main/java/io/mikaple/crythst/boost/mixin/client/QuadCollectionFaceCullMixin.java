package io.mikaple.crythst.boost.mixin.client;

import io.mikaple.crythst.boost.BoostConfig;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.geometry.QuadCollection;
import net.minecraft.core.Direction;
import org.joml.Vector3fc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Removes coincident opposite faces from baked block models.
 *
 * <p>Some modded blocks/models are built by stacking many cube elements and do
 * not cull the faces between adjacent cubes. Every internal face is then still
 * tessellated by the chunk mesher and every block-model feature renderer, which
 * multiplies vertex and overdraw cost. A face is interior when another quad
 * occupies exactly the same four positions with the opposite cull direction, so
 * culling those pairs removes geometry that can never be seen without changing
 * the outside surface.</p>
 *
 * <p>The result is computed once per {@link QuadCollection} (the shared baked
 * representation behind {@link BlockStateModelPart}) and cached, so it also
 * benefits terrain chunk meshing, which calls {@code getQuads(dir)} on worker
 * threads. Unculled quads and quads whose direction is unknown are left alone.</p>
 */
@Mixin(QuadCollection.class)
public abstract class QuadCollectionFaceCullMixin {
    @Shadow
    @Final
    private List<BakedQuad> all;

    @Unique
    private volatile List<BakedQuad>[] crythstboost$faceCullByDirection;

    @Inject(method = "getAll", at = @At("HEAD"), cancellable = true)
    private void crythstboost$culledGetAll(CallbackInfoReturnable<List<BakedQuad>> cir) {
        if (!BoostConfig.get().clientBlockModelFaceCull) {
            return;
        }
        cir.setReturnValue(crythstboost$faceCull()[7]);
    }

    @Inject(method = "getQuads", at = @At("HEAD"), cancellable = true)
    private void crythstboost$culledGetQuads(Direction direction,
                                             CallbackInfoReturnable<List<BakedQuad>> cir) {
        if (!BoostConfig.get().clientBlockModelFaceCull) {
            return;
        }
        final List<BakedQuad>[] byDirection = crythstboost$faceCull();
        cir.setReturnValue(byDirection[direction == null ? 6 : direction.ordinal()]);
    }

    /**
     * Returns {@code [down, up, north, south, west, east, unculled, all]}.
     *
     * <p>The collection is read by chunk-meshing worker threads, so the result
     * is published through a volatile field with double-checked locking; the
     * lists are only read after publication.</p>
     */
    @SuppressWarnings("unchecked")
    @Unique
    private List<BakedQuad>[] crythstboost$faceCull() {
        List<BakedQuad>[] ready = crythstboost$faceCullByDirection;
        if (ready != null) {
            return ready;
        }
        synchronized (this) {
            ready = crythstboost$faceCullByDirection;
            if (ready != null) {
                return ready;
            }
            ready = crythstboost$buildFaceCull();
            crythstboost$faceCullByDirection = ready;
            return ready;
        }
    }

    @SuppressWarnings("unchecked")
    @Unique
    private List<BakedQuad>[] crythstboost$buildFaceCull() {
        final List<BakedQuad> source = this.all;
        final int size = source.size();
        final List<BakedQuad>[] byDirection = new List[8];
        for (int i = 0; i < 8; i++) {
            byDirection[i] = new ArrayList<>();
        }
        if (size < 2) {
            for (BakedQuad quad : source) {
                final Direction direction = quad.direction();
                byDirection[direction == null ? 6 : direction.ordinal()].add(quad);
            }
            byDirection[7].addAll(source);
            return byDirection;
        }

        final boolean[] remove = new boolean[size];
        final Map<FaceKey, EnumMap<Direction, IntArrayList>> buckets = new HashMap<>();
        for (int index = 0; index < size; index++) {
            final BakedQuad quad = source.get(index);
            final Direction direction = quad.direction();
            if (direction == null) {
                continue;
            }
            final FaceKey key = FaceKey.of(quad);
            if (key == null) {
                continue;
            }
            buckets.computeIfAbsent(key, ignored -> new EnumMap<>(Direction.class))
                    .computeIfAbsent(direction, ignored -> new IntArrayList())
                    .add(index);
        }

        for (EnumMap<Direction, IntArrayList> bucket : buckets.values()) {
            for (Direction direction : Direction.values()) {
                final IntArrayList forward = bucket.get(direction);
                final IntArrayList backward = bucket.get(direction.getOpposite());
                if (forward == null || backward == null) {
                    continue;
                }
                for (int i = 0; i < forward.size(); i++) {
                    remove[forward.getInt(i)] = true;
                }
                for (int i = 0; i < backward.size(); i++) {
                    remove[backward.getInt(i)] = true;
                }
            }
        }

        final List<BakedQuad> kept = new ArrayList<>(size);
        for (int index = 0; index < size; index++) {
            if (remove[index]) {
                continue;
            }
            final BakedQuad quad = source.get(index);
            kept.add(quad);
            final Direction direction = quad.direction();
            byDirection[direction == null ? 6 : direction.ordinal()].add(quad);
        }
        byDirection[7].addAll(kept);
        return byDirection;
    }

    /** Four quantized quad positions, sorted so winding is ignored. */
    private record FaceKey(long a, long b, long c, long d) {
        private static final long INVALID = Long.MIN_VALUE;

        static FaceKey of(BakedQuad quad) {
            final long[] packed = new long[4];
            for (int index = 0; index < 4; index++) {
                final Vector3fc position = quad.position(index);
                final long value = pack(position.x(), position.y(), position.z());
                if (value == INVALID) {
                    return null;
                }
                packed[index] = value;
            }
            Arrays.sort(packed);
            return new FaceKey(packed[0], packed[1], packed[2], packed[3]);
        }

        private static long pack(float x, float y, float z) {
            // Block-model coordinates are block-local (0..1) and can contain
            // very thin elements (scaffolding's top slab is 0.01/16 thick), so
            // quantize finely enough that opposite faces of a thin slab do not
            // collapse onto the same key.
            final long qx = Math.round(x * 32768.0);
            final long qy = Math.round(y * 32768.0);
            final long qz = Math.round(z * 32768.0);
            if (qx < -(1L << 20) || qx >= (1L << 20)
                    || qy < -(1L << 20) || qy >= (1L << 20)
                    || qz < -(1L << 20) || qz >= (1L << 20)) {
                return INVALID;
            }
            return ((qx & 0x1FFFFF) << 42) | ((qy & 0x1FFFFF) << 21) | (qz & 0x1FFFFF);
        }
    }
}
