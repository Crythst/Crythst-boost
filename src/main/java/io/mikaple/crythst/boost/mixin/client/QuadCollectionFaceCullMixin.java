package io.mikaple.crythst.boost.mixin.client;

import io.mikaple.crythst.boost.BoostConfig;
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
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Removes coincident opposite faces from baked block models.
 *
 * <p>Some modded blocks/models are built by stacking many cube elements and do
 * not cull the faces between adjacent cubes. Every internal face is then still
 * tessellated by the chunk mesher and every block-model feature renderer, which
 * multiplies vertex and overdraw cost. A face is interior when another quad
 * occupies exactly the same four positions with the opposite facing, so culling
 * those pairs removes geometry that can never be seen.</p>
 *
 * <p>Crucially, the original {@code unculled}/{@code direction} classification
 * must be preserved: a face without a JSON {@code cullface} is returned by
 * {@code getQuads(null)} and is always drawn, while faces with a cullface are
 * face-culled against neighbours. Re-bucketing by the quad's geometric
 * direction would move unculled faces (e.g. scaffolding's top-slab underside)
 * into the neighbour-culled path and make them disappear. This mixin therefore
 * only filters the existing lists.</p>
 */
@Mixin(QuadCollection.class)
public abstract class QuadCollectionFaceCullMixin {
    @Shadow
    @Final
    private List<BakedQuad> all;
    @Shadow
    @Final
    private List<BakedQuad> unculled;
    @Shadow
    @Final
    private List<BakedQuad> north;
    @Shadow
    @Final
    private List<BakedQuad> south;
    @Shadow
    @Final
    private List<BakedQuad> east;
    @Shadow
    @Final
    private List<BakedQuad> west;
    @Shadow
    @Final
    private List<BakedQuad> up;
    @Shadow
    @Final
    private List<BakedQuad> down;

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
        final Set<BakedQuad> removed = crythstboost$interiorQuads();
        final List<BakedQuad>[] byDirection = new List[8];
        byDirection[0] = filter(down, removed);
        byDirection[1] = filter(up, removed);
        byDirection[2] = filter(north, removed);
        byDirection[3] = filter(south, removed);
        byDirection[4] = filter(west, removed);
        byDirection[5] = filter(east, removed);
        byDirection[6] = filter(unculled, removed);
        byDirection[7] = filter(all, removed);
        return byDirection;
    }

    private static List<BakedQuad> filter(List<BakedQuad> source, Set<BakedQuad> removed) {
        if (removed.isEmpty() || source.isEmpty()) {
            return source;
        }
        List<BakedQuad> kept = null;
        for (int i = 0; i < source.size(); i++) {
            final BakedQuad quad = source.get(i);
            if (removed.contains(quad)) {
                if (kept == null) {
                    kept = new ArrayList<>(source.size());
                    kept.addAll(source.subList(0, i));
                }
            } else if (kept != null) {
                kept.add(quad);
            }
        }
        return kept == null ? source : kept;
    }

    /**
     * Finds quads that have a coincident partner with the opposite facing.
     */
    @Unique
    private Set<BakedQuad> crythstboost$interiorQuads() {
        final int size = all.size();
        if (size < 2) {
            return Collections.emptySet();
        }
        // Only faces with a JSON cullface are moved to a directional list.
        // Unculled faces (chain links, pane planes, scaffolding's slab
        // underside) are always drawn; two coincident opposite unculled faces
        // are an intentional double-sided plane, not a hidden interior face.
        final Set<BakedQuad> directional = Collections.newSetFromMap(new IdentityHashMap<>());
        crythstboost$addAll(directional, down);
        crythstboost$addAll(directional, up);
        crythstboost$addAll(directional, north);
        crythstboost$addAll(directional, south);
        crythstboost$addAll(directional, west);
        crythstboost$addAll(directional, east);

        final Map<FaceKey, EnumMap<Direction, List<BakedQuad>>> buckets = new HashMap<>();
        for (BakedQuad quad : all) {
            if (!directional.contains(quad)) {
                continue;
            }
            final Direction direction = quad.direction();
            if (direction == null) {
                continue;
            }
            final FaceKey key = FaceKey.of(quad);
            if (key == null) {
                continue;
            }
            buckets.computeIfAbsent(key, ignored -> new EnumMap<>(Direction.class))
                    .computeIfAbsent(direction, ignored -> new ArrayList<>(2))
                    .add(quad);
        }

        Set<BakedQuad> removed = null;
        for (EnumMap<Direction, List<BakedQuad>> bucket : buckets.values()) {
            for (Direction direction : Direction.values()) {
                final List<BakedQuad> forward = bucket.get(direction);
                final List<BakedQuad> backward = bucket.get(direction.getOpposite());
                if (forward == null || backward == null) {
                    continue;
                }
                if (removed == null) {
                    removed = Collections.newSetFromMap(new IdentityHashMap<>());
                }
                removed.addAll(forward);
                removed.addAll(backward);
            }
        }
        return removed == null ? Collections.emptySet() : removed;
    }

    @Unique
    private static void crythstboost$addAll(Set<BakedQuad> target, List<BakedQuad> source) {
        if (source != null && !source.isEmpty()) {
            target.addAll(source);
        }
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
