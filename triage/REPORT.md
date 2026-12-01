# Failure triage model: report

Classifies a failed test result as **DEFECT** (the system is wrong), **BAD_TEST** (the test is wrong) or
**ENVIRONMENT** (the test environment misbehaved). All numbers below are rendered by `report_tables.py`
from `reports/metrics.json`, which `train.py` writes.

## Summary

The model is **not good enough to be trusted on its own, especially for DEFECT**, and the readiness rules are
built so that this does not make a release look better than it is:

- Out-of-fold over every test case it reaches macro-F1 0.46. It separates ENVIRONMENT failures reasonably
  (recall 0.73) and recognises most BAD_TEST failures, but it finds only 13 of 112 DEFECT failures.
- It is over-confident: on the held-out set, predictions above 0.9 confidence were right about half the time.
- Consequence for go-live: a real defect can be labelled BAD_TEST with high confidence and drop out of the
  defect count. The human-override step and the "needs attention" list on the verdict page are therefore part
  of the control, not optional extras. See "What this means for the product" below.

## Results

Model version: `triage-20261201-gradient_boosting`

### Data used
- 22365 labelled failures generated; 1072 remain after removing repeated identical failures of the same test.
- Label counts after de-duplication: {'BAD_TEST': 783, 'ENVIRONMENT': 177, 'DEFECT': 112}
- Held-out test set: 39 rows from 4 test cases; training: 1033 rows from 81 test cases.

### Model selection (grouped cross-validation on the training set)
| Model | CV macro-F1 | Held-out macro-F1 | Best parameters |
|---|---|---|---|
| logistic_regression | 0.364 | 0.401 | `{'model__C': 1.0}` |
| gradient_boosting | 0.462 | 0.312 | `{'model__learning_rate': 0.1, 'model__max_depth': None, 'model__max_iter': 150}` |

Chosen by CV macro-F1: **gradient_boosting**.

### Out-of-fold, all 1072 rows (grouped 5-fold, every test case predicted once)
Macro-F1: **0.464**

| Class | Precision | Recall | F1 | Support |
|---|---|---|---|---|
| DEFECT | 0.07 | 0.12 | 0.09 | 112 |
| BAD_TEST | 0.81 | 0.64 | 0.71 | 783 |
| ENVIRONMENT | 0.50 | 0.73 | 0.59 | 177 |

| true \ predicted | DEFECT | BAD_TEST | ENVIRONMENT |
|---|---|---|---|
| DEFECT | 13 | 86 | 13 |
| BAD_TEST | 164 | 502 | 117 |
| ENVIRONMENT | 13 | 35 | 129 |

### Held-out test set (39 rows)
Macro-F1: **0.312**

| Class | Precision | Recall | F1 | Support |
|---|---|---|---|---|
| DEFECT | 0.00 | 0.00 | 0.00 | 5 |
| BAD_TEST | 0.53 | 0.35 | 0.42 | 23 |
| ENVIRONMENT | 0.40 | 0.73 | 0.52 | 11 |

| true \ predicted | DEFECT | BAD_TEST | ENVIRONMENT |
|---|---|---|---|
| DEFECT | 0 | 4 | 1 |
| BAD_TEST | 4 | 8 | 11 |
| ENVIRONMENT | 0 | 3 | 8 |

### Calibration (held-out set, confidence of the predicted class)
| Confidence bin | Predictions | Mean confidence | Share correct |
|---|---|---|---|
| 0.3-0.4 | 1 | 0.35 | 0.00 |
| 0.4-0.5 | 6 | 0.44 | 0.17 |
| 0.5-0.6 | 2 | 0.56 | 0.50 |
| 0.6-0.7 | 2 | 0.68 | 0.50 |
| 0.7-0.8 | 5 | 0.73 | 0.00 |
| 0.8-0.9 | 7 | 0.84 | 0.57 |
| 0.9-1.0 | 16 | 0.98 | 0.56 |

- Share of held-out predictions below the 0.6 review threshold: 0.23
- Accuracy at or above 0.6: 0.47; below 0.6: 0.22
- Brier score per class (lower is better): BAD_TEST 0.415, DEFECT 0.181, ENVIRONMENT 0.225

![Reliability plot](reports/reliability.png)


## Where the model fails, and why

1. **DEFECT and BAD_TEST often leave identical evidence.** Bug B08 (status 200 instead of 201) and a mutant test
   that wrongly expects 201 where the API returns 200 produce the same failure: STATUS, `2xx->2xx`,
   "Expected HTTP 201 but got 200". Nothing in a single failure says which side is wrong. In `metrics.json`'s
   error list, `T-ORDER-INVALID-QTY` (a real defect, B06) is predicted BAD_TEST at 0.999 confidence.
2. **The only feature that would separate them is forbidden.** "Does this test also fail on a clean build?" is
   exactly the BAD_TEST labelling rule, so the leakage rule correctly keeps it out. In practice the useful signal
   is history (has this test ever passed?), which a later version could add as a feature computed only from
   *earlier* runs.
3. **Few distinct tests.** There are 17 approved tests, so only 14 distinct tests ever produce a DEFECT. A grouped
   split leaves very few DEFECT test cases to learn from or to test on, and the held-out set (4 test cases,
   39 rows) is too small to trust on its own. The out-of-fold numbers are the better estimate.
4. **Label noise from the labelling rules.** A mutant that fails on a clean build is labelled BAD_TEST in every run,
   even when this particular failure was a 503 or an expired token. Several "errors" in the list (BAD_TEST predicted
   ENVIRONMENT for "got 503 (SERVICE_UNAVAILABLE)") are arguably the model being right and the label being wrong.
5. **ENVIRONMENT is the easiest class** because faults leave distinctive marks: 503s, `TOKEN_EXPIRED`, timeouts,
   and `retry_passed`.

## What this means for the product

**Change made because of this report (migration V6):** P1 failures can no longer be dismissed by the model at any
confidence. They count as DEFECT and are flagged for review until a named person overrides them (exit-criteria flag
`auto_dismiss_allowed = 'N'` for P1, audited). With it, the B02 end-to-end run is NO_GO again.

- The readiness package treats confidence below 0.6 as DEFECT and flags it for review. With this model about a
  quarter of held-out predictions fall below 0.6, but many wrong predictions are above it, so the threshold alone
  does not catch them.
- Recommendation before real use: (a) collect labelled failures from real UAT cycles (human overrides are exactly
  such labels); (b) add run-history features computed from earlier runs only; (c) recalibrate probabilities
  (for example isotonic calibration) and re-check the 0.6 threshold on the reliability plot; (d) until then, have a
  test lead review every P1 failure the model does not call DEFECT.

## Method

- Data: `data/failures.parquet`, described in [DATA.md](DATA.md). Repeated identical failures of the same test are
  collapsed to one row before training (22,365 rows became 1,072), otherwise the 68 always-failing mutants swamp
  everything else.
- Split: `StratifiedGroupKFold` grouped by `test_id`, one fold of five held out, so no test case is in both
  training and test (asserted in `train.py`).
- Models: logistic regression (standardised features, balanced class weights, C in {0.1, 1, 10}) and
  `HistGradientBoostingClassifier` (balanced, learning rate {0.05, 0.1}, depth {3, unlimited}), tuned with
  grouped 4-fold CV on macro-F1. The winner by CV is evaluated once on the held-out set, then also out-of-fold
  over all rows with grouped 5-fold CV.
- Features: [FEATURES.md](FEATURES.md). Leakage columns are excluded and checked by `tests/test_features.py`.
- Reproduce: `python generate_dataset.py --runs 320 --seed 7` (needs the engine and SUT running), then
  `python train.py` and `python report_tables.py`.