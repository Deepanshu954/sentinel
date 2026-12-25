"""Sentinel ML service: predicts the request rate and flags unusual traffic."""

import logging
import os
import pickle
import time
from contextlib import asynccontextmanager
from pathlib import Path

import numpy as np
import xgboost as xgb
from fastapi import FastAPI, HTTPException
from fastapi.responses import Response
from prometheus_client import CONTENT_TYPE_LATEST, Counter, Gauge, Histogram, generate_latest

from .models import AnomalyResponse, FeatureInput, HealthResponse, PredictionResponse

logger = logging.getLogger("sentinel.ml")

CONFIDENCE_THRESHOLD = float(os.getenv("CONFIDENCE_THRESHOLD", "0.75"))

# Docker mounts the trained models at /app/models.
MODELS_DIR = Path(os.getenv("MODELS_DIR", Path(__file__).resolve().parent.parent / "models"))

XGB_FILES = {
    "main": "xgb_model.json",
    "lower": "xgb_lower.json",
    "upper": "xgb_upper.json",
}
ISOLATION_FOREST_FILE = "isolation_forest.pkl"

# decision_function() is negative for anomalies. Scores just above zero are borderline.
SUSPICIOUS_BELOW = 0.05

models = {"main": None, "lower": None, "upper": None, "iforest": None}

PREDICTIONS_TOTAL = Counter("sentinel_ml_predictions_total", "Total predictions made")
PREDICTION_LATENCY = Histogram("sentinel_ml_prediction_latency_seconds", "Latency of prediction requests")
CONFIDENCE_SCORE = Gauge("sentinel_ml_confidence_score", "Last prediction confidence score")
ANOMALIES_DETECTED = Counter("sentinel_ml_anomalies_detected_total", "Total anomalies detected")


def load_models(models_dir: Path = MODELS_DIR) -> None:
    """Load each model on its own, so one broken file does not take the others down."""
    for name, filename in XGB_FILES.items():
        try:
            regressor = xgb.XGBRegressor()
            regressor.load_model(models_dir / filename)
            models[name] = regressor
        except Exception:
            logger.exception("Could not load %s", filename)

    try:
        with open(models_dir / ISOLATION_FOREST_FILE, "rb") as file:
            models["iforest"] = pickle.load(file)
    except Exception:
        logger.exception("Could not load %s", ISOLATION_FOREST_FILE)


@asynccontextmanager
async def lifespan(_: FastAPI):
    load_models()
    yield


app = FastAPI(title="Sentinel ML Service", version="1.1.0", lifespan=lifespan)


def confidence_from_bounds(predicted: float, lower: float, upper: float) -> float:
    """1 when the 10% and 90% predictions agree, 0 when they are as far apart as the prediction itself."""
    spread = (upper - lower) / max(predicted, 1.0)
    return max(0.0, min(1.0, 1.0 - spread))


@app.post("/predict", response_model=PredictionResponse)
def predict(payload: FeatureInput) -> PredictionResponse:
    if any(models[name] is None for name in XGB_FILES):
        raise HTTPException(status_code=503, detail="Prediction models are not loaded.")

    started = time.perf_counter()
    row = np.array(payload.features).reshape(1, -1)

    predicted = float(models["main"].predict(row)[0])
    lower = float(models["lower"].predict(row)[0])
    upper = float(models["upper"].predict(row)[0])
    confidence = confidence_from_bounds(predicted, lower, upper)

    PREDICTIONS_TOTAL.inc()
    CONFIDENCE_SCORE.set(confidence)
    PREDICTION_LATENCY.observe(time.perf_counter() - started)

    return PredictionResponse(
        predicted_req_rate=predicted,
        lower_bound=lower,
        upper_bound=upper,
        confidence=confidence,
        action="DISPATCH" if confidence >= CONFIDENCE_THRESHOLD else "HOLD",
        threshold_used=CONFIDENCE_THRESHOLD,
    )


@app.post("/anomaly", response_model=AnomalyResponse)
def detect_anomaly(payload: FeatureInput) -> AnomalyResponse:
    if models["iforest"] is None:
        raise HTTPException(status_code=503, detail="Anomaly model is not loaded.")

    row = np.array(payload.features).reshape(1, -1)
    score = float(models["iforest"].decision_function(row)[0])

    if score < 0:
        interpretation = "anomaly"
        ANOMALIES_DETECTED.inc()
    elif score < SUSPICIOUS_BELOW:
        interpretation = "suspicious"
    else:
        interpretation = "normal"

    return AnomalyResponse(
        is_anomaly=interpretation == "anomaly",
        anomaly_score=score,
        interpretation=interpretation,
    )


@app.get("/health", response_model=HealthResponse)
def health() -> HealthResponse:
    loaded = sum(model is not None for model in models.values())
    all_loaded = loaded == len(models)
    return HealthResponse(
        status="ok" if all_loaded else "degraded",
        models_loaded=all_loaded,
        model_count=loaded,
    )


@app.get("/metrics")
def metrics() -> Response:
    return Response(content=generate_latest(), media_type=CONTENT_TYPE_LATEST)
