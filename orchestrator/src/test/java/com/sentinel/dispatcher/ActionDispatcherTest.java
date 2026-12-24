package com.sentinel.dispatcher;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.client.MLServiceClient.PredictionResponse;
import com.sentinel.dispatcher.ActionDispatcher.DispatchResult;
import com.sentinel.scaling.ScalePolicy;
import com.sentinel.scaling.ScalingExecutor;
import com.sentinel.scaling.ScalingExecutor.ReplicaStatus;
import com.sentinel.scaling.ScalingExecutor.ScaleResult;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ActionDispatcherTest {

    private final ScalingExecutor executor = mock(ScalingExecutor.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final ScalePolicy policy = new ScalePolicy(
            new ScalePolicy.Limits(1, 6, 2, Duration.ofSeconds(60), Duration.ofSeconds(120), 500, 200),
            Clock.systemUTC());

    private final ActionDispatcher dispatcher = new ActionDispatcher(
            redis, new SimpleMeterRegistry(), new ObjectMapper(), executor, policy,
            new AtomicReference<>(1.0), new AtomicReference<>(1.0));

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        when(executor.mode()).thenReturn("local");
        when(executor.getReplicaStatus()).thenReturn(running(1));
        when(redis.opsForValue()).thenReturn(mock(ValueOperations.class));
    }

    @Test
    void scalesOutAndPublishesTheAction() {
        when(executor.executeScaleOut(1, 3)).thenReturn(new ScaleResult(true, 3, 3, 1200, "ok"));

        DispatchResult result = dispatcher.dispatch(prediction(2_000));

        assertEquals(new DispatchResult(3, 3, 1200, "local", "SCALE_OUT"), result);
        verify(redis).convertAndSend(eq("scaling.actions"), contains("\"action\":\"SCALE_OUT\""));
    }

    @Test
    void aFailedChangeIsReportedAndDoesNotStartTheCooldown() {
        when(executor.executeScaleOut(1, 3)).thenReturn(new ScaleResult(false, 3, -1, 40, "no Docker"));

        DispatchResult result = dispatcher.dispatch(prediction(2_000));

        assertEquals(new DispatchResult(3, 1, 0, "local", "FAILED"), result);
        assertEquals("SCALE_OUT", policy.evaluate(2_000).action());
    }

    @Test
    void startsFromTheReplicasThatAreRunning() {
        when(executor.getReplicaStatus()).thenReturn(running(4));

        DispatchResult result = dispatcher.dispatch(prediction(2_000));

        assertEquals("HOLD", result.scaleAction());
        assertEquals(4, result.actualReplicas());
        verify(executor, never()).executeScaleOut(anyInt(), anyInt());
    }

    @Test
    void aRedisFailureDoesNotHideTheScalingAction() {
        when(executor.executeScaleOut(1, 3)).thenReturn(new ScaleResult(true, 3, 3, 1200, "ok"));
        when(redis.convertAndSend(anyString(), anyString())).thenThrow(new RedisConnectionFailureException("down"));

        assertEquals("SCALE_OUT", dispatcher.dispatch(prediction(2_000)).scaleAction());
    }

    private static ReplicaStatus running(int count) {
        return new ReplicaStatus(count, count, "demo-backend");
    }

    private static PredictionResponse prediction(double rate) {
        return new PredictionResponse(rate, rate, rate, 0.9, "DISPATCH", 0.75);
    }
}
