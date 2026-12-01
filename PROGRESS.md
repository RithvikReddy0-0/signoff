# Progress

## Phase 1 — Foundations

Status: done

Built:
- Maven multi-module skeleton (`sut`, `engine`) with the Maven wrapper.
- `sut/`: Acme Order-to-Cash API with every endpoint from the spec, bug toggles B01–B12 (`SUT_BUGS` or `POST /__admin/bugs`) and fault toggles (`SUT_FAULTS` or `POST /__admin/faults`).
- SUT tests: one test per seeded bug (clean behaviour first, then the bug changes it) plus clean-behaviour and fault tests. 26 tests, all passing (`./mvnw -pl sut test`).
- `requirements/requirements.md`: 15 requirements (5 P1, 6 P2, 4 P3). Each seeded bug breaks at least one acceptance criterion.
- Flyway migrations `V1__schema.sql` (all tables) and `V2__audit_trigger_and_seed_rules.sql` (audit trigger, default rules).
- `docker-compose.yml` for Oracle Free, SUT, triage service and app.

Decisions:
- Discount codes are fixed amounts (FLAT10, FLAT50). With a percentage discount, "before tax" and "after tax" give the same total, so B01 could not be detected.
- Catalogue prices are chosen to hit edge cases: CABLE-1 at 3.75 gives tax 0.675, which separates HALF_UP from HALF_DOWN (B03).
- B12 ("server local time"): the SUT formats times in a configured server zone (`sut.server-zone`, default Asia/Kolkata). Containers run in UTC, so using the real local zone would hide the bug.
- MISSING_SEED is rolled when reference data is loaded (startup, fault change, reset), matching "missing at startup".
- TOKEN_EXPIRY issues a token that is already expired, so the next call gets `401 TOKEN_EXPIRED`.
- `test_runs` has extra `status`, `total_tests`, `completed_tests` columns so the Run page can show progress.
- The audit trigger lives in V2 with the seed rules, so the seed inserts are audited too.
- The SUT's "DB state" for `DbStateStepRunner` is a read-only endpoint, `GET /__admin/state/{entity}?field=value`, because the SUT is in-memory.
- The schema is applied by the engine's Flyway on startup; the migrations are checked against a real Oracle Free container by the Testcontainers tests in Phase 2.

## Phase 2 — Engine and PL/SQL

Status: done

Built:
- Requirements loader (`RequirementParser`, MERGE upsert) and 17 hand-written fixture tests in `engine/fixtures/` (stored as APPROVED).
- Runner: `TestStepRunner` strategy with `RestStepRunner` and `DbStateStepRunner`; `DependencyGraph` (Kahn's algorithm, cycle detection with the cycle path in the message); skip-on-dependency-failure; one retry with `retry_passed`; 5 s client timeout; `${var}` passing between steps and from dependencies.
- PL/SQL package `signoff_readiness` (`evaluate_run`, `get_blockers`, `coverage_pct`, `evaluate_latest_run`), classification view, audit trigger, nightly `DBMS_SCHEDULER` job, 4 analytical views (GROUP BY/HAVING, LAG, rolling AVG, ROW_NUMBER).
- `RunService`: configure SUT, run, batch-save results, triage, evaluate.
- Tests: 23 unit tests (graph, runner, JSON paths, variables, parser, fixture validity) and 15 Testcontainers tests on Oracle Free (GO / CONDITIONAL_GO / NO_GO, low-confidence rule, override, approved-only, audit trigger, error codes, views, scheduler job, end-to-end runs).
- Done criterion checked by `EndToEndRunIT`: clean SUT gives GO, B02 gives NO_GO with T-CREDIT-LIMIT as the only blocker, and each of the 12 bugs makes at least one fixture fail.

Decisions:
- 17 fixtures instead of "about 10": the default exit criteria need 100% P1 and 90% P2 coverage, so every P1 and P2 requirement needs an approved test before a GO is possible.
- Untriaged failures (triage service down) count as DEFECT and need review, the same as low-confidence ones.
- SKIPPED results are not in the fail-rate denominator; the failed dependency already counts.
- A test that fails then passes on retry stays FAIL with `retry_passed = Y` (triage decides), but its dependents still run.
- Testcontainers 1.21.4 (not 1.20.x): older versions cannot talk to Docker Engine 29.
- `*IT` tests need Docker and run with `./mvnw verify`; `./mvnw test` runs only the fast unit tests.

## Phase 3 — LLM test generation and eval

Status: built and unit-tested; the paid eval run is not done.

Built:
- `LlmClient` interface, `AnthropicLlmClient` (official Java SDK, model and key from the environment, refusal and max_tokens handled), `OciGenAiLlmClient` stub marked TODO.
- Three prompt strategies in `eval/prompts/` plus a shared API reference and output format.
- `TestGenerator`: schema validation, 2 retries with errors fed back, token logging, disk cache by prompt version and requirement.
- Test review page (approve with reviewer name, reject, edit; an edit returns the test to DRAFT) and the other four pages.
- `EvalHarness` CLI plus `eval/run_eval.ps1` / `.sh`. Smoke-tested end to end on a throwaway cache (not committed, not reported).
- `TestGeneratorTest`: 6 tests with a scripted fake model.

Decisions:
- The real eval was not run: it needs a paid API key, and the owner chose not to spend money. `eval/REPORT.md` says so and has no numbers.
- Added `com.anthropic:anthropic-java` (approved).
- Default model `claude-opus-5-5`, overridable with `LLM_MODEL`.
- Generated tests must be self-contained (no `depends_on`); this keeps eval runs independent of each other.
- A test "detects" a bug only if it passes on the clean SUT; otherwise a broken test would count as detecting every bug.

## Phase 4 — Triage ML

Status: built, trained and evaluated. The model is weak at DEFECT; see the limitation below.

Built:
- `generate_dataset.py`: drives the engine's `/api/experiments/run`; 320 runs with random bugs and faults; labels by the spec's rules; 22,365 labelled failures in `data/failures.parquet`, summary in `data/dataset_summary.json`, datasheet `DATA.md`.
- `features.py` (documented in `FEATURES.md`) with the leakage rule enforced by `tests/test_features.py`.
- `train.py`: grouped stratified split, logistic regression and gradient boosting with grouped CV, held-out and out-of-fold evaluation, reliability plot, versioned model `models/triage_model.joblib`. `report_tables.py` renders `REPORT.md`'s numbers.
- FastAPI service (`POST /triage`, `GET /health`), Dockerised. The engine calls it after every run; the verdict uses it with the 0.6 confidence rule and human override.
- 12 pytest tests.

Decisions and findings:
- No LLM drafts in the dataset (paid API not used); BAD_TEST examples come from 68 mutants (4 per approved test, one wrong expectation each).
- Repeated identical failures of the same test are collapsed before training (22,365 rows became 1,072), otherwise the always-failing mutants swamp the data.
- Out-of-fold macro-F1 is 0.464; DEFECT recall is 0.12. Single-failure evidence often cannot separate DEFECT from BAD_TEST, and the feature that could ("fails on a clean build") is the forbidden leakage column.
- **End-to-end through docker compose: the B02 defect was triaged BAD_TEST at 88%, so that run was judged GO instead of NO_GO.** Without triage (Phase 2 criterion) the verdict is NO_GO. This needs a decision from the owner before the tool is used for a real go-live (see README).
- The engine Docker build uses `-am` because the engine's end-to-end test depends on the `sut` module.
- Local engine host port is 8090 (8080 was taken on the development machine).

## Phase 5 — UI, deployment and docs

Status: done, except the actual OCI console steps, which the owner does.

Built:
- All five pages work end to end against the compose stack (checked: requirements, test review, runs, results and override, go/no-go with blockers, needs-attention list, RTM and defect trend).
- `deploy/OCI.md`: Always Free Autonomous Database with wallet/mTLS, schema user, Ampere VM, security list and host firewall, Docker, and exact commands. `application-oci.yml` profile and `deploy/docker-compose.oci.yml`.
- `README.md`, `docs/TECHNICAL_DESIGN.md`, `docs/DEMO_SCRIPT.md`.

Not done:
- Screenshots (placeholder in README).
- The LLM eval numbers (needs a paid API key; `eval/REPORT.md` says how to run it).

## After Phase 5 — P1 safety rule, screenshots and guide

- **Migration V6**: new exit-criteria flag `readiness_rules.auto_dismiss_allowed` (audited by the trigger). `N` for P1: the triage model cannot clear a P1 failure, only a human override can. Package and classification view updated. 3 new Oracle tests (17 in total). Through docker compose the B02 run is NO_GO again. Cost: environment failures on P1 tests need a human confirmation (the flaky-environment run stays NO_GO until reviewed).
- The verdict page's traceability table now shows the run's own results (it showed the latest result from any run).
- The results page reads "needs review" and the effective class from `v_result_classification`, so it matches the verdict exactly.
- Replayed four UAT cycles on a fresh database (`docs/screenshots/story_runs.json`): NO GO, NO GO, CONDITIONAL GO after review, GO. 10 screenshots in `docs/screenshots/`, captured with headless Edge.
- `docs/SignOff_Guide.pdf` (17 pages; source `docs/guide/SignOff_Guide.html`): the problem, the parts and why they exist, the walkthrough, the project history, honest results and a glossary.

## Interface redesign

- Restyled every screen as an "audit ledger" in the owner's Deep Field Edition style: bone paper ground (#dad9cd), near-black ink, Geist text, Geist Mono for all figures, Instrument Serif only for the wordmark and the verdict sentence. No colour in the chrome; colour only on verdicts, breached limits and the selected run.
- Style dealt by the design skill: "achromatic ledger" (seed 2116349416, `.taste-skill/direction.json`), open-plane shell with a labelled sidebar.
- Runs is now the home screen: latest verdict first, "the road to go-live" cycle strip, all runs, start a run.
- New signature element "the gate": per priority, defect rate and coverage bars with a tick at the agreed limit.
- Verdict page: traceability table with a sticky right rail (blockers, needs attention, defects by run). Results: summary strip and a one-line decision form per failure. Test review: steps shown as readable lines, not raw JSON.
- Phone layouts: folded navigation, gate and results as stacked cards, no sideways scrolling.
- Design inspector: 0 FAIL on all five screens at 1440, 768 and 390 px. Remaining warnings defended: three typefaces (serif and mono each have one job) and sticky right rails beside long tables.
- Screenshots and `docs/SignOff_Guide.pdf` regenerated from the new design.
