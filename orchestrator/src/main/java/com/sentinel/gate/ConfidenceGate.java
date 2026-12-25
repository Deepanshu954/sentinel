package com.sentinel.gate;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Lets a prediction through only if the model is sure enough of it.
 * <p>
 * It does not look at the predicted rate. Low rates must reach {@code ScalePolicy},
 * because they are the reason to remove replicas.
 */
@Component
public class ConfidenceGate {

    private volatile double threshold;

    public ConfidenceGate(@Value("${sentinel.confidence.threshold:0.75}") double threshold) {
        setThreshold(threshold);
    }

    public GateDecision evaluate(double confidence) {
        if (confidence >= threshold) {
            return new GateDecision("DISPATCH", "confidence_met", confidence);
        }
        return new GateDecision("HOLD", "below_threshold", confidence);
    }

    public double getThreshold() {
        return threshold;
    }

    public final void setThreshold(double threshold) {
        if (!(threshold >= 0 && threshold <= 1)) {
            throw new IllegalArgumentException("Confidence threshold must be between 0 and 1, got " + threshold);
        }
        this.threshold = threshold;
    }

    public record GateDecision(String action, String reason, double confidence) {}
}
