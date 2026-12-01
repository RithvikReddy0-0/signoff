-- Runs once, as SYS, when the Oracle container creates its database.
-- The application schema needs CREATE JOB for the nightly DBMS_SCHEDULER re-evaluation.
ALTER SESSION SET CONTAINER = FREEPDB1;
GRANT CREATE JOB TO signoff;
