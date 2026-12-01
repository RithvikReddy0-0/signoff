# Prompt evaluation report

**Status: not run yet.** No numbers are reported here because the eval has not been executed against a real model.

Running it calls a paid API (Anthropic Messages API, billed per token, separate from any Claude.ai subscription). It was deliberately not run while building the project. Everything needed is in place and tested:

- three prompt versions in `eval/prompts/` (`v1` zero-shot, `v2` few-shot with two approved example tests, `v3` few-shot plus a negative or boundary test per acceptance criterion);
- `TestGenerator`: JSON Schema validation, up to 2 retries with the validation errors fed back, token logging, and an on-disk cache (`eval/cache/<version>/<REQ>.json`) so a rerun costs nothing;
- `EvalHarness`: generates for all 15 requirements, runs the tests on the clean SUT and once per seeded bug, and writes `eval/results/metrics.json` and `eval/results/metrics_table.md`.

Unit tests cover the retry, cache and validation logic with a scripted fake model (`TestGeneratorTest`).

## How to produce the real report

```powershell
# 1. put ANTHROPIC_API_KEY=... in your environment (never commit it)
./mvnw package -DskipTests
./eval/run_eval.ps1            # or ./eval/run_eval.sh on Linux/macOS
```

Then copy `eval/results/metrics_table.md` into this file, commit `eval/results/` and `eval/cache/`, and write the analysis from those numbers.

## Metric definitions

| Metric | Definition |
|---|---|
| Bug detection rate | Share of the 12 seeded bugs where at least one generated test passes on the clean SUT and fails with only that bug switched on. Tests that already fail on the clean SUT are excluded, so a broken test cannot "detect" every bug. |
| False failure rate | Share of valid generated tests that fail on the clean SUT, meaning the model invented an expectation. |
| AC coverage | Share of the requirements' acceptance criteria listed in `covers_ac` of at least one valid test (invented AC ids are ignored). |
| Cost | Input and output tokens of every attempt (including retries) times the model's published price per million tokens. |
| Generation time | Sum of model response times across requirements. |