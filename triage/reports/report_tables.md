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
