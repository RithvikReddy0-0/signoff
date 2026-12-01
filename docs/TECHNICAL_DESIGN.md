# SignOff — Technical Design Document

| | |
|---|---|
| Document | Technical design, UAT go-live readiness tool |
| Version | 1.0 |
| Status | Baseline for review |

## 1. Business context

Enterprise go-lives (ERP, order-to-cash, billing) end in a user acceptance test (UAT) phase. Three problems recur:

1. **Test design is slow.** Business analysts write requirements; consultants then translate every acceptance criterion into executable tests by hand.
2. **Failures are noisy.** A failed test may be a real defect, a badly written test or a flaky environment. Triaging them by hand takes a large share of every UAT cycle, and environment noise often delays go-live decisions.
3. **The go/no-go call is subjective.** Exit criteria exist on paper, but the decision is often made in a meeting from a spreadsheet, without a record of which rules were applied.

SignOff addresses all three: it drafts tests from requirements, has a person approve them, runs them, classifies each failure, and applies agreed exit criteria in the database to produce an auditable GO / CONDITIONAL GO / NO GO.

## 2. Scope

**In scope**
- Loading requirements with priorities (P1–P3) and acceptance criteria.
- Drafting tests with an LLM, validating them against a schema, and a human approval step.
- Running approved tests against a REST system, with dependency ordering and one retry.
- Classifying failures (DEFECT / BAD_TEST / ENVIRONMENT) with a trained model and human override.
- Data-driven exit criteria and an audited verdict per run, re-evaluated nightly.
- A stakeholder dashboard: coverage, results, verdict, blockers, requirements traceability matrix (RTM).

**Out of scope**
- User management and single sign-on (reviewer names are typed in; see risks).
- Non-REST interfaces (UI automation, file or queue interfaces). The step-runner design allows them later.
- Defect tracking integration (Jira, ServiceNow). Blockers are listed, not raised as tickets.
- Performance or security testing.

## 3. Architecture

```mermaid
flowchart LR
    REQ[requirements.md] --> ENG
    subgraph ENG[SignOff engine - Spring Boot]
        GEN[Test generator] --> REV[Review UI]
        REV --> RUN[Test runner]
        RUN --> TRI[Triage client]
        TRI --> DEC[Readiness call]
    end
    GEN <--> LLM[(LLM provider)]
    RUN <--> SUT[System under test]
    TRI <--> ML[Triage service - FastAPI]
    ENG <--> DB[(Oracle: schema, PL/SQL, views)]
    DEC --> DB
```

| Component | Technology | Responsibility |
|---|---|---|
| Engine | Java 21, Spring Boot 3, Thymeleaf | UI, test generation, run orchestration |
| Database | Oracle 23ai (Free locally, Autonomous Database in OCI) | System of record, readiness rules, verdict logic |
| Triage service | Python 3.11, scikit-learn, FastAPI | Failure classification |
| System under test | Spring Boot (demo order-to-cash API) | Stand-in for the client's system |
| LLM | Anthropic API behind `LlmClient`; OCI Generative AI stub | Drafting tests |

**Design principles**
- Business rules that decide go-live live **in the database** (PL/SQL), next to the data and the audit trail, not in application code.
- Every machine output (LLM draft, triage prediction) can be overruled by a named person, and the person always wins.
- When a component is missing or unsure, the system errs towards **not** going live: an untriaged or low-confidence failure counts as a defect.

## 4. Data model

| Table | Purpose |
|---|---|
| `requirements` | Requirement id, title, priority, description, acceptance criteria |
| `test_cases` | Test definition (JSON, `IS JSON` checked), status DRAFT/APPROVED/REJECTED, author (human or model), prompt version, approver and time |
| `test_dependencies` | Test-to-test dependencies (ordering and skip logic) |
| `test_runs` | One execution: time, bug/fault configuration, label, progress |
| `test_results` | Outcome per test per run, HTTP status, latency, failure detail (JSON), retry flag |
| `failure_triage` | Model prediction, confidence, model version, human override and who made it |
| `readiness_rules` | Versioned exit criteria per priority; one active version |
| `readiness_rules_audit` | Every change to the rules: who, when, old and new values (trigger) |
| `readiness_verdicts` | Verdict, rule set version used, JSON summary, decided by/at |

Key constraints: an APPROVED test must have an approver and approval time; at most one active rule per priority (function-based unique index); one result per test per run.

## 5. Integration points

| Interface | Direction | Protocol | Notes |
|---|---|---|---|
| System under test | Engine → SUT | REST/JSON, bearer token | 5 s timeout, one retry; harness endpoints `/__admin/*` for demo bug and fault switches |
| Triage service | Engine → service | `POST /triage`, `GET /health` | If unavailable, failures stay untriaged and count as defects |
| LLM provider | Engine → provider | Anthropic Messages API via the official SDK | Key and model from environment; responses cached on disk |
| Database | Engine → Oracle | JDBC (thin); mTLS wallet in OCI | Flyway migrations on start-up |
| Scripts | Script → engine | `GET /api/tests`, `POST /api/experiments/run`, `POST /api/runs` | Used by the triage dataset generator |

## 6. Readiness rules = UAT exit criteria

The exit criteria are rows in `readiness_rules`, not code. Default rule set `v1`:

| Priority | Max defect rate | Max open defects | Min requirement coverage |
|---|---|---|---|
| P1 (business-critical) | 0% | 0 | 100% |
| P2 (important) | 10% | 2 | 90% |
| P3 (desirable) | 25% | 5 | 70% |

`signoff_readiness.evaluate_run(run_id)`:
1. Counts only **approved** tests.
2. Classifies each failure: human override, else the model's class if its confidence is at least 0.6 **and** the priority's `auto_dismiss_allowed` flag is `Y`, else DEFECT (flagged for review). Untriaged failures are DEFECT. The flag is `N` for P1 by default (migration V6): the model may suggest, but only a named person can clear a business-critical failure. This was added after the model labelled a real P1 defect "bad test" at 88% confidence in testing.
3. Per priority: defect rate = defect failures / executed tests; open defects = defect failures; coverage = requirements with at least one approved test.
4. **NO_GO** if any P1 rule is breached; **CONDITIONAL_GO** if only P2/P3 rules are breached; **GO** otherwise.
5. Stores the verdict with the rule set version and a JSON summary. BAD_TEST and ENVIRONMENT failures are reported separately as "needs attention".

A nightly `DBMS_SCHEDULER` job re-evaluates the latest completed run, so a morning dashboard reflects any rule changes or overrides made the day before.

## 7. How a client configures it

1. **Requirements:** replace `requirements/requirements.md` (same headings: id, priority, description, acceptance criteria). They are loaded on start-up.
2. **System connection:** set `SUT_BASE_URL` and the client credentials. For a client system without the demo harness endpoints, runs work as long as tests do not rely on `/__admin`.
3. **Exit criteria:** insert a new rule set version (for example `v2`), deactivate `v1`, activate `v2`. The audit trigger records who changed what.
   ```sql
   INSERT INTO readiness_rules VALUES ('v2', 'P2', 5, 1, 95, 'N');
   -- ...one row per priority, then switch:
   UPDATE readiness_rules SET active_flag = CASE rule_set_version WHEN 'v2' THEN 'Y' ELSE 'N' END;
   ```
4. **Hand-written tests:** add JSON files to `engine/fixtures/`; they are loaded as approved.
5. **LLM provider:** `LLM_PROVIDER`, `LLM_MODEL`, and the provider's key. Optional: the tool works fully without it.
6. **Triage model:** retrain on the client's own failures (`triage/generate_dataset.py`, `train.py`) once enough labelled history exists.

## 8. Assumptions

- Requirements are written with numbered acceptance criteria and a priority.
- The system under test is reachable over HTTP from the engine, and test data can be created freely in the UAT environment.
- A test run is short enough to finish in one go (minutes, not hours).
- Reviewers are trusted users of an internal tool.

## 9. Risks and mitigations

| Risk | Impact | Mitigation |
|---|---|---|
| LLM drafts tests with invented expectations | False failures, wasted triage | Schema validation, human approval before a test counts, eval of false-failure rate per prompt version |
| Triage model misclassifies a defect as environment | A real defect slips past the go-live gate | Confidence threshold (below 0.6 counts as defect), human override, BAD_TEST/ENVIRONMENT listed on the verdict page |
| Training data is synthetic (seeded bugs and mutated tests) | Model may not transfer to a real client's failures | Retrain on the client's labelled history; report states the limitation |
| No authentication on the UI | Anyone with network access can approve tests | Out of scope for the demo; restrict by network (security list allows one IP); add SSO before real use |
| Exit criteria changed to force a GO | Governance failure | Audit trigger on `readiness_rules`; verdict stores the rule set version |
| LLM data leaving the tenancy | Compliance | Provider behind an interface; OCI Generative AI client is the intended option for clients who require it |
