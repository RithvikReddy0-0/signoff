"""Renders the numeric tables of REPORT.md from reports/metrics.json, so no number is typed by hand.

Usage:  python report_tables.py   ->  reports/report_tables.md
"""
import json
from pathlib import Path

HERE = Path(__file__).parent
CLASSES = ["DEFECT", "BAD_TEST", "ENVIRONMENT"]


def per_class(report: dict) -> str:
    lines = ["| Class | Precision | Recall | F1 | Support |", "|---|---|---|---|---|"]
    for c in CLASSES:
        r = report[c]
        lines.append(f"| {c} | {r['precision']:.2f} | {r['recall']:.2f} | {r['f1-score']:.2f} | {int(r['support'])} |")
    return "\n".join(lines)


def confusion(matrix: list) -> str:
    lines = ["| true \\ predicted | " + " | ".join(CLASSES) + " |", "|---|---|---|---|"]
    for c, row in zip(CLASSES, matrix):
        lines.append(f"| {c} | " + " | ".join(str(v) for v in row) + " |")
    return "\n".join(lines)


def main() -> None:
    m = json.loads((HERE / "reports" / "metrics.json").read_text())
    oof = m["out_of_fold_all_rows"]
    out = [
        f"Model version: `{m['model_version']}`",
        "",
        "### Data used",
        f"- {m['rows_before_dedup']} labelled failures generated; {m['rows']} remain after removing repeated identical failures of the same test.",
        f"- Label counts after de-duplication: {m['label_counts']}",
        f"- Held-out test set: {m['test_rows']} rows from {m['test_test_cases']} test cases; training: {m['train_rows']} rows from {m['train_test_cases']} test cases.",
        "",
        "### Model selection (grouped cross-validation on the training set)",
        "| Model | CV macro-F1 | Held-out macro-F1 | Best parameters |",
        "|---|---|---|---|",
    ]
    for name, c in m["candidates"].items():
        out.append(f"| {name} | {c['cv_macro_f1']:.3f} | {c['test_macro_f1']:.3f} | `{c['best_params']}` |")
    out += [
        "",
        f"Chosen by CV macro-F1: **{m['chosen_model']}**.",
        "",
        f"### Out-of-fold, all {m['rows']} rows (grouped 5-fold, every test case predicted once)",
        f"Macro-F1: **{oof['macro_f1']:.3f}**",
        "",
        per_class(oof["report"]),
        "",
        confusion(oof["confusion_matrix"]),
        "",
        f"### Held-out test set ({m['test_rows']} rows)",
        f"Macro-F1: **{m['test_macro_f1']:.3f}**",
        "",
        per_class(m["test_report"]),
        "",
        confusion(m["confusion_matrix"]["matrix"]),
        "",
        "### Calibration (held-out set, confidence of the predicted class)",
        "| Confidence bin | Predictions | Mean confidence | Share correct |",
        "|---|---|---|---|",
    ]
    for b in m["calibration_bins"]:
        out.append(f"| {b['bin']} | {b['count']} | {b['mean_confidence']:.2f} | {b['accuracy']:.2f} |")
    out += [
        "",
        f"- Share of held-out predictions below the 0.6 review threshold: {m['low_confidence_share']:.2f}",
        f"- Accuracy at or above 0.6: {m['accuracy_above_0_6']:.2f}; below 0.6: {m['accuracy_below_0_6']:.2f}",
        "- Brier score per class (lower is better): "
        + ", ".join(f"{k} {v:.3f}" for k, v in m["brier_by_class"].items()),
        "",
        "![Reliability plot](reports/reliability.png)",
    ]
    (HERE / "reports" / "report_tables.md").write_text("\n".join(out) + "\n")
    print("\n".join(out))


if __name__ == "__main__":
    main()
