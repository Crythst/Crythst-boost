package io.mikaple.crythst.boost.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.util.ARGB;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Caches the flattened, ordered quad list of a block model part.
 *
 * <p>Baked block models (entity-held blocks, block display entities, and block
 * entities that route through {@code BlockModelFeatureRenderer}) reuse the same
 * {@code BlockStateModelPart} instance across many instances. Rebuilding the
 * direction/null quad loops for every instance is avoidable work; the quad
 * objects themselves are immutable and shared. Terrain chunk block models do
 * not go through this path.</p>
 */
public final class ClientBlockModelQuadCache {
    private static final Direction[] DIRECTIONS = Direction.values();
    /**
     * Identity keys avoid calling a possibly content-based {@code hashCode} for
     * every instance every frame. The map is bounded because baked parts are
     * normally long-lived; a resource reload replaces them and the size cap
     * keeps a stale generation from growing without limit.
     */
    private static final int MAX_CACHE_ENTRIES = 8192;
    private static final Map<BlockStateModelPart, BakedQuad[]> CACHE =
            new IdentityHashMap<>();

    private ClientBlockModelQuadCache() {
    }

    public static void putPart(BlockStateModelPart part, PoseStack.Pose pose,
                               QuadInstance instance, int baseTintColor,
                               int[] tintLayers, VertexConsumer buffer) {
        BakedQuad[] quads = CACHE.get(part);
        if (quads == null) {
            List<BakedQuad> flattened = new ArrayList<>();
            for (Direction direction : DIRECTIONS) {
                flattened.addAll(part.getQuads(direction));
            }
            flattened.addAll(part.getQuads(null));
            quads = flattened.toArray(new BakedQuad[0]);
            if (CACHE.size() >= MAX_CACHE_ENTRIES) {
                CACHE.clear();
            }
            CACHE.put(part, quads);
        }

        for (BakedQuad quad : quads) {
            int tintIndex = quad.materialInfo().tintIndex();
            boolean useTintLayer = tintIndex != -1 && tintIndex < tintLayers.length;
            instance.setColor(useTintLayer
                    ? ARGB.multiply(baseTintColor, tintLayers[tintIndex])
                    : baseTintColor);
            ClientModelGpuTransform.captureBlockQuad(buffer, pose, quad, instance);
        }
    }
}
