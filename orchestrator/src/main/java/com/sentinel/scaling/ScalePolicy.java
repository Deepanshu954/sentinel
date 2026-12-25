package com.sentinel.scaling;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * Decides how many replicas to run for a predicted request rate.
 * <p>
 * Guards against thrashing: a cooldown after every change, a gap between the scale-out and
 * scale-in thresholds, a delay before scaling in, a maximum step, and replica limits.
 */
public class ScalePolicy {
    private static final Logger logger = LoggerFactory.getLogger(ScalePolicy.class);

    /** All limits of the policy. Rates are requests per second. */
    public record Limits(
            int minReplicas,
            int maxReplicas,
            int maxStepSize,
            Duration cooldown,
            Duration scaleInDelay,
            double scaleOutRate,
            double scaleInRate
    ) {
        public Limits {
            if (minReplicas < 1 || maxReplicas < minReplicas) {
                throw new IllegalArgumentException("Need 1 <= minReplicas <= maxReplicas");
            }
            if (maxStepSize < 1) {
                throw new IllegalArgumentException("maxStepSize must be at least 1");
            }
            if (scaleInRate >= scaleOutRate) {
                throw new IllegalArgumentException("scaleInRate must be below scaleOutRate");
            }
        }
    }

    public record ScaleDecision(
            String action, // SCALE_OUT | SCALE_IN | HOLD | COOLDOWN
            int currentReplicas,
            int targetReplicas,
            String reason
    ) {}

    private final Limits limits;
    private final Clock clock;

    private int currentReplicas;
    private Instant lastChange = Instant.MIN;
    /** When the rate first fell below the scale-in threshold, or null while it is above. */
    private Instant quietSince;

    public ScalePolicy(Limits limits, Clock clock) {
        this.limits = limits;
        this.clock = clock;
        this.currentReplicas = limits.minReplicas();
    }

    public synchronized ScaleDecision evaluate(double predictedRate) {
        Instant now = clock.instant();

        // Tracked before the cooldown check, so a busy moment always restarts the scale-in delay.
        if (predictedRate >= limits.scaleInRate()) {
            quietSince = null;
        } else if (quietSince == null) {
            quietSince = now;
        }

        if (now.isBefore(cooldownEnd())) {
            long remaining = Duration.between(now, cooldownEnd()).toSeconds();
            return stay("COOLDOWN", String.format("cooldown_active (%ds remaining)", remaining));
        }
        if (predictedRate > limits.scaleOutRate()) {
            return scaleOut(predictedRate);
        }
        if (quietSince != null && currentReplicas > limits.minReplicas()) {
            return scaleIn(predictedRate, Duration.between(quietSince, now));
        }
        return stay("HOLD", "within_thresholds");
    }

    /** Call after a change was carried out. Starts the cooldown. */
    public synchronized void recordScaleAction(int newReplicaCount) {
        currentReplicas = newReplicaCount;
        lastChange = clock.instant();
        quietSince = null;
    }

    /** Takes over the replica count that is really running, for example after a restart. */
    public synchronized void updateCurrentReplicas(int count) {
        currentReplicas = count;
    }

    public synchronized int getCurrentReplicas() {
        return currentReplicas;
    }

    private ScaleDecision scaleOut(double predictedRate) {
        if (currentReplicas >= limits.maxReplicas()) {
            return stay("HOLD", String.format("at_max_replicas (%d)", limits.maxReplicas()));
        }

        // One replica is expected to serve up to the scale-out rate.
        double needed = Math.ceil(predictedRate / limits.scaleOutRate());
        if (needed <= currentReplicas) {
            return stay("HOLD", "enough_replicas");
        }

        int target = (int) Math.min(needed, Math.min(currentReplicas + limits.maxStepSize(), limits.maxReplicas()));
        logger.info("SCALE_OUT: rate={}, {} -> {} replicas", predictedRate, currentReplicas, target);
        return new ScaleDecision("SCALE_OUT", currentReplicas, target,
                String.format("predicted_rate=%.0f > threshold=%.0f", predictedRate, limits.scaleOutRate()));
    }

    private ScaleDecision scaleIn(double predictedRate, Duration quietFor) {
        Duration remaining = limits.scaleInDelay().minus(quietFor);
        if (remaining.isPositive()) {
            return stay("HOLD", String.format("scale_in_pending (%ds remaining)", remaining.toSeconds()));
        }

        int target = Math.max(currentReplicas - limits.maxStepSize(), limits.minReplicas());
        logger.info("SCALE_IN: rate={} for {}s, {} -> {} replicas",
                predictedRate, quietFor.toSeconds(), currentReplicas, target);
        return new ScaleDecision("SCALE_IN", currentReplicas, target,
                String.format("predicted_rate=%.0f < threshold=%.0f for %ds",
                        predictedRate, limits.scaleInRate(), quietFor.toSeconds()));
    }

    private ScaleDecision stay(String action, String reason) {
        return new ScaleDecision(action, currentReplicas, currentReplicas, reason);
    }

    private Instant cooldownEnd() {
        return lastChange.equals(Instant.MIN) ? Instant.MIN : lastChange.plus(limits.cooldown());
    }
}
