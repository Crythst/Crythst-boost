package io.mikaple.crythst.boost.client;

import io.mikaple.crythst.boost.BoostConfig;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.EntityTypes;

/**
 * Additional client-side name-tag culling on top of vanilla's name display
 * rules.
 *
 * <p>Distant name tags still go through text layout and submission even when
 * they are barely readable. {@link EntityRenderState#distanceToCameraSq} is
 * already computed during extraction, so this check adds no extra distance
 * calculation. Players are never culled, and states without an entity type are
 * left to vanilla.</p>
 */
public final class ClientTextCulling {
    private ClientTextCulling() {
    }

    public static boolean shouldCullNameTag(EntityRenderState state) {
        BoostConfig config = BoostConfig.get();
        int maxDistance = config.clientNameTagMaxDistance;
        if (maxDistance <= 0 || state == null || state.entityType == null
                || state.entityType == EntityTypes.PLAYER) {
            return false;
        }
        return state.distanceToCameraSq >= (double) maxDistance * maxDistance;
    }
}
