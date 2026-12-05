package io.mikaple.crythst.boost;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

/**
 * Headless auto-test entry: run with {@code -Dcrythstboost.autoTest=true}
 * (or {@code ./gradlew runServer -PautoTest=true}). Results are logged as
 * {@code CRYTHST_BOOST_AUTOTEST PASSED|FAILED} and the server stops.
 */
public final class BoostAutoTest {
    private BoostAutoTest() {
    }

    public static void onServerStarted(MinecraftServer server) {
        if (!Boolean.getBoolean("crythstboost.autoTest")) {
            return;
        }
        boolean passed = false;
        try {
            WireRandomTest.Result wire = WireRandomTest.run(1000);
            CrythstBoost.LOGGER.info("AUTOTEST wire: {}", wire.message());
            if (!wire.passed()) {
                CrythstBoost.LOGGER.error("AUTOTEST wire FAILED: {}", wire.message());
            }

            boolean worldPassed = true;
            if (BoostConfig.get().nativeWireGraph || BoostConfig.get().nativeWireNetwork) {
                ServerLevel level = server.overworld();
                WireWorldRandomTest.Result world = WireWorldRandomTest.run(level, 100);
                CrythstBoost.LOGGER.info("AUTOTEST world: {}", world.message());
                if (!world.passed()) {
                    CrythstBoost.LOGGER.error("AUTOTEST world FAILED: {}", world.message());
                }
                worldPassed = world.passed();
            } else {
                CrythstBoost.LOGGER.info("AUTOTEST world: skipped (experimental evaluator disabled)");
            }
            passed = wire.passed() && worldPassed;
        } catch (Throwable t) {
            CrythstBoost.LOGGER.error("AUTOTEST crashed", t);
        } finally {
            CrythstBoost.LOGGER.info("CRYTHST_BOOST_AUTOTEST {}", passed ? "PASSED" : "FAILED");
            server.halt(false);
        }
    }
}
