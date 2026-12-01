"""Trains and evaluates the failure-triage model, then writes the model and the report numbers.

Steps
 1. Load data/failures.parquet and turn payloads into features (features.py).
 2. Split ~20% of TEST CASES (not rows) into a held-out test set, stratified by label,
    so the same test never appears in both training and evaluation.
 3. Tune a logistic-regression baseline and a gradient-boosting model with grouped CV.
 4. Pick the better one by cross-validated macro-F1 and evaluate it once on the test set.
 5. Save the model with a version string, metrics.json, a confusion matrix and a reliability plot.

Usage:  python train.py
"""
from __future__ import annotations

import datetime as dt
import json
from pathlib import Path

import joblib
import matplotlib
import numpy as np
import pandas as pd
from sklearn.ensemble import HistGradientBoostingClassifier
from sklearn.linear_model import LogisticRegression
from sklearn.metrics import (brier_score_loss, classification_report, confusion_matrix, f1_score)
from sklearn.base import clone
from sklearn.model_selection import GridSearchCV, StratifiedGroupKFold, cross_val_predict
from sklearn.pipeline import Pipeline
from sklearn.preprocessing import StandardScaler

from features import LEAKAGE_COLUMNS, build_frame, make_preprocessor

matplotlib.use("Agg")
import matplotlib.pyplot as plt  # noqa: E402

HERE = Path(__file__).parent
CLASSES = ["DEFECT", "BAD_TEST", "ENVIRONMENT"]
SEED = 42


def candidates() -> dict[str, tuple[Pipeline, dict]]:
    logreg = Pipeline([
        ("features", make_preprocessor()),
        ("scale", StandardScaler()),
        ("model", LogisticRegression(max_iter=3000, class_weight="balanced")),
    ])
    gbm = Pipeline([
        ("features", make_preprocessor()),
        ("model", HistGradientBoostingClassifier(random_state=SEED, class_weight="balanced")),
    ])
    return {
        "logistic_regression": (logreg, {"model__C": [0.1, 1.0, 10.0]}),
        "gradient_boosting": (gbm, {"model__learning_rate": [0.05, 0.1], "model__max_depth": [3, None],
                                    "model__max_iter": [150]}),
    }


def reliability_plot(y_true: np.ndarray, proba: np.ndarray, classes: list[str], path: Path) -> list[dict]:
    """Confidence of the predicted class vs how often that prediction was right, in 10 bins."""
    confidence = proba.max(axis=1)
    correct = (np.array(classes)[proba.argmax(axis=1)] == y_true).astype(float)
    bins = np.linspace(0, 1, 11)
    rows = []
    for lo, hi in zip(bins[:-1], bins[1:]):
        mask = (confidence > lo) & (confidence <= hi)
        if mask.sum():
            rows.append({"bin": f"{lo:.1f}-{hi:.1f}", "count": int(mask.sum()),
                         "mean_confidence": float(confidence[mask].mean()), "accuracy": float(correct[mask].mean())})
    plt.figure(figsize=(5, 5))
    plt.plot([0, 1], [0, 1], "--", color="grey", label="perfectly calibrated")
    plt.plot([r["mean_confidence"] for r in rows], [r["accuracy"] for r in rows], "o-", label="model")
    plt.axvline(0.6, color="red", linewidth=0.8, label="review threshold 0.6")
    plt.xlabel("predicted confidence")
    plt.ylabel("share of predictions that were right")
    plt.title("Reliability on the held-out test set")
    plt.legend(loc="lower right")
    plt.tight_layout()
    plt.savefig(path, dpi=120)
    plt.close()
    return rows


def main() -> None:
    raw_all = pd.read_parquet(HERE / "data" / "failures.parquet")
    # A test that fails the same way in many runs produces identical rows. They add no information,
    # and the 68 mutants (which fail in every run) would otherwise swamp the other classes.
    # Keep one row per test per distinct failure (latency excluded, it varies run to run).
    dedup_key = build_frame(raw_all).drop(columns=["log_latency_ms"]).astype(str).agg("|".join, axis=1)
    raw = raw_all.loc[~(raw_all["test_id"] + "|" + raw_all["label"] + "|" + dedup_key).duplicated()].reset_index(drop=True)
    print(f"{len(raw_all)} rows, {len(raw)} after removing repeated identical failures")
    X = build_frame(raw)
    assert not (set(X.columns) & LEAKAGE_COLUMNS), "leakage column in feature matrix"
    y = raw["label"].to_numpy()
    groups = raw["test_id"].to_numpy()

    # Hold out ~20% of test cases (one fold of five), stratified by label.
    outer = StratifiedGroupKFold(n_splits=5, shuffle=True, random_state=SEED)
    train_idx, test_idx = next(outer.split(X, y, groups))
    X_train, X_test, y_train, y_test = X.iloc[train_idx], X.iloc[test_idx], y[train_idx], y[test_idx]
    assert not set(groups[train_idx]) & set(groups[test_idx]), "a test case is in both train and test"

    inner = StratifiedGroupKFold(n_splits=4, shuffle=True, random_state=SEED)
    results = {}
    for name, (pipe, grid) in candidates().items():
        search = GridSearchCV(pipe, grid, scoring="f1_macro", cv=inner, n_jobs=-1)
        search.fit(X_train, y_train, groups=groups[train_idx])
        pred = search.predict(X_test)
        results[name] = {
            "search": search,
            "cv_macro_f1": float(search.best_score_),
            "best_params": search.best_params_,
            "test_macro_f1": float(f1_score(y_test, pred, average="macro")),
        }
        print(f"{name}: cv macro-F1 {search.best_score_:.3f}, test macro-F1 {results[name]['test_macro_f1']:.3f}, "
              f"params {search.best_params_}")

    # Choose on cross-validation only; the test set is for reporting.
    best_name = max(results, key=lambda n: results[n]["cv_macro_f1"])
    best = results[best_name]["search"].best_estimator_
    model_classes = list(best.classes_)
    proba = best.predict_proba(X_test)
    pred = np.array(model_classes)[proba.argmax(axis=1)]

    # With few test cases one held-out split is noisy, so also predict every row out-of-fold
    # (grouped 5-fold, same hyper-parameters) and report that as the more stable estimate.
    oof_cv = StratifiedGroupKFold(n_splits=5, shuffle=True, random_state=SEED + 1)
    oof_proba = cross_val_predict(clone(best), X, y, groups=groups, cv=oof_cv, method="predict_proba")
    oof_pred = np.array(model_classes)[oof_proba.argmax(axis=1)]
    oof = {
        "macro_f1": float(f1_score(y, oof_pred, average="macro")),
        "report": classification_report(y, oof_pred, labels=CLASSES, output_dict=True, zero_division=0),
        "confusion_matrix": confusion_matrix(y, oof_pred, labels=CLASSES).tolist(),
    }
    print(f"out-of-fold macro-F1 {oof['macro_f1']:.3f}")

    version = f"triage-{dt.date.today():%Y%m%d}-{best_name}"
    models_dir = HERE / "models"
    models_dir.mkdir(exist_ok=True)
    joblib.dump({"model": best, "version": version, "classes": model_classes}, models_dir / "triage_model.joblib")

    reports = HERE / "reports"
    reports.mkdir(exist_ok=True)
    calib = reliability_plot(y_test, proba, model_classes, reports / "reliability.png")
    confidence = proba.max(axis=1)
    low = confidence < 0.6
    metrics = {
        "model_version": version,
        "chosen_model": best_name,
        "rows_before_dedup": int(len(raw_all)),
        "label_counts_before_dedup": raw_all["label"].value_counts().to_dict(),
        "rows": int(len(raw)),
        "train_rows": int(len(train_idx)),
        "test_rows": int(len(test_idx)),
        "train_test_cases": int(len(set(groups[train_idx]))),
        "test_test_cases": int(len(set(groups[test_idx]))),
        "label_counts": raw["label"].value_counts().to_dict(),
        "test_label_counts": pd.Series(y_test).value_counts().to_dict(),
        "candidates": {n: {k: v for k, v in r.items() if k != "search"} for n, r in results.items()},
        "test_report": classification_report(y_test, pred, labels=CLASSES, output_dict=True, zero_division=0),
        "test_macro_f1": float(f1_score(y_test, pred, average="macro")),
        "confusion_matrix": {"labels": CLASSES,
                             "matrix": confusion_matrix(y_test, pred, labels=CLASSES).tolist()},
        "out_of_fold_all_rows": oof,
        "calibration_bins": calib,
        "brier_by_class": {c: float(brier_score_loss((y_test == c).astype(int), proba[:, i]))
                           for i, c in enumerate(model_classes)},
        "low_confidence_share": float(low.mean()),
        "accuracy_above_0_6": float((pred[~low] == y_test[~low]).mean()) if (~low).any() else None,
        "accuracy_below_0_6": float((pred[low] == y_test[low]).mean()) if low.any() else None,
        "errors": [
            {"test_id": t, "true": a, "predicted": p, "confidence": round(float(c), 3), "message": m}
            for t, a, p, c, m in zip(groups[test_idx], y_test, pred, confidence, raw["message"].iloc[test_idx])
            if a != p
        ][:40],
    }
    (reports / "metrics.json").write_text(json.dumps(metrics, indent=2, default=str))
    print(json.dumps({k: metrics[k] for k in ("model_version", "test_macro_f1", "confusion_matrix")}, indent=2))


if __name__ == "__main__":
    main()
