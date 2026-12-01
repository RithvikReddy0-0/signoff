-- =============================================================================
-- SignOff core schema.
-- Naming: plural table names, <table>_pk / _fk / _ck for constraints so an
-- ORA- error message tells you immediately which rule was broken.
-- Flags are VARCHAR2(1) 'Y'/'N' so the schema also runs on Oracle 19c.
-- =============================================================================

CREATE TABLE requirements (
    id                  VARCHAR2(20)   NOT NULL,
    title               VARCHAR2(200)  NOT NULL,
    priority            VARCHAR2(2)    NOT NULL,
    description         VARCHAR2(4000),
    acceptance_criteria CLOB,
    loaded_at           TIMESTAMP      DEFAULT SYSTIMESTAMP NOT NULL,
    CONSTRAINT requirements_pk PRIMARY KEY (id),
    CONSTRAINT requirements_priority_ck CHECK (priority IN ('P1', 'P2', 'P3'))
);

CREATE TABLE test_cases (
    id              VARCHAR2(80)   NOT NULL,
    requirement_id  VARCHAR2(20)   NOT NULL,
    title           VARCHAR2(300)  NOT NULL,
    definition_json CLOB           NOT NULL,
    status          VARCHAR2(10)   DEFAULT 'DRAFT' NOT NULL,
    generated_by    VARCHAR2(100)  NOT NULL,   -- 'HUMAN' or the model name
    prompt_version  VARCHAR2(20),              -- null for hand-written tests
    approved_by     VARCHAR2(100),
    approved_at     TIMESTAMP,
    created_at      TIMESTAMP      DEFAULT SYSTIMESTAMP NOT NULL,
    CONSTRAINT test_cases_pk PRIMARY KEY (id),
    CONSTRAINT test_cases_req_fk FOREIGN KEY (requirement_id) REFERENCES requirements (id),
    CONSTRAINT test_cases_json_ck CHECK (definition_json IS JSON),
    CONSTRAINT test_cases_status_ck CHECK (status IN ('DRAFT', 'APPROVED', 'REJECTED')),
    -- An approved test must say who approved it and when: that is the sign-off evidence.
    CONSTRAINT test_cases_approval_ck CHECK (
        status <> 'APPROVED' OR (approved_by IS NOT NULL AND approved_at IS NOT NULL))
);
CREATE INDEX test_cases_req_status_ix ON test_cases (requirement_id, status);

CREATE TABLE test_dependencies (
    test_id            VARCHAR2(80) NOT NULL,
    depends_on_test_id VARCHAR2(80) NOT NULL,
    CONSTRAINT test_dependencies_pk PRIMARY KEY (test_id, depends_on_test_id),
    CONSTRAINT test_dependencies_test_fk FOREIGN KEY (test_id) REFERENCES test_cases (id) ON DELETE CASCADE,
    CONSTRAINT test_dependencies_dep_fk FOREIGN KEY (depends_on_test_id) REFERENCES test_cases (id),
    CONSTRAINT test_dependencies_self_ck CHECK (test_id <> depends_on_test_id)
);
CREATE INDEX test_dependencies_dep_ix ON test_dependencies (depends_on_test_id);

CREATE TABLE test_runs (
    id                NUMBER GENERATED ALWAYS AS IDENTITY,
    started_at        TIMESTAMP     DEFAULT SYSTIMESTAMP NOT NULL,
    finished_at       TIMESTAMP,
    sut_bugs          VARCHAR2(200),
    sut_faults        VARCHAR2(400),
    environment_label VARCHAR2(100),
    status            VARCHAR2(10)  DEFAULT 'RUNNING' NOT NULL,
    total_tests       NUMBER(6)     DEFAULT 0 NOT NULL,
    completed_tests   NUMBER(6)     DEFAULT 0 NOT NULL,
    CONSTRAINT test_runs_pk PRIMARY KEY (id),
    CONSTRAINT test_runs_status_ck CHECK (status IN ('RUNNING', 'COMPLETED', 'FAILED'))
);

CREATE TABLE test_results (
    id             NUMBER GENERATED ALWAYS AS IDENTITY,
    run_id         NUMBER        NOT NULL,
    test_id        VARCHAR2(80)  NOT NULL,
    outcome        VARCHAR2(10)  NOT NULL,
    http_status    NUMBER(3),
    latency_ms     NUMBER(10),
    failure_detail CLOB,
    retry_passed   VARCHAR2(1),
    executed_at    TIMESTAMP     DEFAULT SYSTIMESTAMP NOT NULL,
    CONSTRAINT test_results_pk PRIMARY KEY (id),
    CONSTRAINT test_results_run_fk FOREIGN KEY (run_id) REFERENCES test_runs (id) ON DELETE CASCADE,
    CONSTRAINT test_results_test_fk FOREIGN KEY (test_id) REFERENCES test_cases (id),
    CONSTRAINT test_results_outcome_ck CHECK (outcome IN ('PASS', 'FAIL', 'ERROR', 'SKIPPED')),
    CONSTRAINT test_results_retry_ck CHECK (retry_passed IN ('Y', 'N')),
    CONSTRAINT test_results_detail_ck CHECK (failure_detail IS JSON),
    CONSTRAINT test_results_once_uk UNIQUE (run_id, test_id)
);
CREATE INDEX test_results_test_ix ON test_results (test_id);

CREATE TABLE failure_triage (
    result_id       NUMBER        NOT NULL,
    predicted_class VARCHAR2(12)  NOT NULL,
    confidence      NUMBER(5, 4)  NOT NULL,
    model_version   VARCHAR2(40)  NOT NULL,
    human_override  VARCHAR2(12),
    overridden_by   VARCHAR2(100),
    overridden_at   TIMESTAMP,
    triaged_at      TIMESTAMP     DEFAULT SYSTIMESTAMP NOT NULL,
    CONSTRAINT failure_triage_pk PRIMARY KEY (result_id),
    CONSTRAINT failure_triage_result_fk FOREIGN KEY (result_id) REFERENCES test_results (id) ON DELETE CASCADE,
    CONSTRAINT failure_triage_class_ck CHECK (predicted_class IN ('DEFECT', 'BAD_TEST', 'ENVIRONMENT')),
    CONSTRAINT failure_triage_override_ck CHECK (human_override IN ('DEFECT', 'BAD_TEST', 'ENVIRONMENT')),
    CONSTRAINT failure_triage_conf_ck CHECK (confidence BETWEEN 0 AND 1)
);

-- UAT exit criteria, versioned so every verdict can say which rules it was judged by.
CREATE TABLE readiness_rules (
    rule_set_version VARCHAR2(20)  NOT NULL,
    priority         VARCHAR2(2)   NOT NULL,
    max_fail_pct     NUMBER(5, 2)  NOT NULL,
    max_open_defects NUMBER(5)     NOT NULL,
    min_coverage_pct NUMBER(5, 2)  NOT NULL,
    active_flag      VARCHAR2(1)   DEFAULT 'N' NOT NULL,
    CONSTRAINT readiness_rules_pk PRIMARY KEY (rule_set_version, priority),
    CONSTRAINT readiness_rules_priority_ck CHECK (priority IN ('P1', 'P2', 'P3')),
    CONSTRAINT readiness_rules_active_ck CHECK (active_flag IN ('Y', 'N')),
    CONSTRAINT readiness_rules_pct_ck CHECK (max_fail_pct BETWEEN 0 AND 100 AND min_coverage_pct BETWEEN 0 AND 100),
    CONSTRAINT readiness_rules_defects_ck CHECK (max_open_defects >= 0)
);
-- At most one active rule per priority: the index only contains active rows.
CREATE UNIQUE INDEX readiness_rules_one_active_ux
    ON readiness_rules (CASE WHEN active_flag = 'Y' THEN priority END);

CREATE TABLE readiness_rules_audit (
    id                   NUMBER GENERATED ALWAYS AS IDENTITY,
    action               VARCHAR2(6)   NOT NULL,
    changed_by           VARCHAR2(128) NOT NULL,
    changed_at           TIMESTAMP     DEFAULT SYSTIMESTAMP NOT NULL,
    rule_set_version     VARCHAR2(20)  NOT NULL,
    priority             VARCHAR2(2)   NOT NULL,
    old_max_fail_pct     NUMBER(5, 2),
    new_max_fail_pct     NUMBER(5, 2),
    old_max_open_defects NUMBER(5),
    new_max_open_defects NUMBER(5),
    old_min_coverage_pct NUMBER(5, 2),
    new_min_coverage_pct NUMBER(5, 2),
    old_active_flag      VARCHAR2(1),
    new_active_flag      VARCHAR2(1),
    CONSTRAINT readiness_rules_audit_pk PRIMARY KEY (id),
    CONSTRAINT readiness_rules_audit_action_ck CHECK (action IN ('INSERT', 'UPDATE', 'DELETE'))
);

CREATE TABLE readiness_verdicts (
    id               NUMBER GENERATED ALWAYS AS IDENTITY,
    run_id           NUMBER        NOT NULL,
    verdict          VARCHAR2(15)  NOT NULL,
    rule_set_version VARCHAR2(20)  NOT NULL,
    summary_json     CLOB          NOT NULL,
    decided_at       TIMESTAMP     DEFAULT SYSTIMESTAMP NOT NULL,
    decided_by       VARCHAR2(128) DEFAULT SYS_CONTEXT('USERENV', 'SESSION_USER') NOT NULL,
    CONSTRAINT readiness_verdicts_pk PRIMARY KEY (id),
    CONSTRAINT readiness_verdicts_run_fk FOREIGN KEY (run_id) REFERENCES test_runs (id) ON DELETE CASCADE,
    CONSTRAINT readiness_verdicts_verdict_ck CHECK (verdict IN ('GO', 'CONDITIONAL_GO', 'NO_GO')),
    CONSTRAINT readiness_verdicts_json_ck CHECK (summary_json IS JSON)
);
CREATE INDEX readiness_verdicts_run_ix ON readiness_verdicts (run_id, decided_at);
