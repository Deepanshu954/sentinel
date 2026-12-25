package com.sentinel.scaling;

import com.sentinel.scaling.ScalePolicy.Limits;
import com.sentinel.scaling.ScalePolicy.ScaleDecision;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ScalePolicyTest {

    private static final double BUSY = 2_000;
    private static final double NORMAL = 300;
    private static final double QUIET = 5;

    private final MovableClock clock = new MovableClock();
    private final ScalePolicy policy = new ScalePolicy(limits(500, 200), clock);

    private static Limits limits(double scaleOutRate, double scaleInRate) {
        return new Limits(1, 6, 2, Duration.ofSeconds(60), Duration.ofSeconds(120), scaleOutRate, scaleInRate);
    }

    @Test
    void holdsBetweenTheThresholds() {
        assertDecision("HOLD", 1, policy.evaluate(NORMAL));
    }

    @Test
    void scalesOutByAtMostOneStep() {
        // 2,000 requests a second need four replicas, but one step adds only two.
        assertDecision("SCALE_OUT", 3, policy.evaluate(BUSY));
    }

    @Test
    void neverExceedsTheMaximum() {
        policy.updateCurrentReplicas(5);
        assertDecision("SCALE_OUT", 6, policy.evaluate(50_000));

        policy.updateCurrentReplicas(6);
        assertDecision("HOLD", 6, policy.evaluate(50_000));
    }

    @Test
    void holdsWhenEnoughReplicasAreRunning() {
        policy.updateCurrentReplicas(4);

        ScaleDecision decision = policy.evaluate(600);

        assertDecision("HOLD", 4, decision);
        assertEquals("enough_replicas", decision.reason());
    }

    @Test
    void waitsForTheCooldownAfterAChange() {
        policy.recordScaleAction(3);

        clock.advance(59);
        assertDecision("COOLDOWN", 3, policy.evaluate(BUSY));

        clock.advance(1);
        assertDecision("SCALE_OUT", 4, policy.evaluate(BUSY));
    }

    @Test
    void scalesInOnlyAfterTheDelay() {
        policy.updateCurrentReplicas(4);

        assertDecision("HOLD", 4, policy.evaluate(QUIET));
        clock.advance(119);
        assertDecision("HOLD", 4, policy.evaluate(QUIET));
        clock.advance(1);
        assertDecision("SCALE_IN", 2, policy.evaluate(QUIET));
    }

    @Test
    void neverGoesBelowTheMinimum() {
        policy.updateCurrentReplicas(2);
        policy.evaluate(QUIET);
        clock.advance(120);

        assertDecision("SCALE_IN", 1, policy.evaluate(QUIET));
    }

    @Test
    void aBurstRestartsTheScaleInDelay() {
        policy.updateCurrentReplicas(6);
        policy.evaluate(QUIET);

        clock.advance(100);
        assertDecision("HOLD", 6, policy.evaluate(BUSY));

        clock.advance(100);
        assertDecision("HOLD", 6, policy.evaluate(QUIET));
    }

    @Test
    void repeatsScaleInWhenTheFirstAttemptFailed() {
        policy.updateCurrentReplicas(4);
        policy.evaluate(QUIET);
        clock.advance(120);
        policy.evaluate(QUIET); // not recorded, so it did not happen

        clock.advance(5);
        assertDecision("SCALE_IN", 2, policy.evaluate(QUIET));
    }

    @Test
    void rejectsOverlappingThresholds() {
        assertThrows(IllegalArgumentException.class, () -> limits(200, 200));
    }

    private static void assertDecision(String action, int target, ScaleDecision decision) {
        assertEquals(action, decision.action(), decision.reason());
        assertEquals(target, decision.targetReplicas(), decision.reason());
    }

    private static final class MovableClock extends Clock {
        private Instant now = Instant.parse("2026-01-01T00:00:00Z");

        void advance(long seconds) {
            now = now.plusSeconds(seconds);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }
}
