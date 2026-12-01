package com.signoff.engine.run;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.signoff.engine.runner.TestOutcome;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.PreparedStatement;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Repository
public class RunRepository {

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public RunRepository(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public long createRun(String bugs, String faults, String label, int totalTests) {
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("""
                    INSERT INTO test_runs (sut_bugs, sut_faults, environment_label, total_tests)
                    VALUES (?, ?, ?, ?)""", new String[]{"ID"});
            ps.setString(1, bugs);
            ps.setString(2, faults);
            ps.setString(3, label);
            ps.setInt(4, totalTests);
            return ps;
        }, key);
        return key.getKey().longValue();
    }

    public void progress(long runId, int completed) {
        jdbc.update("UPDATE test_runs SET completed_tests = ? WHERE id = ?", completed, runId);
    }

    public void finish(long runId, String status) {
        jdbc.update("UPDATE test_runs SET status = ?, finished_at = SYSTIMESTAMP WHERE id = ?", status, runId);
    }

    /** All results of a run in one batch insert: one round trip, one transaction. */
    @Transactional
    public void saveResults(long runId, List<TestOutcome> outcomes) {
        jdbc.batchUpdate("""
                INSERT INTO test_results (run_id, test_id, outcome, http_status, latency_ms, failure_detail, retry_passed)
                VALUES (?, ?, ?, ?, ?, ?, ?)""", outcomes, 200, (ps, o) -> {
            ps.setLong(1, runId);
            ps.setString(2, o.testId());
            ps.setString(3, o.outcome());
            ps.setObject(4, o.httpStatus());
            ps.setLong(5, o.latencyMs());
            ps.setString(6, o.failure() == null ? null : toJson(o.failure()));
            ps.setString(7, o.retryPassed() == null ? null : (o.retryPassed() ? "Y" : "N"));
        });
    }

    /** Failed results of a run, with what the triage model needs to know about each. */
    public List<Map<String, Object>> failuresToTriage(long runId) {
        return jdbc.queryForList("""
                SELECT r.id AS result_id, r.test_id, r.outcome, r.http_status, r.latency_ms, r.retry_passed,
                       r.failure_detail
                FROM   test_results r
                WHERE  r.run_id = ? AND r.outcome IN ('FAIL', 'ERROR')
                ORDER BY r.id""", runId);
    }

    public void saveTriage(long resultId, String predictedClass, double confidence, String modelVersion) {
        jdbc.update("""
                MERGE INTO failure_triage f
                USING (SELECT ? AS result_id FROM dual) s ON (f.result_id = s.result_id)
                WHEN MATCHED THEN UPDATE SET predicted_class = ?, confidence = ?, model_version = ?,
                     triaged_at = SYSTIMESTAMP
                WHEN NOT MATCHED THEN INSERT (result_id, predicted_class, confidence, model_version)
                     VALUES (s.result_id, ?, ?, ?)""",
                resultId, predictedClass, confidence, modelVersion, predictedClass, confidence, modelVersion);
    }

    /** A human decision on a failure's class; it always wins over the model. */
    public int overrideTriage(long resultId, String humanClass, String who) {
        return jdbc.update("""
                UPDATE failure_triage SET human_override = ?, overridden_by = ?, overridden_at = SYSTIMESTAMP
                WHERE result_id = ?""", humanClass, who, resultId);
    }

    /** Override for a failure the model never saw (triage service down): create the row first. */
    public void overrideUntriaged(long resultId, String humanClass, String who) {
        jdbc.update("""
                INSERT INTO failure_triage (result_id, predicted_class, confidence, model_version,
                                            human_override, overridden_by, overridden_at)
                VALUES (?, ?, 0, 'none', ?, ?, SYSTIMESTAMP)""", resultId, humanClass, humanClass, who);
    }

    public List<Map<String, Object>> runs() {
        return jdbc.queryForList("""
                SELECT r.id, r.started_at, r.finished_at, r.sut_bugs, r.sut_faults, r.environment_label, r.status,
                       r.total_tests, r.completed_tests,
                       (SELECT v.verdict FROM readiness_verdicts v WHERE v.run_id = r.id
                        ORDER BY v.decided_at DESC, v.id DESC FETCH FIRST 1 ROW ONLY) AS verdict
                FROM test_runs r ORDER BY r.id DESC""");
    }

    public Optional<Map<String, Object>> run(long runId) {
        return jdbc.queryForList("""
                SELECT id, started_at, finished_at, sut_bugs, sut_faults, environment_label, status,
                       total_tests, completed_tests FROM test_runs WHERE id = ?""", runId).stream().findFirst();
    }

    /** Every result of a run with its test, requirement and triage, for the Results page. */
    public List<Map<String, Object>> results(long runId) {
        return jdbc.queryForList("""
                SELECT r.id AS result_id, r.test_id, t.title AS test_title, t.status AS test_status,
                       q.id AS requirement_id, q.priority, r.outcome, r.http_status, r.latency_ms, r.retry_passed,
                       JSON_VALUE(r.failure_detail, '$.message' RETURNING VARCHAR2(1000)) AS message,
                       f.predicted_class, f.confidence, f.model_version, f.human_override, f.overridden_by,
                       c.effective_class, c.needs_review
                FROM   test_results r
                JOIN   test_cases t   ON t.id = r.test_id
                JOIN   requirements q ON q.id = t.requirement_id
                LEFT JOIN failure_triage f ON f.result_id = r.id
                -- The classification the verdict actually uses (one definition, in the database).
                LEFT JOIN v_result_classification c ON c.result_id = r.id
                WHERE  r.run_id = ?
                ORDER BY CASE r.outcome WHEN 'FAIL' THEN 1 WHEN 'ERROR' THEN 2 WHEN 'SKIPPED' THEN 3 ELSE 4 END,
                         q.priority, r.test_id""", runId);
    }

    private String toJson(Object o) {
        try {
            return json.writeValueAsString(o);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
