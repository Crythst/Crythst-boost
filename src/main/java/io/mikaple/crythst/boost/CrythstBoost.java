package io.mikaple.crythst.boost;

import io.mikaple.crythst.boost.nativebridge.NativeBridge;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Fabric entrypoint for Crythst Boost.
 *
 * <p>The native engine is installed per {@code ServerLevel}; if the native
 * library is unavailable the vanilla neighbour updater is left untouched.
 * Client-only mixins add optional block entity culling.</p>
 */
public final class CrythstBoost implements ModInitializer {
    public static final String MOD_ID = "crythst_boost";
    public static final String VERSION = "0.1.0";
    public static final Logger LOGGER = LoggerFactory.getLogger("CrythstBoost");

    @Override
    public void onInitialize() {
        BoostConfig.reload();
        if (NativeBridge.AVAILABLE) {
            LOGGER.info("Crythst Boost initialising with native block-update engine");
        } else {
            LOGGER.warn("Crythst Boost native library unavailable; using vanilla neighbour updates: {}",
                    NativeBridge.LOAD_ERROR);
        }

        ServerChunkEvents.CHUNK_UNLOAD.register(BoostServer::onChunkUnload);
        ServerLifecycleEvents.SERVER_STARTED.register(BoostServer::ensureInstalled);
        ServerLifecycleEvents.SERVER_STARTED.register(BoostAutoTest::onServerStarted);
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> BoostServer.shutdown());
        ServerTickEvents.END_SERVER_TICK.register(server -> StressTest.tick());
        CrythstBoostCommand.register();
    }
}
