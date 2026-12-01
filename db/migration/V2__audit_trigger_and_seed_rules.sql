-- =============================================================================
-- The only trigger in the schema: it records every change to the UAT exit
-- criteria. No business logic lives in triggers; it only writes history.
-- =============================================================================

CREATE OR REPLACE TRIGGER readiness_rules_audit_trg
    AFTER INSERT OR UPDATE OR DELETE ON readiness_rules
    FOR EACH ROW
DECLARE
    -- Prefer the application user set by the engine (DBMS_SESSION.SET_IDENTIFIER),
    -- fall back to the database account.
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
        old_active_flag, new_active_flag)
    VALUES (
        l_action,
        l_who,
        NVL(:NEW.rule_set_version, :OLD.rule_set_version),
        NVL(:NEW.priority, :OLD.priority),
        :OLD.max_fail_pct, :NEW.max_fail_pct,
        :OLD.max_open_defects, :NEW.max_open_defects,
        :OLD.min_coverage_pct, :NEW.min_coverage_pct,
        :OLD.active_flag, :NEW.active_flag);
END;
/

-- Default exit criteria (rule set v1):
--   P1: no failures, no open defects, every requirement covered
--   P2: up to 10% failures, 2 open defects, 90% coverage
--   P3: up to 25% failures, 5 open defects, 70% coverage
INSERT INTO readiness_rules (rule_set_version, priority, max_fail_pct, max_open_defects, min_coverage_pct, active_flag)
VALUES ('v1', 'P1', 0, 0, 100, 'Y');
INSERT INTO readiness_rules (rule_set_version, priority, max_fail_pct, max_open_defects, min_coverage_pct, active_flag)
VALUES ('v1', 'P2', 10, 2, 90, 'Y');
INSERT INTO readiness_rules (rule_set_version, priority, max_fail_pct, max_open_defects, min_coverage_pct, active_flag)
VALUES ('v1', 'P3', 25, 5, 70, 'Y');
