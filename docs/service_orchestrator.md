# Service: Orchestrator (Java/Spring Boot)

The Orchestrator is the brain of the platform. It extracts features from raw traffic events and coordinates scaling decisions.

## Purpose
- **Feature Extraction**: Runs a Kafka Streams topology that computes 26 rolling features (1m, 5m, 15m windows).
- **Inference Coordinator**: Polls InfluxDB every 5 seconds for the latest feature vector and calls the ML Service.
- **Confidence Gate**: Evaluates prediction certainty (C ≥ 0.75). If uncertain, it holds the action.
- **Action Dispatcher**: Publishes scaling directives to Redis and logs them to PostgreSQL.

## WHERE is the code?
- **Kafka Streams**: `orchestrator/src/main/java/com/sentinel/streaming/`
- **ML Client**: `orchestrator/src/main/java/com/sentinel/client/MLServiceClient.java`
- **Confidence Gate**: `orchestrator/src/main/java/com/sentinel/gate/ConfidenceGate.java`
- **Audit Log**: `orchestrator/src/main/java/com/sentinel/dispatcher/ActionDispatcher.java`

## Dependencies
- **Kafka**: Consumes `api.events`, produces `api.features`.
  - **Windowing**: 1-minute, 5-minute, 15-minute, and 30-minute rolling windows.
- **InfluxDB**: Storage for all 26 computed features.
- **ML Service**: Provides prediction and anomaly endpoints.
- **PostgreSQL**: Hardened audit trail for all scaling actions.
  - **Table**: `scaling_actions`, created from `model/ScalingAction.java`. One row per prediction cycle: the gate's decision
    (`action_type`), the scaling action (`scale_action`), the confidence, the predicted rate and the replica counts.

## Scaling rules (`scaling/ScalePolicy.java`)

| Situation | Action |
|---|---|
| Less than 60 s since the last change | `COOLDOWN` |
| Predicted rate above 500 requests/s | `SCALE_OUT`, at most 2 replicas per step, 6 in total |
| Below 200 requests/s for 120 s without a break | `SCALE_IN`, at most 2 replicas per step, never below 1 |
| Anything else | `HOLD` |

A change that could not be carried out is stored as `FAILED` and starts no cooldown.

## Safe/Dangerous Changes
- **[SAFE]**: Adjusting the `CONFIDENCE_THRESHOLD` in `.env`.
- **[DANGEROUS]**: Changing the feature extraction order (it MUST match the ML model's expected 26-feature input array).

## Red Flags
- **"InfluxDB Query returned empty"**: Gateway is likely not producing events, or Kafka Streams is stalled.
- **`HOLD` with `below_threshold`**: ML model is struggling with high variance traffic (Holding state).
- **PostgreSQL Connection Failures**: Check `POSTGRES_USER` role permissions.
