package com.signoff.engine.readiness;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.SimpleJdbcCall;
import org.springframework.jdbc.core.SqlOutParameter;
import org.springframework.jdbc.core.SqlParameter;
import org.springframework.jdbc.core.ColumnMapRowMapper;
import org.springframework.stereotype.Repository;

import java.sql.CallableStatement;
import java.sql.Types;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Java side of the signoff_readiness PL/SQL package and the reporting views. */
@Repository
public class ReadinessRepository {

    private final JdbcTemplate jdbc;
    private final SimpleJdbcCall getBlockers;

    public ReadinessRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.getBlockers = new SimpleJdbcCall(jdbc)
                .withCatalogName("SIGNOFF_READINESS")
                .withProcedureName("GET_BLOCKERS")
                .withoutProcedureColumnMetaDataAccess()
                .declareParameters(
                        new SqlParameter("P_RUN_ID", Types.NUMERIC),
                        new SqlOutParameter("P_CURSOR", oracle.jdbc.OracleTypes.CURSOR, new ColumnMapRowMapper()));
    }

    /** Calls signoff_readiness.evaluate_run and returns the new verdict id. */
    public long evaluateRun(long runId) {
        Long id = jdbc.execute("{ ? = call signoff_readiness.evaluate_run(?) }", (CallableStatement cs) -> {
            cs.registerOutParameter(1, Types.NUMERIC);
            cs.setLong(2, runId);
            cs.execute();
            return cs.getLong(1);
        });
        return id == null ? -1 : id;
    }

    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> blockers(long runId) {
        return (List<Map<String, Object>>) getBlockers.execute(Map.of("P_RUN_ID", runId)).get("P_CURSOR");
    }

    public Optional<Map<String, Object>> latestVerdict(long runId) {
        return jdbc.queryForList("""
                SELECT id, run_id, verdict, rule_set_version, summary_json, decided_at, decided_by
                FROM   readiness_verdicts WHERE run_id = ?
                ORDER BY decided_at DESC, id DESC FETCH FIRST 1 ROW ONLY""", runId).stream().findFirst();
    }

    public double coveragePct(String priority) {
        Double v = jdbc.queryForObject("SELECT signoff_readiness.coverage_pct(?) FROM dual", Double.class, priority);
        return v == null ? 0 : v;
    }

    /** Failures that are not product defects but still need someone's attention. */
    public List<Map<String, Object>> needsAttention(long runId) {
        return jdbc.queryForList("""
                SELECT test_id, test_title, requirement_id, priority, outcome, effective_class, confidence
                FROM   v_result_classification
                WHERE  run_id = ? AND effective_class IN ('BAD_TEST', 'ENVIRONMENT')
                ORDER BY effective_class, priority, test_id""", runId);
    }

    public List<Map<String, Object>> rtm() {
        return jdbc.queryForList("""
                SELECT requirement_id, requirement_title, priority, test_id, test_title, latest_run_id,
                       latest_outcome, effective_class
                FROM v_rtm ORDER BY requirement_id, test_id""");
    }

    /** Traceability for one run: every requirement, its approved tests and their result in this run. */
    public List<Map<String, Object>> rtmForRun(long runId) {
        return jdbc.queryForList("""
                SELECT q.id AS requirement_id, q.title AS requirement_title, q.priority,
                       t.id AS test_id, t.title AS test_title, c.run_id AS latest_run_id,
                       c.outcome AS latest_outcome, c.effective_class
                FROM   requirements q
                LEFT JOIN test_cases t ON t.requirement_id = q.id AND t.status = 'APPROVED'
                LEFT JOIN v_result_classification c ON c.test_id = t.id AND c.run_id = ?
                ORDER BY q.id, t.id""", runId);
    }

    public List<Map<String, Object>> passRateByPriority(long runId) {
        return jdbc.queryForList("""
                SELECT priority, total_results, passed, skipped, pass_rate_pct
                FROM v_pass_rate_by_priority WHERE run_id = ? ORDER BY priority""", runId);
    }

    public List<Map<String, Object>> defectTrend() {
        return jdbc.queryForList("""
                SELECT run_id, started_at, environment_label, defects, change_vs_previous, rolling_avg_3_runs
                FROM v_defect_trend ORDER BY run_id""");
    }

    public List<Map<String, Object>> activeRules() {
        return jdbc.queryForList("""
                SELECT rule_set_version, priority, max_fail_pct, max_open_defects, min_coverage_pct
                FROM readiness_rules WHERE active_flag = 'Y' ORDER BY priority""");
    }
}
