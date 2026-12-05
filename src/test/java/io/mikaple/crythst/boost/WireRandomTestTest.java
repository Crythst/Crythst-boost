package io.mikaple.crythst.boost;

import io.mikaple.crythst.boost.nativebridge.NativeBridge;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

class WireRandomTestTest {
    @Test
    void nativeWireOrderAndSolverMatchRandomReferences() {
        assertTrue(NativeBridge.AVAILABLE,
                "native library unavailable: " + NativeBridge.LOAD_ERROR);
        WireRandomTest.Result result = WireRandomTest.run(200);
        assertTrue(result.passed(), result.message());
    }
}
