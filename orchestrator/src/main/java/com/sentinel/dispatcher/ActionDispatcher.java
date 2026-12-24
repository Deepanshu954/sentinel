package com.sentinel.dispatcher;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.client.MLServiceClient.PredictionResponse;
import com.sentinel.scaling.ScalePolicy;
import com.sentinel.scaling.ScalePolicy.ScaleDecision;
import com.sentinel.scaling.ScalingExecutor;
import com.sentinel.scaling.ScalingExecutor.ReplicaStatus;
import com.sentinel.scaling.ScalingExecutor.ScaleResult;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/** Turns a trusted prediction into a scaling action and tells the rest of the system about it. */
@Component
public class ActionDispatcher {
    private static final Logger logger = LoggerFactory.getLogger(ActionDispatcher.class);

    private static final String ACTIONS_CHANNEL = "scaling.actions";
    private static final String PREWARM_KEY = "sentinel:cache:prewarm:status";
    private static final Duration PREWARM_TTL = Duration.ofMinutes(5);

    private final StringRedisTemplate redisTemplate;
    private final MeterRegistry meterRegistry;
    private final ObjectMapper objectMapper;
    private final ScalingExecutor scalingExecutor;
    private final ScalePolicy scalePolicy;
    private final AtomicReference<Double> desiredReplicasGauge;
    private final AtomicReference<Double> actualReplicasGauge;

    public ActionDispatcher(StringRedisTemplate redisTemplate,
                            MeterRegistry meterRegistry,
                            ObjectMapper objectMapper,
                            ScalingExecutor scalingExecutor,
                            ScalePolicy scalePolicy,
                            @Qualifier("desiredReplicasGauge") AtomicReference<Double> desiredReplicasGauge,
                            @Qualifier("actualReplicasGauge") AtomicReference<Double> actualReplicasGauge) {
        this.redisTemplate = redisTemplate;
        this.meterRegistry = meterRegistry;
        this.objectMapper = objectMapper;
        this.scalingExecutor = scalingExecutor;
        this.scalePolicy = scalePolicy;
        this.desiredReplicasGauge = desiredReplicasGauge;
        this.actualReplicasGauge = actualReplicasGauge;
    }

    /** What happened, for the audit log. */
    public record DispatchResult(
            int desiredReplicas,
            int actualReplicas,
            long provisioningLatencyMs,
            String scalerMode,
            String scaleAction // the policy's action, or FAILED if it could not be carried out
    ) {}

    public DispatchResult dispatch(PredictionResponse prediction) {
        useRunningReplicaCount();

        ScaleDecision decision = scalePolicy.evaluate(prediction.predicted_req_rate());
        DispatchResult result = execute(decision);

        recordMetrics(decision, result);
        logger.info("DISPATCH: {} ({}) | predicted_rate={} | replicas {} -> {} | latency={}ms",
                result.scaleAction(), decision.reason(), prediction.predicted_req_rate(),
                decision.currentReplicas(), result.desiredReplicas(), result.provisioningLatencyMs());

        notifySubscribers(prediction, result);
        return result;
    }

    /** The policy starts at the minimum. After a restart, more replicas may already be running. */
    private void useRunningReplicaCount() {
        ReplicaStatus status = scalingExecutor.getReplicaStatus();
        if (status.running() > 0) {
            scalePolicy.updateCurrentReplicas(status.running());
        }
    }

    private DispatchResult execute(ScaleDecision decision) {
        int current = decision.currentReplicas();
        int target = decision.targetReplicas();

        ScaleResult scaled = switch (decision.action()) {
            case "SCALE_OUT" -> scalingExecutor.executeScaleOut(current, target);
            case "SCALE_IN" -> scalingExecutor.executeScaleIn(current, target);
            default -> null;
        };

        if (scaled == null) {
            return new DispatchResult(target, current, 0, scalingExecutor.mode(), decision.action());
        }
        if (!scaled.success()) {
            logger.error("{} to {} replicas failed: {}", decision.action(), target, scaled.message());
            return new DispatchResult(target, current, 0, scalingExecutor.mode(), "FAILED");
        }

        scalePolicy.recordScaleAction(scaled.desiredReplicas());
        return new DispatchResult(target, scaled.actualReplicas(), scaled.provisioningLatencyMs(),
                scalingExecutor.mode(), decision.action());
    }

    private void recordMetrics(ScaleDecision decision, DispatchResult result) {
        desiredReplicasGauge.set((double) result.desiredReplicas());
        actualReplicasGauge.set((double) Math.max(result.actualReplicas(), 0));

        meterRegistry.counter("sentinel_scaling_decisions_total", "action", result.scaleAction()).increment();
        meterRegistry.counter("sentinel_scaling_actions_total", "action", "DISPATCH").increment();
        if (result.provisioningLatencyMs() > 0) {
            meterRegistry.timer("sentinel_scaling_provisioning_latency_seconds")
                    .record(Duration.ofMillis(result.provisioningLatencyMs()));
        }
    }

    /** A failure here must not hide a scaling action that did happen, so it is only logged. */
    private void notifySubscribers(PredictionResponse prediction, DispatchResult result) {
        try {
            String message = objectMapper.writeValueAsString(Map.of(
                    "action", result.scaleAction(),
                    "predicted_rate", prediction.predicted_req_rate(),
                    "confidence", prediction.confidence(),
                    "desired_replicas", result.desiredReplicas(),
                    "actual_replicas", result.actualReplicas(),
                    "provisioning_latency_ms", result.provisioningLatencyMs(),
                    "timestamp", Instant.now().toEpochMilli()
            ));
            redisTemplate.opsForValue().set(PREWARM_KEY, "active", PREWARM_TTL);
            redisTemplate.convertAndSend(ACTIONS_CHANNEL, message);
        } catch (DataAccessException | JsonProcessingException e) {
            logger.error("Could not publish the scaling action: {}", e.getMessage());
        }
    }
}
