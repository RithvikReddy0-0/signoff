-- =============================================================================
-- Reporting views for the dashboard. All read from v_result_classification so
-- "what counts as a defect" is defined in exactly one place.
-- =============================================================================

-- Pass rate per priority per run (GROUP BY).
CREATE OR REPLACE VIEW v_pass_rate_by_priority AS
SELECT c.run_id,
       c.priority,
       COUNT(*)                                              AS total_results,
       SUM(CASE WHEN c.outcome = 'PASS' THEN 1 ELSE 0 END)   AS passed,
       SUM(CASE WHEN c.outcome = 'SKIPPED' THEN 1 ELSE 0 END) AS skipped,
       ROUND(100 * SUM(CASE WHEN c.outcome = 'PASS' THEN 1 ELSE 0 END)
                 / NULLIF(SUM(CASE WHEN c.outcome <> 'SKIPPED' THEN 1 ELSE 0 END), 0), 1) AS pass_rate_pct
FROM   v_result_classification c
GROUP BY c.run_id, c.priority;

-- Defects per run and the change against the previous run (window functions LAG and AVG OVER).
CREATE OR REPLACE VIEW v_defect_trend AS
SELECT run_id,
       started_at,
       environment_label,
       defects,
       defects - LAG(defects) OVER (ORDER BY run_id)                     AS change_vs_previous,
       ROUND(AVG(defects) OVER (ORDER BY run_id
                                ROWS BETWEEN 2 PRECEDING AND CURRENT ROW), 2) AS rolling_avg_3_runs
FROM (
    SELECT tr.id AS run_id,
           tr.started_at,
           tr.environment_label,
           COUNT(CASE WHEN c.effective_class = 'DEFECT' THEN 1 END) AS defects
    FROM   test_runs tr
    LEFT JOIN v_result_classification c ON c.run_id = tr.id
    WHERE  tr.status = 'COMPLETED'
    GROUP BY tr.id, tr.started_at, tr.environment_label
);

-- Requirements traceability matrix: requirement -> approved tests -> latest result of each test.
-- ROW_NUMBER picks the most recent completed run per test.
CREATE OR REPLACE VIEW v_rtm AS
WITH latest AS (
    SELECT c.*,
           ROW_NUMBER() OVER (PARTITION BY c.test_id ORDER BY c.run_id DESC) AS rn
    FROM   v_result_classification c
    JOIN   test_runs tr ON tr.id = c.run_id AND tr.status = 'COMPLETED'
)
SELECT q.id        AS requirement_id,
       q.title     AS requirement_title,
       q.priority,
       t.id        AS test_id,
       t.title     AS test_title,
       l.run_id    AS latest_run_id,
       l.outcome   AS latest_outcome,
       l.effective_class
FROM   requirements q
LEFT JOIN test_cases t ON t.requirement_id = q.id AND t.status = 'APPROVED'
LEFT JOIN latest l     ON l.test_id = t.id AND l.rn = 1;

-- Requirements with at least one defect in a run (GROUP BY ... HAVING).
CREATE OR REPLACE VIEW v_requirements_at_risk AS
SELECT c.run_id,
       c.requirement_id,
       c.requirement_title,
       c.priority,
       COUNT(*) AS defect_failures
FROM   v_result_classification c
WHERE  c.effective_class = 'DEFECT'
GROUP BY c.run_id, c.requirement_id, c.requirement_title, c.priority
HAVING COUNT(*) > 0;
