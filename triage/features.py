"""Feature engineering for failure triage. Every feature is described in FEATURES.md.

The same functions are used for training and for serving, so a failure is turned
into numbers exactly the same way in both places.
"""
from __future__ import annotations

import math

import pandas as pd
from sklearn.compose import ColumnTransformer
from sklearn.feature_extraction.text import TfidfVectorizer
from sklearn.preprocessing import OneHotEncoder

# Columns that describe HOW the data was produced. Using any of them would let the
# model read the answer instead of learning it, so they must never become features.
LEAKAGE_COLUMNS = {
    "label", "bugs", "faults", "fails_on_clean", "source", "run_index", "test_id",
}

CATEGORICAL = [
    "assertion_type", "expected_status_class", "actual_status_class", "status_pair",
    "diff_kind", "endpoint", "method", "outcome", "step_type", "error_code",
]
NUMERIC = ["log_numeric_diff", "has_numeric_diff", "log_latency_ms", "timeout", "retry_passed", "step_index"]
TEXT = "text"
FEATURE_COLUMNS = CATEGORICAL + NUMERIC + [TEXT]


def _status_class(code) -> str:
    if code is None or (isinstance(code, float) and math.isnan(code)):
        return "none"
    return f"{int(code) // 100}xx"


def _error_code(snippet) -> str:
    """The API's own error code, e.g. TOKEN_EXPIRED, read from the response snippet."""
    if not isinstance(snippet, str) or '"error"' not in snippet:
        return "none"
    try:
        start = snippet.index('"error"') + len('"error"')
        rest = snippet[start:].split('"')
        return rest[1] if len(rest) > 1 else "none"
    except ValueError:
        return "none"


def build_frame(raw: pd.DataFrame) -> pd.DataFrame:
    """Raw failure payloads (as sent by the engine) -> one row of model inputs per failure."""
    df = pd.DataFrame(index=raw.index)

    def col(name, default=None):
        return raw[name] if name in raw.columns else pd.Series(default, index=raw.index)

    df["assertion_type"] = col("assertion_type", "UNKNOWN").fillna("UNKNOWN").astype(str)
    df["expected_status_class"] = col("expected_status").map(_status_class)
    df["actual_status_class"] = col("actual_status").map(_status_class)
    df["status_pair"] = df["expected_status_class"] + "->" + df["actual_status_class"]
    df["diff_kind"] = col("diff_kind", "NONE").fillna("NONE").astype(str)
    df["endpoint"] = col("endpoint", "none").fillna("none").astype(str)
    df["method"] = col("method", "none").fillna("none").astype(str)
    df["outcome"] = col("outcome", "FAIL").fillna("FAIL").astype(str)
    df["step_type"] = col("step_type", "rest").fillna("rest").astype(str)
    df["error_code"] = col("response_snippet").map(_error_code)

    numeric_diff = pd.to_numeric(col("numeric_diff"), errors="coerce")
    df["has_numeric_diff"] = numeric_diff.notna().astype(int)
    df["log_numeric_diff"] = numeric_diff.fillna(0).abs().map(math.log1p)
    df["log_latency_ms"] = pd.to_numeric(col("latency_ms", 0), errors="coerce").fillna(0).clip(lower=0).map(math.log1p)
    df["timeout"] = col("timeout", False).fillna(False).astype(bool).astype(int)
    df["retry_passed"] = col("retry_passed", False).fillna(False).astype(bool).astype(int)
    df["step_index"] = pd.to_numeric(col("step_index", 0), errors="coerce").fillna(0)

    df[TEXT] = (col("message", "").fillna("").astype(str) + " " + df["error_code"]).str.lower()
    return df[FEATURE_COLUMNS]


def make_preprocessor() -> ColumnTransformer:
    """One-hot for categories, TF-IDF for the error message, numbers as they are.
    Dense output so the gradient-boosting model can use it."""
    return ColumnTransformer(
        [
            ("cat", OneHotEncoder(handle_unknown="ignore", min_frequency=3), CATEGORICAL),
            # Numbers in messages (order ids, amounts) are noise; keep words only.
            ("text", TfidfVectorizer(max_features=150, ngram_range=(1, 2), token_pattern=r"(?u)\b[a-z_]{2,}\b"), TEXT),
            ("num", "passthrough", NUMERIC),
        ],
        sparse_threshold=0.0,
    )
