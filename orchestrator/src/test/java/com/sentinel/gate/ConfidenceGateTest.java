package com.sentinel.gate;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ConfidenceGateTest {

    private final ConfidenceGate gate = new ConfidenceGate(0.75);

    @ParameterizedTest
    @CsvSource({
            "0.80,  DISPATCH, confidence_met",
            "0.75,  DISPATCH, confidence_met",
            "0.749, HOLD,     below_threshold",
            "0.00,  HOLD,     below_threshold",
    })
    void dispatchesFromTheThresholdUpwards(double confidence, String action, String reason) {
        ConfidenceGate.GateDecision decision = gate.evaluate(confidence);

        assertEquals(action, decision.action());
        assertEquals(reason, decision.reason());
    }

    @Test
    void thresholdCanBeChangedAtRuntime() {
        gate.setThreshold(0.50);

        assertEquals("DISPATCH", gate.evaluate(0.60).action());
    }

    @ParameterizedTest
    @ValueSource(doubles = {-0.1, 1.1, Double.NaN})
    void rejectsImpossibleThresholds(double threshold) {
        assertThrows(IllegalArgumentException.class, () -> gate.setThreshold(threshold));
        assertEquals(0.75, gate.getThreshold());
    }
}
