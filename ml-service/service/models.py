"""Request and response bodies of the ML service."""

from pydantic import BaseModel, Field

FEATURE_COUNT = 26


class FeatureInput(BaseModel):
    features: list[float] = Field(
        ...,
        min_length=FEATURE_COUNT,
        max_length=FEATURE_COUNT,
        description="The 26 features, in the order listed in docs/service_ml.md",
    )


class PredictionResponse(BaseModel):
    predicted_req_rate: float
    lower_bound: float
    upper_bound: float
    confidence: float
    action: str  # "DISPATCH" | "HOLD"
    threshold_used: float


class AnomalyResponse(BaseModel):
    is_anomaly: bool
    anomaly_score: float  # below 0 means anomaly
    interpretation: str  # "normal" | "suspicious" | "anomaly"


class HealthResponse(BaseModel):
    status: str
    models_loaded: bool
    model_count: int
