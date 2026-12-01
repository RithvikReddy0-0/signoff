-- =============================================================================
-- V6: the triage model may no longer dismiss P1 failures on its own.
--
-- Finding from Phase 4: the model labelled a real P1 defect (bug B02) as BAD_TEST
-- with 88% confidence, which turned a NO_GO into a GO. New exit-criteria flag
-- readiness_rules.auto_dismiss_allowed: where it is 'N', a failure stays a DEFECT
-- (and is flagged for review) unless a named person overrides it.
-- Default: 'N' for P1, 'Y' for P2/P3. Changing it is audited like any other rule.
-- The package and view below replace the V3 versions (same logic plus this flag).
-- =============================================================================

ALTER TABLE readiness_rules ADD (
    auto_dismiss_allowed VARCHAR2(1) DEFAULT 'Y' NOT NULL
        CONSTRAINT readiness_rules_dismiss_ck CHECK (auto_dismiss_allowed IN ('Y', 'N'))
);

ALTER TABLE readiness_rules_audit ADD (
    old_auto_dismiss_allowed VARCHAR2(1),
    new_auto_dismiss_allowed VARCHAR2(1)
);

CREATE OR REPLACE TRIGGER readiness_rules_audit_trg
    AFTER INSERT OR UPDATE OR DELETE ON readiness_rules
    FOR EACH ROW
DECLARE
    l_who    VARCHAR2(128) := NVL(SYS_CONTEXT('USERENV', 'CLIENT_IDENTIFIER'),
                                  SYS_CONTEXT('USERENV', 'SESSION_USER'));
    l_action VARCHAR2(6);
BEGIN
    -- INSERTING / UPDATING are PL/SQL predicates, so they are evaluated here, not inside the INSERT.
    l_action := CASE WHEN INSERTING THEN 'INSERT' WHEN UPDATING THEN 'UPDATE' ELSE 'DELETE' END;

    INSERT INTO readiness_rules_audit (
        action, changed_by, rule_set_version, priority,
        old_max_fail_pct, new_max_fail_pct,
        old_max_open_defects, new_max_open_defects,
        old_min_coverage_pct, new_min_coverage_pct,
        old_active_flag, new_active_flag,
        old_auto_dismiss_allowed, new_auto_dismiss_allowed)
    VALUES (
        l_action,
        l_who,
        NVL(:NEW.rule_set_version, :OLD.rule_set_version),
        NVL(:NEW.priority, :OLD.priority),
        :OLD.max_fail_pct, :NEW.max_fail_pct,
        :OLD.max_open_defects, :NEW.max_open_defects,
        :OLD.min_coverage_pct, :NEW.min_coverage_pct,
        :OLD.active_flag, :NEW.active_flag,
        :OLD.auto_dismiss_allowed, :NEW.auto_dismiss_allowed);
END;
/

UPDATE readiness_rules SET auto_dismiss_allowed = 'N' WHERE priority = 'P1';

CREATE OR REPLACE PACKAGE signoff_readiness AS

    -- Triage predictions below this confidence are not trusted: they count as DEFECT
    -- (the conservative choice) and are flagged for a human to review.
    c_low_confidence CONSTANT NUMBER := 0.6;

    -- Application error codes raised by this package.
    c_err_run_not_found   CONSTANT PLS_INTEGER := -20001;
    c_err_no_active_rules CONSTANT PLS_INTEGER := -20002;
    c_err_no_results      CONSTANT PLS_INTEGER := -20003;
    c_err_mixed_rules     CONSTANT PLS_INTEGER := -20004;

    -- Computes, stores and returns the id of a verdict (GO / CONDITIONAL_GO / NO_GO) for a run.
    -- Does not commit: the caller owns the transaction.
    FUNCTION evaluate_run(p_run_id NUMBER) RETURN NUMBER;

    -- Failures that count against go-live (effective class DEFECT), most important first.
    PROCEDURE get_blockers(p_run_id NUMBER, p_cursor OUT SYS_REFCURSOR);

    -- Share of requirements of a priority that have at least one APPROVED test (0-100).
    FUNCTION coverage_pct(p_priority VARCHAR2) RETURN NUMBER;

    -- The class a failure is judged by: human override > confident prediction > DEFECT.
    -- p_auto_dismiss = 'N' (P1 by default) means the model may never move a failure out of
    -- DEFECT on its own: only a named person can, with an override.
    FUNCTION effective_class(p_predicted VARCHAR2, p_confidence NUMBER, p_override VARCHAR2,
                             p_auto_dismiss VARCHAR2 DEFAULT 'Y')
        RETURN VARCHAR2 DETERMINISTIC;

    -- 'Y' when nobody has overridden the class and the model was missing, unsure, or (where
    -- auto-dismiss is not allowed) said the failure is not a defect.
    FUNCTION needs_review(p_predicted VARCHAR2, p_confidence NUMBER, p_override VARCHAR2,
                             p_auto_dismiss VARCHAR2 DEFAULT 'Y')
        RETURN VARCHAR2 DETERMINISTIC;

    -- Entry point for the nightly DBMS_SCHEDULER job: re-evaluates the latest completed run.
    PROCEDURE evaluate_latest_run;

END signoff_readiness;
/

-- One row per result of an APPROVED test, with the class used for the verdict.
-- Only failures (FAIL / ERROR) get a class; passes and skips have NULL.
CREATE OR REPLACE VIEW v_result_classification AS
SELECT r.id            AS result_id,
       r.run_id,
       r.test_id,
       t.title         AS test_title,
       t.requirement_id,
       q.title         AS requirement_title,
       q.priority,
       r.outcome,
       r.http_status,
       r.retry_passed,
       f.predicted_class,
       f.confidence,
       f.human_override,
       CASE WHEN r.outcome IN ('FAIL', 'ERROR')
            THEN signoff_readiness.effective_class(f.predicted_class, f.confidence, f.human_override,
                                                  NVL(rr.auto_dismiss_allowed, 'Y'))
       END             AS effective_class,
       CASE WHEN r.outcome IN ('FAIL', 'ERROR')
            THEN signoff_readiness.needs_review(f.predicted_class, f.confidence, f.human_override,
                                               NVL(rr.auto_dismiss_allowed, 'Y'))
            ELSE 'N'
       END             AS needs_review,
       NVL(rr.auto_dismiss_allowed, 'Y') AS auto_dismiss_allowed
FROM   test_results r
JOIN   test_cases t        ON t.id = r.test_id
JOIN   requirements q      ON q.id = t.requirement_id
LEFT JOIN failure_triage f ON f.result_id = r.id
LEFT JOIN readiness_rules rr ON rr.priority = q.priority AND rr.active_flag = 'Y'
WHERE  t.status = 'APPROVED';

CREATE OR REPLACE PACKAGE BODY signoff_readiness AS

    TYPE t_priority_stat IS RECORD (
        priority         readiness_rules.priority%TYPE,
        max_fail_pct     readiness_rules.max_fail_pct%TYPE,
        max_open_defects readiness_rules.max_open_defects%TYPE,
        min_coverage_pct readiness_rules.min_coverage_pct%TYPE,
        executed         PLS_INTEGER,
        passed           PLS_INTEGER,
        defects          PLS_INTEGER,
        bad_tests        PLS_INTEGER,
        environment      PLS_INTEGER,
        skipped          PLS_INTEGER,
        needs_review     PLS_INTEGER
    );
    TYPE t_priority_stats IS TABLE OF t_priority_stat;

    FUNCTION effective_class(p_predicted VARCHAR2, p_confidence NUMBER, p_override VARCHAR2,
                             p_auto_dismiss VARCHAR2 DEFAULT 'Y')
        RETURN VARCHAR2 DETERMINISTIC IS
    BEGIN
        IF p_override IS NOT NULL THEN
            RETURN p_override;
        ELSIF p_predicted IS NULL OR p_confidence IS NULL OR p_confidence < c_low_confidence THEN
            RETURN 'DEFECT';
        ELSIF p_auto_dismiss = 'N' THEN
            -- The model is not trusted to dismiss failures at this priority, however confident it is.
            RETURN 'DEFECT';
        END IF;
        RETURN p_predicted;
    END effective_class;

    FUNCTION needs_review(p_predicted VARCHAR2, p_confidence NUMBER, p_override VARCHAR2,
                             p_auto_dismiss VARCHAR2 DEFAULT 'Y')
        RETURN VARCHAR2 DETERMINISTIC IS
    BEGIN
        IF p_override IS NULL
           AND (p_predicted IS NULL OR p_confidence IS NULL OR p_confidence < c_low_confidence
                OR (p_auto_dismiss = 'N' AND p_predicted <> 'DEFECT')) THEN
            RETURN 'Y';
        END IF;
        RETURN 'N';
    END needs_review;

    FUNCTION coverage_pct(p_priority VARCHAR2) RETURN NUMBER IS
        l_total   PLS_INTEGER;
        l_covered PLS_INTEGER;
    BEGIN
        SELECT COUNT(*),
               COUNT(CASE WHEN EXISTS (SELECT 1 FROM test_cases t
                                       WHERE t.requirement_id = q.id AND t.status = 'APPROVED')
                          THEN 1 END)
        INTO   l_total, l_covered
        FROM   requirements q
        WHERE  q.priority = p_priority;

        -- No requirements at this priority means nothing is left uncovered.
        IF l_total = 0 THEN
            RETURN 100;
        END IF;
        RETURN ROUND(100 * l_covered / l_total, 2);
    END coverage_pct;

    FUNCTION active_rule_version RETURN VARCHAR2 IS
        l_version readiness_rules.rule_set_version%TYPE;
    BEGIN
        SELECT DISTINCT rule_set_version INTO l_version
        FROM   readiness_rules
        WHERE  active_flag = 'Y';
        RETURN l_version;
    EXCEPTION
        WHEN NO_DATA_FOUND THEN
            RAISE_APPLICATION_ERROR(c_err_no_active_rules, 'No active readiness rule set is configured');
        WHEN TOO_MANY_ROWS THEN
            RAISE_APPLICATION_ERROR(c_err_mixed_rules,
                'Active readiness rules come from more than one rule set version');
    END active_rule_version;

    PROCEDURE check_run(p_run_id NUMBER) IS
        l_runs    PLS_INTEGER;
        l_results PLS_INTEGER;
    BEGIN
        SELECT COUNT(*) INTO l_runs FROM test_runs WHERE id = p_run_id;
        IF l_runs = 0 THEN
            RAISE_APPLICATION_ERROR(c_err_run_not_found, 'Test run ' || p_run_id || ' does not exist');
        END IF;
        SELECT COUNT(*) INTO l_results FROM test_results WHERE run_id = p_run_id;
        IF l_results = 0 THEN
            RAISE_APPLICATION_ERROR(c_err_no_results, 'Test run ' || p_run_id || ' has no results to evaluate');
        END IF;
    END check_run;

    FUNCTION evaluate_run(p_run_id NUMBER) RETURN NUMBER IS
        l_version      readiness_rules.rule_set_version%TYPE;
        l_stats        t_priority_stats;
        l_fail_pct     NUMBER;
        l_coverage     NUMBER;
        l_breaches     JSON_ARRAY_T;
        l_p1_breached  BOOLEAN := FALSE;
        l_any_breached BOOLEAN := FALSE;
        l_verdict      readiness_verdicts.verdict%TYPE;
        l_summary      JSON_OBJECT_T := JSON_OBJECT_T();
        l_priorities   JSON_ARRAY_T := JSON_ARRAY_T();
        l_entry        JSON_OBJECT_T;
        l_attention    PLS_INTEGER := 0;
        l_review       PLS_INTEGER := 0;
        l_summary_clob CLOB;
        l_verdict_id   readiness_verdicts.id%TYPE;
    BEGIN
        check_run(p_run_id);
        l_version := active_rule_version;

        -- One set-based query gathers every per-priority number; the loop below only applies rules.
        SELECT rr.priority, rr.max_fail_pct, rr.max_open_defects, rr.min_coverage_pct,
               NVL(SUM(CASE WHEN c.outcome <> 'SKIPPED' THEN 1 END), 0),
               NVL(SUM(CASE WHEN c.outcome = 'PASS' THEN 1 END), 0),
               NVL(SUM(CASE WHEN c.effective_class = 'DEFECT' THEN 1 END), 0),
               NVL(SUM(CASE WHEN c.effective_class = 'BAD_TEST' THEN 1 END), 0),
               NVL(SUM(CASE WHEN c.effective_class = 'ENVIRONMENT' THEN 1 END), 0),
               NVL(SUM(CASE WHEN c.outcome = 'SKIPPED' THEN 1 END), 0),
               NVL(SUM(CASE WHEN c.needs_review = 'Y' THEN 1 END), 0)
        BULK COLLECT INTO l_stats
        FROM   readiness_rules rr
        LEFT JOIN v_result_classification c
               ON c.priority = rr.priority AND c.run_id = p_run_id
        WHERE  rr.active_flag = 'Y'
        GROUP BY rr.priority, rr.max_fail_pct, rr.max_open_defects, rr.min_coverage_pct
        ORDER BY rr.priority;

        FOR i IN 1 .. l_stats.COUNT LOOP
            l_fail_pct := CASE WHEN l_stats(i).executed = 0 THEN 0
                               ELSE ROUND(100 * l_stats(i).defects / l_stats(i).executed, 2) END;
            l_coverage := coverage_pct(l_stats(i).priority);
            l_breaches := JSON_ARRAY_T();

            IF l_fail_pct > l_stats(i).max_fail_pct THEN
                l_breaches.append('FAIL_RATE');
            END IF;
            IF l_stats(i).defects > l_stats(i).max_open_defects THEN
                l_breaches.append('OPEN_DEFECTS');
            END IF;
            IF l_coverage < l_stats(i).min_coverage_pct THEN
                l_breaches.append('COVERAGE');
            END IF;

            IF l_breaches.get_size > 0 THEN
                l_any_breached := TRUE;
                IF l_stats(i).priority = 'P1' THEN
                    l_p1_breached := TRUE;
                END IF;
            END IF;

            l_attention := l_attention + l_stats(i).bad_tests + l_stats(i).environment;
            l_review := l_review + l_stats(i).needs_review;

            l_entry := JSON_OBJECT_T();
            l_entry.put('priority', l_stats(i).priority);
            l_entry.put('executed', l_stats(i).executed);
            l_entry.put('passed', l_stats(i).passed);
            l_entry.put('skipped', l_stats(i).skipped);
            l_entry.put('open_defects', l_stats(i).defects);
            l_entry.put('fail_pct', l_fail_pct);
            l_entry.put('coverage_pct', l_coverage);
            l_entry.put('max_fail_pct', l_stats(i).max_fail_pct);
            l_entry.put('max_open_defects', l_stats(i).max_open_defects);
            l_entry.put('min_coverage_pct', l_stats(i).min_coverage_pct);
            l_entry.put('bad_test_failures', l_stats(i).bad_tests);
            l_entry.put('environment_failures', l_stats(i).environment);
            l_entry.put('needs_review', l_stats(i).needs_review);
            l_entry.put('breaches', l_breaches);
            l_entry.put('passed_rules', l_breaches.get_size = 0);
            l_priorities.append(l_entry);
        END LOOP;

        l_verdict := CASE WHEN l_p1_breached THEN 'NO_GO'
                          WHEN l_any_breached THEN 'CONDITIONAL_GO'
                          ELSE 'GO' END;

        l_summary.put('run_id', p_run_id);
        l_summary.put('verdict', l_verdict);
        l_summary.put('rule_set_version', l_version);
        l_summary.put('priorities', l_priorities);
        l_summary.put('needs_attention_failures', l_attention);
        l_summary.put('needs_review_failures', l_review);

        -- Object methods cannot be called inside SQL, so serialise the JSON first.
        l_summary_clob := l_summary.to_clob;
        INSERT INTO readiness_verdicts (run_id, verdict, rule_set_version, summary_json)
        VALUES (p_run_id, l_verdict, l_version, l_summary_clob)
        RETURNING id INTO l_verdict_id;

        RETURN l_verdict_id;
    END evaluate_run;

    PROCEDURE get_blockers(p_run_id NUMBER, p_cursor OUT SYS_REFCURSOR) IS
    BEGIN
        check_run(p_run_id);
        OPEN p_cursor FOR
            SELECT c.priority, c.requirement_id, c.requirement_title, c.test_id, c.test_title,
                   c.outcome, c.http_status, c.predicted_class, c.confidence, c.human_override,
                   c.needs_review,
                   JSON_VALUE(r.failure_detail, '$.message' RETURNING VARCHAR2(1000)) AS failure_message
            FROM   v_result_classification c
            JOIN   test_results r ON r.id = c.result_id
            WHERE  c.run_id = p_run_id
            AND    c.effective_class = 'DEFECT'
            ORDER BY c.priority, c.requirement_id, c.test_id;
    END get_blockers;

    PROCEDURE evaluate_latest_run IS
        l_run_id     test_runs.id%TYPE;
        l_verdict_id readiness_verdicts.id%TYPE;
    BEGIN
        SELECT MAX(id) INTO l_run_id FROM test_runs WHERE status = 'COMPLETED';
        IF l_run_id IS NULL THEN
            RETURN;
        END IF;
        l_verdict_id := evaluate_run(l_run_id);
        -- Scheduler jobs run in their own session, so this is the single commit for the job.
        COMMIT;
    END evaluate_latest_run;

END signoff_readiness;
/
