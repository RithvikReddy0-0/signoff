"""Builds the labelled failure dataset for the triage model.

It drives the SignOff engine's REST API (POST /api/experiments/run), which runs
test definitions against the SUT without storing anything.

Test pool
  * approved hand-written tests (GET /api/tests?status=APPROVED)
  * any unapproved drafts in the database (GET /api/tests?status=DRAFT), if there are any
  * mutants: copies of approved tests with one deliberately wrong expectation.
    They are the main source of BAD_TEST examples.

Ground truth, for every failed result of test t in a run with bugs B and faults F:
  BAD_TEST     t fails on the clean SUT with no faults
  ENVIRONMENT  F is not empty and t passes with the same bugs B but no faults
  DEFECT       t passes on the clean SUT and fails with bugs B and no faults
The "same bugs, no faults" outcome comes from a companion run (cached per bug set),
because without faults the SUT is deterministic.

Usage:  python generate_dataset.py --engine http://localhost:8080 --runs 320 --seed 7
"""
from __future__ import annotations

import argparse
import copy
import json
import random
import time
from pathlib import Path

import pandas as pd
import requests

BUGS = [f"B{i:02d}" for i in range(1, 13)]
# Keep LATENCY rare: every hit costs the runner a 5 s timeout plus a retry.
FAULT_PROBABILITY_RANGE = {
    "LATENCY": (0.01, 0.03),
    "HTTP_503": (0.03, 0.20),
    "TOKEN_EXPIRY": (0.05, 0.40),
    "MISSING_SEED": (0.30, 1.00),
}
DATA_DIR = Path(__file__).parent / "data"


# --------------------------------------------------------------------------- engine API

def fetch_tests(engine: str, status: str) -> list[dict]:
    r = requests.get(f"{engine}/api/tests", params={"status": status}, timeout=30)
    r.raise_for_status()
    return [{"id": t["id"], "definition": t["definition"]} for t in r.json()]


def run(engine: str, tests: list[dict], bugs: list[str], faults: dict[str, float]) -> list[dict]:
    body = {"bugs": bugs, "faults": faults, "tests": tests}
    r = requests.post(f"{engine}/api/experiments/run", json=body, timeout=3600)
    r.raise_for_status()
    return r.json()


# --------------------------------------------------------------------------- mutants

def _flip_status(status: int) -> int:
    # A plausible but wrong status, the kind of slip a test author makes.
    return {200: 201, 201: 200, 400: 422, 422: 400, 409: 400, 401: 403}.get(status, status + 1)


def mutate(test: dict, rng: random.Random, k: int) -> dict | None:
    """Returns a copy of the test with exactly one wrong expectation, or None if nothing to mutate."""
    t = copy.deepcopy(test)
    t["id"] = f"M-{test['id']}-{k}"
    candidates = []
    for si, step in enumerate(t["definition"]["steps"]):
        expect = step.get("expect", {})
        if "status" in expect:
            candidates.append(("status", si, None))
        if "count" in expect:
            candidates.append(("count", si, None))
        for ai, a in enumerate(expect.get("json", [])):
            if "equals" in a:
                candidates.append(("equals", si, ai))
        candidates.append(("invented_field", si, None))
    if not candidates:
        return None
    kind, si, ai = rng.choice(candidates)
    expect = t["definition"]["steps"][si].setdefault("expect", {})
    if kind == "status":
        expect["status"] = _flip_status(expect["status"])
    elif kind == "count":
        expect["count"] = expect["count"] + 1
    elif kind == "equals":
        a = expect["json"][ai]
        v = a["equals"]
        if isinstance(v, (int, float)) and not isinstance(v, bool):
            a["equals"] = round(v + rng.choice([0.01, 1.0, 1.8, 10.0]), 2)
        elif isinstance(v, str) and not v.startswith("${"):
            a["equals"] = v.lower() if v != v.lower() else v.upper() + "X"
        else:
            a["equals"] = "unexpected-value"
    else:
        # An expectation the requirement never stated: a field the API does not return.
        expect.setdefault("json", []).append({"path": "$.approvalReference", "exists": True})
    t["definition"]["title"] = "[mutant] " + t["definition"]["title"]
    return t


def build_pool(engine: str, rng: random.Random, mutants_per_test: int) -> tuple[list[dict], dict[str, str]]:
    approved = fetch_tests(engine, "APPROVED")
    drafts = fetch_tests(engine, "DRAFT")
    pool = approved + drafts
    source = {t["id"]: "approved" for t in approved} | {t["id"]: "draft" for t in drafts}
    for t in approved:
        for k in range(mutants_per_test):
            m = mutate(t, rng, k)
            if m:
                pool.append(m)
                source[m["id"]] = "mutant"
    return pool, source


# --------------------------------------------------------------------------- labelling

def failed(outcomes: list[dict]) -> dict[str, dict]:
    return {o["testId"]: o for o in outcomes if o["outcome"] in ("FAIL", "ERROR")}


def payload(o: dict) -> dict:
    """Same shape RunService sends to the triage service: failure detail + outcome + retry flag."""
    p = dict(o.get("failure") or {})
    p["test_id"] = o["testId"]
    p["outcome"] = o["outcome"]
    p["retry_passed"] = bool(o.get("retryPassed"))
    return p


def label(test_id: str, bugs: list[str], faults: dict, clean_failures: set, no_fault_failures: set) -> str | None:
    if test_id in clean_failures:
        return "BAD_TEST"
    if faults and test_id not in no_fault_failures:
        return "ENVIRONMENT"
    if bugs and test_id in no_fault_failures:
        return "DEFECT"
    return None  # cannot be explained by the rules above; left out rather than guessed


def random_config(rng: random.Random) -> tuple[list[str], dict[str, float]]:
    bugs = [] if rng.random() < 0.25 else sorted(rng.sample(BUGS, rng.randint(1, 3)))
    faults: dict[str, float] = {}
    if rng.random() < 0.55:
        for name in rng.sample(list(FAULT_PROBABILITY_RANGE), rng.randint(1, 2)):
            lo, hi = FAULT_PROBABILITY_RANGE[name]
            faults[name] = round(rng.uniform(lo, hi), 3)
    return bugs, faults


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--engine", default="http://localhost:8080")
    ap.add_argument("--runs", type=int, default=320)
    ap.add_argument("--seed", type=int, default=7)
    ap.add_argument("--mutants-per-test", type=int, default=4)
    args = ap.parse_args()

    rng = random.Random(args.seed)
    pool, source = build_pool(args.engine, rng, args.mutants_per_test)
    print(f"Test pool: {len(pool)} tests "
          f"({sum(v == 'approved' for v in source.values())} approved, "
          f"{sum(v == 'draft' for v in source.values())} drafts, "
          f"{sum(v == 'mutant' for v in source.values())} mutants)")

    # Clean baseline, run twice: a test is BAD_TEST only if it fails both times.
    clean_failures = set(failed(run(args.engine, pool, [], {}))) & set(failed(run(args.engine, pool, [], {})))
    print(f"Tests failing on the clean SUT: {len(clean_failures)}")

    no_fault_cache: dict[tuple, set] = {(): clean_failures}
    rows = []
    started = time.time()
    for i in range(args.runs):
        bugs, faults = random_config(rng)
        outcomes = run(args.engine, pool, bugs, faults)
        key = tuple(bugs)
        if key not in no_fault_cache:
            no_fault_cache[key] = set(failed(outcomes)) if not faults else set(failed(run(args.engine, pool, bugs, {})))
        for test_id, o in failed(outcomes).items():
            cls = label(test_id, bugs, faults, clean_failures, no_fault_cache[key])
            if cls is None:
                continue
            row = payload(o)
            row.update({
                "label": cls,
                "run_index": i,
                "source": source.get(test_id, "unknown"),
                # The columns below exist for auditing the labels only.
                # features.py must never use them (see LEAKAGE_COLUMNS and its test).
                "bugs": ",".join(bugs),
                "faults": json.dumps(faults, sort_keys=True),
                "fails_on_clean": test_id in clean_failures,
            })
            rows.append(row)
        if (i + 1) % 20 == 0:
            print(f"  {i + 1}/{args.runs} runs, {len(rows)} labelled failures, {time.time() - started:.0f}s")

    df = pd.DataFrame(rows)
    DATA_DIR.mkdir(exist_ok=True)
    df.to_parquet(DATA_DIR / "failures.parquet", index=False)
    summary = {
        "runs": args.runs,
        "seed": args.seed,
        "test_pool": len(pool),
        "pool_by_source": pd.Series(source).value_counts().to_dict(),
        "tests_failing_on_clean": len(clean_failures),
        "rows": len(df),
        "label_counts": df["label"].value_counts().to_dict(),
        "distinct_tests_by_label": df.groupby("label")["test_id"].nunique().to_dict(),
        "label_by_source": {f"{k[0]}/{k[1]}": int(v) for k, v in df.groupby(["source", "label"]).size().items()},
    }
    (DATA_DIR / "dataset_summary.json").write_text(json.dumps(summary, indent=2))
    print(json.dumps(summary, indent=2))


if __name__ == "__main__":
    main()
