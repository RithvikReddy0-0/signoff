# Triage features

Each failed test result becomes one row. All features come from what the test runner observed
(the `failure_detail` JSON plus outcome and retry flag). They are built by `features.build_frame`,
which is shared by training and the FastAPI service.

| Feature | Type | Built from | Why it helps |
|---|---|---|---|
| `assertion_type` | category | which check failed: STATUS, JSON_EQUALS, JSON_EXISTS, JSON_MATCHES, STATE_COUNT, TIMEOUT, CONNECTION_ERROR, AUTH_SETUP, VARIABLE | Timeouts and auth-setup failures point to the environment; value checks point to defects or bad tests. |
| `expected_status_class` | category | expected HTTP status, as 2xx/4xx/5xx/none | |
| `actual_status_class` | category | received HTTP status, as 2xx/4xx/5xx/none | A 5xx (503) is rarely a business defect in this system. |
| `status_pair` | category | expected class -> actual class, e.g. `2xx->4xx` | The combination is more telling than either side alone. |
| `diff_kind` | category | MISSING (expected field absent), EXTRA (field present that should not be), VALUE_MISMATCH, NONE | An invented field is a typical bad-test symptom. |
| `log_numeric_diff`, `has_numeric_diff` | number, flag | log(1 + abs(actual - expected)) when both values are numbers | Rounding defects differ by 0.01, pricing defects by a few units. |
| `log_latency_ms` | number | log(1 + step latency in ms) | Slow responses come with latency faults. |
| `timeout` | flag | the 5 s client timeout fired | |
| `retry_passed` | flag | the single retry passed | A failure that goes away on retry is usually environmental. |
| `step_index` | number | position of the failing step in the test | Auth setup and early steps fail for different reasons than late assertions. |
| `endpoint` | category | path template with variables replaced, e.g. `/orders/{orderId}/status` | |
| `method` | category | GET or POST | |
| `outcome` | category | FAIL (an assertion failed) or ERROR (no response to check) | |
| `step_type` | category | rest or db_state | |
| `error_code` | category | the API's own error code in the response, e.g. TOKEN_EXPIRED, SERVICE_UNAVAILABLE, CREDIT_LIMIT_EXCEEDED | |
| `text` | TF-IDF (150 terms, 1-2 word n-grams, words only) | the failure message plus the error code | Captures wording such as "token has expired" or "unknown discount code". Numbers are dropped so order ids do not become vocabulary. |

## Not features (leakage rule)

These columns exist in `data/failures.parquet` only to audit how labels were produced.
They are listed in `features.LEAKAGE_COLUMNS` and `tests/test_features.py` fails if any of them
reaches the feature matrix:

- `label`: the answer.
- `bugs`, `faults`: which bugs and faults were switched on. In production nobody knows this; it is exactly what triage has to infer.
- `fails_on_clean`: whether the test fails on a clean build. This is the rule that defines BAD_TEST.
- `source` (approved, draft or mutant) and `run_index`: how the row was generated.
- `test_id`: used only to group the train/test split so a test case is never in both sets.
