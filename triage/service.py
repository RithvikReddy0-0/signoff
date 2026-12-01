"""FastAPI service: POST /triage classifies one failed test result.

Input is the failure payload the engine sends (failure detail + outcome + retry flag).
Output: {"class": DEFECT|BAD_TEST|ENVIRONMENT, "confidence": 0..1, "model_version": "..."}.
"""
from __future__ import annotations

import os
from pathlib import Path
from typing import Any

import joblib
import pandas as pd
from fastapi import FastAPI
from pydantic import BaseModel, ConfigDict

from features import build_frame

MODEL_PATH = Path(os.environ.get("TRIAGE_MODEL", Path(__file__).parent / "models" / "triage_model.joblib"))


class FailurePayload(BaseModel):
    # Extra fields (test_id, json_path, ...) are accepted and ignored by the features.
    model_config = ConfigDict(extra="allow")

    assertion_type: str | None = None
    expected_status: int | None = None
    actual_status: int | None = None
    diff_kind: str | None = None
    numeric_diff: float | None = None
    latency_ms: float | None = None
    timeout: bool | None = None
    retry_passed: bool | None = None
    endpoint: str | None = None
    method: str | None = None
    outcome: str | None = None
    step_type: str | None = None
    step_index: int | None = None
    message: str | None = None
    response_snippet: str | None = None


class Prediction(BaseModel):
    model_config = ConfigDict(populate_by_name=True)

    class_: str
    confidence: float
    model_version: str

    def as_json(self) -> dict[str, Any]:
        return {"class": self.class_, "confidence": self.confidence, "model_version": self.model_version}


_bundle: dict | None = None


def bundle() -> dict:
    global _bundle
    if _bundle is None:
        _bundle = joblib.load(MODEL_PATH)
    return _bundle


def predict(payload: dict) -> dict[str, Any]:
    b = bundle()
    X = build_frame(pd.DataFrame([payload]))
    proba = b["model"].predict_proba(X)[0]
    best = int(proba.argmax())
    return Prediction(class_=b["classes"][best], confidence=round(float(proba[best]), 4),
                      model_version=b["version"]).as_json()


app = FastAPI(title="SignOff failure triage")


@app.get("/health")
def health() -> dict[str, Any]:
    try:
        return {"status": "UP", "model_version": bundle()["version"]}
    except FileNotFoundError:
        return {"status": "NO_MODEL", "model_version": None}


@app.post("/triage")
def triage(payload: FailurePayload) -> dict[str, Any]:
    return predict(payload.model_dump())
