package io.mikaple.crythst.boost;

import net.fabricmc.api.ClientModInitializer;

/** Client-only entrypoint for rendering-side optimisations. */
public final class CrythstBoostClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        BoostConfig config = BoostConfig.get();
        CrythstBoost.LOGGER.info(
                "Crythst Boost client culling: blockEntities={}, maxDistance={}, "
                        + "frustum={}, stateCache={}, typeBatching={}, "
                        + "globalMaxDistance={}, beTickDistance={}, "
                        + "entityCulling={}, entityTickDistance={}",
                config.clientBlockEntityCulling,
                config.clientBlockEntityMaxDistance,
                config.clientBlockEntityFrustumCulling,
                config.clientBlockEntityStateCache,
                config.clientBlockEntityTypeBatching,
                config.clientGlobalBlockEntityMaxDistance,
                config.clientBlockEntityTickDistance,
                config.clientEntityCulling,
                config.clientEntityTickDistance);
    }
}
