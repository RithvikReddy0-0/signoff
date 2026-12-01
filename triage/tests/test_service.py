import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import service  # noqa: E402

needs_model = pytest.mark.skipif(not service.MODEL_PATH.exists(), reason="train.py has not been run")


@needs_model
def test_health_reports_model_version():
    assert service.health()["status"] == "UP"
    assert service.health()["model_version"].startswith("triage-")


@needs_model
def test_prediction_shape():
    out = service.triage(service.FailurePayload(
        assertion_type="STATUS", expected_status=201, actual_status=503, outcome="FAIL", retry_passed=True,
        message="Expected HTTP 201 but got 503 (SERVICE_UNAVAILABLE)", endpoint="/orders", method="POST"))
    assert out["class"] in {"DEFECT", "BAD_TEST", "ENVIRONMENT"}
    assert 0 <= out["confidence"] <= 1
    assert out["model_version"] == service.bundle()["version"]


@needs_model
def test_unknown_fields_are_ignored():
    out = service.predict({"message": "Timed out after 5s", "timeout": True, "something_new": 42})
    assert out["class"] in {"DEFECT", "BAD_TEST", "ENVIRONMENT"}
