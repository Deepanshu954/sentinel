from pathlib import Path

import numpy as np
import pytest
from fastapi.testclient import TestClient

from .main import app, confidence_from_bounds, load_models, models

WEIGHTS = Path(__file__).resolve().parent.parent / "model_weights"

# A quiet weekday noon at about 1,000 requests a second, in the order of docs/service_ml.md.
TYPICAL = [
    0.0, -1.0, 0.78, 0.62, 20, 0, 0, 15,
    1000, 1000, 1000, 1000, 5, 6, 1050, 1080, 1000, 1000, 0.0, 0.8,
    0.5, 0.5, 300, 0.65, 1, 0,
]

client = TestClient(app)


class FixedRegressor:
    def __init__(self, value):
        self.value = value

    def predict(self, _):
        return np.array([self.value])


class FixedForest:
    def __init__(self, score):
        self.score = score

    def decision_function(self, _):
        return np.array([self.score])


@pytest.fixture(autouse=True)
def stub_models():
    models.update(
        main=FixedRegressor(100.0),
        lower=FixedRegressor(95.0),
        upper=FixedRegressor(105.0),
        iforest=FixedForest(0.2),
    )
    yield
    models.update(main=None, lower=None, upper=None, iforest=None)


def post(path, features=TYPICAL):
    return client.post(path, json={"features": features})


def test_health_reports_all_models():
    assert client.get("/health").json() == {"status": "ok", "models_loaded": True, "model_count": 4}


def test_health_is_degraded_when_a_model_is_missing():
    models["iforest"] = None
    assert client.get("/health").json() == {"status": "degraded", "models_loaded": False, "model_count": 3}


def test_predict_dispatches_when_the_bounds_agree():
    body = post("/predict").json()
    assert body["predicted_req_rate"] == 100.0
    assert body["confidence"] == pytest.approx(0.9)
    assert body["action"] == "DISPATCH"


def test_predict_holds_when_the_bounds_are_far_apart():
    models["upper"] = FixedRegressor(180.0)
    body = post("/predict").json()
    assert body["confidence"] == pytest.approx(0.15)
    assert body["action"] == "HOLD"


def test_predict_without_models_answers_503():
    models["main"] = None
    assert post("/predict").status_code == 503


@pytest.mark.parametrize("count", [0, 25, 27])
def test_wrong_number_of_features_is_rejected(count):
    assert post("/predict", [0.0] * count).status_code == 422
    assert post("/anomaly", [0.0] * count).status_code == 422


@pytest.mark.parametrize(
    ("score", "interpretation", "is_anomaly"),
    [(-0.2, "anomaly", True), (0.01, "suspicious", False), (0.2, "normal", False)],
)
def test_anomaly_levels(score, interpretation, is_anomaly):
    models["iforest"] = FixedForest(score)
    body = post("/anomaly").json()
    assert body["interpretation"] == interpretation
    assert body["is_anomaly"] is is_anomaly


@pytest.mark.parametrize(
    ("predicted", "lower", "upper", "expected"),
    [(100, 100, 100, 1.0), (100, 50, 100, 0.5), (100, 0, 500, 0.0), (0, 0, 0.5, 0.5)],
)
def test_confidence_stays_between_0_and_1(predicted, lower, upper, expected):
    assert confidence_from_bounds(predicted, lower, upper) == pytest.approx(expected)


def test_the_committed_models_load_and_tell_overload_from_normal_traffic():
    """Guards against a library upgrade that can no longer read the saved models."""
    load_models(WEIGHTS)
    assert client.get("/health").json()["model_count"] == 4

    overload = list(TYPICAL)
    overload[8:12] = [100_000] * 4  # request rates
    overload[12:14] = [80, 80]  # latency spread
    overload[14:18] = [100_000] * 4  # peaks and moving averages
    overload[18] = 5  # rate of change
    overload[20:23] = [0.99, 0.99, 50_000]  # CPU, memory, connections

    assert post("/anomaly").json()["interpretation"] == "normal"
    assert post("/anomaly", overload).json()["interpretation"] == "anomaly"


def test_metrics():
    response = client.get("/metrics")
    assert response.status_code == 200
    assert "sentinel_ml_predictions_total" in response.text
