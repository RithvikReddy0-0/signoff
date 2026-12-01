-- =============================================================================
-- Nightly re-evaluation of the latest completed run. Useful when exit criteria
-- or triage overrides change during the day: the morning verdict reflects them.
-- Requires the CREATE JOB privilege (granted in db/init for local Oracle Free).
-- =============================================================================
BEGIN
    DBMS_SCHEDULER.CREATE_JOB(
        job_name        => 'SIGNOFF_NIGHTLY_REEVALUATION',
        job_type        => 'STORED_PROCEDURE',
        job_action      => 'SIGNOFF_READINESS.EVALUATE_LATEST_RUN',
        start_date      => SYSTIMESTAMP,
        repeat_interval => 'FREQ=DAILY;BYHOUR=2;BYMINUTE=0;BYSECOND=0',
        enabled         => TRUE,
        comments        => 'Re-evaluates go-live readiness for the latest completed UAT run');
END;
/
