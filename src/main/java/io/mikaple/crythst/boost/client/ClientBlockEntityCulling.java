package io.mikaple.crythst.boost.client;

import io.mikaple.crythst.boost.BoostConfig;
import it.unimi.dsi.fastutil.objects.Reference2ReferenceOpenHashMap;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

/**
 * Client-only block entity visibility decisions.
 *
 * <p>Vanilla already culls block entities by section visibility and by each
 * renderer's {@code getViewDistance()}. This helper adds two cheap checks that
 * run before a render state is extracted:</p>
 *
 * <ul>
 *   <li>a configurable hard distance cap (normal and optionally global block
 *       entities);</li>
 *   <li>a conservative frustum test for normal block entities.</li>
 * </ul>
 *
 * <p>Global block entities such as beacon beams are deliberately excluded from
 * the frustum test and are untouched unless the separate global distance cap is
 * enabled, because their render bounds can extend far outside their block
 * position.</p>
 */
public final class ClientBlockEntityCulling {
    /** Geometry margin in blocks for the per-entity frustum test. */
    private static final double FRUSTUM_MARGIN = 2.0;

    /**
     * Whether a block state has any static block-model quads. Block entities
     * whose block has no static model (chests, shulker boxes, beds, banners…)
     * are rendered entirely by their block entity renderer, so distance-culling
     * the renderer would make the whole block disappear. Cache by state.
     */
    private static final Reference2ReferenceOpenHashMap<BlockState, Boolean> STATIC_MODELS =
            new Reference2ReferenceOpenHashMap<>();

    private ClientBlockEntityCulling() {
    }

    /** Drops the static-model cache after a resource reload. */
    public static void clear() {
        STATIC_MODELS.clear();
    }

    private static boolean hasStaticModel(BlockState state) {
        Boolean cached = STATIC_MODELS.get(state);
        if (cached != null) {
            return cached;
        }
        boolean renderable = true;
        try {
            BlockStateModel model = Minecraft.getInstance().getModelManager()
                    .getBlockStateModelSet().get(state);
            List<BlockStateModelPart> parts = new ArrayList<>();
            model.collectParts(RandomSource.create(42L), parts);
            renderable = false;
            outer:
            for (BlockStateModelPart part : parts) {
                if (!part.getQuads(null).isEmpty()) {
                    renderable = true;
                    break;
                }
                for (Direction direction : Direction.values()) {
                    if (!part.getQuads(direction).isEmpty()) {
                        renderable = true;
                        break outer;
                    }
                }
            }
        } catch (Throwable ignored) {
            // Fail open: never hide a block entity because the model probe failed.
            renderable = true;
        }
        STATIC_MODELS.put(state, renderable);
        return renderable;
    }

    public static boolean shouldCull(BlockEntity blockEntity, Vec3 cameraPos,
                                     boolean globallyRendered) {
        BoostConfig config = BoostConfig.get();
        if (!config.clientBlockEntityCulling) {
            return false;
        }

        int maxDistance = globallyRendered
                ? config.clientGlobalBlockEntityMaxDistance
                : config.clientBlockEntityMaxDistance;
        if (!globallyRendered && config.clientSignMaxDistance > 0
                && blockEntity instanceof SignBlockEntity) {
            maxDistance = maxDistance > 0
                    ? Math.min(maxDistance, config.clientSignMaxDistance)
                    : config.clientSignMaxDistance;
        }
        if (maxDistance > 0 && cameraPos != null
                && (globallyRendered
                || hasStaticModel(blockEntity.getBlockState()))) {
            double dx = blockEntity.getBlockPos().getX() + 0.5 - cameraPos.x;
            double dy = blockEntity.getBlockPos().getY() + 0.5 - cameraPos.y;
            double dz = blockEntity.getBlockPos().getZ() + 0.5 - cameraPos.z;
            double maxDistanceSqr = (double) maxDistance * maxDistance;
            if (dx * dx + dy * dy + dz * dz >= maxDistanceSqr) {
                return true;
            }
        }

        if (!globallyRendered && config.clientBlockEntityFrustumCulling) {
            Camera camera = Minecraft.getInstance().gameRenderer.mainCamera();
            Frustum frustum = camera.getCullFrustum();
            if (frustum != null) {
                AABB bounds = new AABB(blockEntity.getBlockPos()).inflate(FRUSTUM_MARGIN);
                if (!frustum.isVisible(bounds)) {
                    return true;
                }
            }
        }

        return false;
    }

    /**
     * Whether a client block entity ticker should run. Vanilla ticks every
     * loaded block entity in range of the client chunk cache; the optional
     * distance cap avoids animation work for far-away block entities.
     */
    public static boolean shouldTick(Level level, BlockPos pos, String type) {
        BoostConfig config = BoostConfig.get();
        if (!config.clientBlockEntityCulling || config.clientBlockEntityTickDistance <= 0
                || !level.isClientSide()) {
            return true;
        }
        if ("minecraft:beacon".equals(type) || "minecraft:conduit".equals(type)
                || "minecraft:end_gateway".equals(type)) {
            return true;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level != level || minecraft.player == null) {
            return true;
        }
        Vec3 cameraPos = minecraft.gameRenderer.mainCamera().position();
        double dx = pos.getX() + 0.5 - cameraPos.x;
        double dy = pos.getY() + 0.5 - cameraPos.y;
        double dz = pos.getZ() + 0.5 - cameraPos.z;
        double maxDistance = config.clientBlockEntityTickDistance;
        return dx * dx + dy * dy + dz * dz < maxDistance * maxDistance;
    }
}
