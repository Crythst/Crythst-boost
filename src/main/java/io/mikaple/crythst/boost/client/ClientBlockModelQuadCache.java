package io.mikaple.crythst.boost.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Caches the flattened, ordered quad list of a block model part.
 *
 * <p>Baked block models (entity-held blocks, block display entities, and block
 * entities that route through {@code BlockModelFeatureRenderer}) reuse the same
 * {@code BlockStateModelPart} instance across many instances. Rebuilding the
 * direction/null quad loops for every instance is avoidable work; the quad
 * objects themselves are immutable and shared. Terrain chunk block models do
 * not go through this path.</p>
 *
 * <p>Weak keys let a resource reload or world change release old baked parts
 * instead of pinning them until an arbitrary entry cap is reached. Vanilla
 * parts use identity equality, so the weak-map lookup stays cheap.</p>
 */
public final class ClientBlockModelQuadCache {
    private static final Direction[] DIRECTIONS = Direction.values();
    private static final Map<BlockStateModelPart, BakedQuad[]> CACHE = new WeakHashMap<>();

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
            CACHE.put(part, quads);
        }
        ClientModelGpuTransform.captureBlockPart(buffer, pose, quads, instance,
                baseTintColor, tintLayers);
    }
}
