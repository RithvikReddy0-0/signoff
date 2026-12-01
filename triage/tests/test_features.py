import sys
from pathlib import Path

import pandas as pd
import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from features import CATEGORICAL, FEATURE_COLUMNS, LEAKAGE_COLUMNS, NUMERIC, TEXT, build_frame, make_preprocessor  # noqa: E402
from generate_dataset import label, mutate  # noqa: E402

SAMPLE = pd.DataFrame([
    {"assertion_type": "STATUS", "expected_status": 201, "actual_status": 422, "diff_kind": "VALUE_MISMATCH",
     "endpoint": "/orders", "method": "POST", "outcome": "FAIL", "latency_ms": 12, "timeout": False,
     "retry_passed": False, "message": "Expected HTTP 201 but got 422 (CREDIT_LIMIT_EXCEEDED)",
     "response_snippet": '{"error":"CREDIT_LIMIT_EXCEEDED","message":"x"}', "step_index": 1,
     # leakage columns present in the raw data on purpose
     "label": "DEFECT", "bugs": "B02", "faults": "{}", "fails_on_clean": False, "source": "approved",
     "run_index": 3, "test_id": "T-CREDIT-LIMIT"},
    {"assertion_type": "TIMEOUT", "endpoint": "/orders/{orderId}", "method": "GET", "outcome": "ERROR",
     "latency_ms": 5004, "timeout": True, "retry_passed": True, "message": "Timed out after 5s",
     "label": "ENVIRONMENT", "bugs": "", "faults": '{"LATENCY": 0.02}', "fails_on_clean": False,
     "source": "approved", "run_index": 4, "test_id": "T-UTC-TIMESTAMP"},
])


def test_leakage_columns_never_reach_the_feature_matrix():
    X = build_frame(SAMPLE)
    assert not set(X.columns) & LEAKAGE_COLUMNS
    assert not set(CATEGORICAL + NUMERIC + [TEXT]) & LEAKAGE_COLUMNS
    # and the label text itself is not hidden inside the message feature
    assert not X[TEXT].str.contains("defect|environment|bad_test").any()


def test_feature_values():
    X = build_frame(SAMPLE)
    assert list(X.columns) == FEATURE_COLUMNS
    assert X.loc[0, "status_pair"] == "2xx->4xx"
    assert X.loc[0, "error_code"] == "CREDIT_LIMIT_EXCEEDED"
    assert X.loc[1, "actual_status_class"] == "none"
    assert X.loc[1, "timeout"] == 1 and X.loc[1, "retry_passed"] == 1


def test_missing_fields_do_not_break_serving():
    X = build_frame(pd.DataFrame([{"message": "something odd"}]))
    assert X.loc[0, "assertion_type"] == "UNKNOWN"
    make_preprocessor().fit_transform(pd.concat([build_frame(SAMPLE), X]))


@pytest.mark.parametrize("clean,no_fault,bugs,faults,expected", [
    ({"T"}, set(), [], {}, "BAD_TEST"),
    (set(), set(), ["B01"], {"HTTP_503": 0.1}, "ENVIRONMENT"),
    (set(), {"T"}, ["B01"], {}, "DEFECT"),
    (set(), {"T"}, ["B01"], {"HTTP_503": 0.1}, "DEFECT"),
    (set(), set(), [], {}, None),
])
def test_labelling_rules(clean, no_fault, bugs, faults, expected):
    assert label("T", bugs, faults, clean, no_fault) == expected


def test_mutant_changes_exactly_one_expectation():
    import random
    test = {"id": "T-X", "definition": {"title": "t", "requirement_id": "REQ-001", "covers_ac": ["AC1"], "steps": [
        {"method": "GET", "path": "/orders", "expect": {"status": 200}}]}}
    m = mutate(test, random.Random(0), 0)
    assert m["id"] == "M-T-X-0"
    assert m["definition"]["steps"] != test["definition"]["steps"]
    assert test["definition"]["steps"][0]["expect"] == {"status": 200}, "original must not be modified"
