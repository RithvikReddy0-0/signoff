# SignOff: UAT copilot for enterprise go-lives

SignOff helps a consultant answer the question every go-live ends with: **is the system ready?** It takes business requirements with priorities and acceptance criteria, drafts acceptance tests with an LLM, and waits for a person to approve them. It then runs the approved tests against the system under test and uses a trained model to classify each failure as a product defect, a bad test or an environment problem. Finally, an Oracle PL/SQL package applies agreed UAT exit criteria and records an audited **GO / CONDITIONAL GO / NO GO** verdict, shown on a stakeholder dashboard with a requirements traceability matrix.

## Architecture

```mermaid
flowchart LR
    REQ["requirements.md<br/>15 requirements, P1-P3"] --> LOAD
    subgraph ENGINE["Engine: Java 21 + Spring Boot 3 + Thymeleaf"]
        LOAD[Requirement loader] --> GEN[LLM test drafting<br/>schema check + retries + cache]
        GEN --> REVIEW[Human review<br/>approve / reject / edit]
        REVIEW --> RUN[Test runner<br/>Kahn ordering, skip, retry]
        RUN --> TRIAGE[Triage client]
        TRIAGE --> VERDICT[Readiness call]
    end
    GEN <--> LLM[(LLM via LlmClient)]
    RUN <--> SUT["Acme order-to-cash API<br/>12 seeded bugs, 4 fault types"]
    TRIAGE <--> ML["Triage service<br/>Python, scikit-learn, FastAPI"]
    subgraph DB["Oracle 23ai"]
        PKG["signoff_readiness package<br/>audit trigger, nightly job, views"]
    end
    VERDICT --> PKG
    ENGINE <--> DB
```

| Folder | Contents |
|---|---|
| `sut/` | System under test: order-to-cash API with bug toggles (B01–B12) and fault injection |
| `engine/` | Requirements, test generation, runner, run orchestration, UI, eval CLI |
| `db/migration/` | Flyway: schema, audit trigger, `signoff_readiness` package, analytical views, scheduler job |
| `triage/` | Dataset generation, features, training, evaluation, FastAPI service |
| `requirements/` | The 15 business requirements |
| `eval/` | Prompt versions, eval harness scripts, eval report |
| `deploy/` | Oracle Cloud (Always Free) deployment guide and compose file |
| `docs/` | Technical design document, 3-minute demo script |

## Screenshots

**Full illustrated guide (PDF): [docs/SignOff_Guide.pdf](docs/SignOff_Guide.pdf).** It covers what each part is, why it exists, a four-cycle UAT walkthrough and the project history.

| | |
|---|---|
| ![Requirements](docs/screenshots/01-requirements.png) Requirements and coverage | ![Test review](docs/screenshots/02-test-review.png) Human test approval |
| ![Runs](docs/screenshots/03-runs.png) Four UAT cycles | ![Cycle 2 results](docs/screenshots/06-cycle2-results-environment.png) Triage and human review |
| ![NO GO](docs/screenshots/05-cycle1-verdict-no-go.png) Cycle 1: not ready | ![GO](docs/screenshots/10-cycle4-verdict-go.png) Cycle 4: ready to go live |

The screenshots come from a replayed history of four UAT cycles (`docs/screenshots/story_runs.json`): NO GO, NO GO, CONDITIONAL GO after review, GO.

## Quickstart

Needs Docker. The first start downloads the Oracle Free image (several GB).

```powershell
copy .env.example .env      # set ORACLE_PASSWORD; an LLM key is optional
docker compose up --build
```

Open http://localhost:8090. Port 8090 on the host maps to the app's 8080.

Without an LLM key everything works except drafting new tests: 17 hand-written, approved tests are loaded on start-up.

Development:

```powershell
./mvnw test        # unit tests (no Docker)
./mvnw verify      # plus Oracle integration tests (Testcontainers, needs Docker)
cd triage; python -m pytest
```

## Results

**Failure triage model** (from [triage/REPORT.md](triage/REPORT.md), rendered from `triage/reports/metrics.json`): gradient boosting, macro-F1 **0.464** out-of-fold over all 85 test cases (grouped 5-fold). ENVIRONMENT recall is 0.73 and BAD_TEST recall 0.64, but **DEFECT recall is only 0.12**. The data is synthetic: 320 runs, 17 approved tests and 68 mutants, with no LLM drafts.

**Finding and fix:** in the first end-to-end check through `docker compose`, the B02 credit-limit defect (P1) was classified BAD_TEST with 88% confidence, and the run was judged GO instead of NO_GO. A failure's evidence alone often cannot tell a wrong test from a wrong system. Migration `V6` added an audited exit-criteria flag, `auto_dismiss_allowed`, set to `N` for P1: the model can no longer clear a P1 failure, only a named person can, through an override. Re-run end to end, B02 gives NO_GO again. The trade-off is that environment failures on P1 tests now need a quick human confirmation.

**LLM test generation eval:** not run yet. It calls a paid API; see [eval/REPORT.md](eval/REPORT.md) for how to run it. No numbers are reported until it has been run.

**Phase 2 acceptance** (from `EndToEndRunIT`): the approved tests on the clean SUT give **GO**, and with bug B02 (credit limit off by one, a P1 requirement) the verdict is **NO_GO**. Each of the 12 seeded bugs makes at least one approved test fail.

## More

- [docs/TECHNICAL_DESIGN.md](docs/TECHNICAL_DESIGN.md): scope, architecture, data model, exit criteria, risks
- [docs/DEMO_SCRIPT.md](docs/DEMO_SCRIPT.md): 3-minute walkthrough for a go-live stakeholder
- [deploy/OCI.md](deploy/OCI.md): Autonomous Database + compute VM, Always Free
- [triage/REPORT.md](triage/REPORT.md), [triage/DATA.md](triage/DATA.md), [triage/FEATURES.md](triage/FEATURES.md)
- [PROGRESS.md](PROGRESS.md): what was built in each phase and the decisions made
