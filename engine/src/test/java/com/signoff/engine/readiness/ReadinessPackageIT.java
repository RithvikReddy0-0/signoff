package com.signoff.engine.readiness;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.signoff.engine.OracleTestBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests the signoff_readiness PL/SQL package against a real Oracle database.
 * Each test builds a small run by hand (results + triage rows) and checks the verdict.
 * Requirements and the approved fixture tests are loaded by the app on startup,
 * so every requirement is covered and the coverage rules pass unless a test changes that.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class ReadinessPackageIT extends OracleTestBase {

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    ReadinessRepository readiness;
    @Autowired
    ObjectMapper json;

    // One approved fixture test per priority, used to fabricate results.
    static final String P1_TEST = "T-CREDIT-LIMIT";    // REQ-004, P1
    static final String P2_TEST = "T-ORDER-CREATE";    // REQ-005, P2
    static final String P3_TEST = "T-ORDER-CURRENCY";  // REQ-013, P3

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM test_runs");
        jdbc.update("UPDATE test_cases SET status = 'APPROVED', approved_by = 'uat-lead', approved_at = SYSTIMESTAMP");
    }

    long newRun() {
        jdbc.update("INSERT INTO test_runs (environment_label, status) VALUES ('it', 'COMPLETED')");
        return jdbc.queryForObject("SELECT MAX(id) FROM test_runs", Long.class);
    }

    /** Every approved test passes, then the named tests are switched to FAIL. */
    long runWithFailures(String... failingTests) {
        long run = newRun();
        jdbc.update("""
                INSERT INTO test_results (run_id, test_id, outcome, http_status, latency_ms)
                SELECT ?, id, 'PASS', 200, 10 FROM test_cases WHERE status = 'APPROVED'""", run);
        for (String t : failingTests) {
            jdbc.update("""
                    UPDATE test_results SET outcome = 'FAIL', http_status = 422,
                           failure_detail = '{"message":"Expected HTTP 201 but got 422"}'
                    WHERE run_id = ? AND test_id = ?""", run, t);
        }
        return run;
    }

    void triage(long run, String test, String cls, double confidence) {
        jdbc.update("""
                INSERT INTO failure_triage (result_id, predicted_class, confidence, model_version)
                SELECT id, ?, ?, 'it-model' FROM test_results WHERE run_id = ? AND test_id = ?""",
                cls, confidence, run, test);
    }

    Map<String, Object> verdict(long verdictId) {
        return jdbc.queryForMap("SELECT verdict, rule_set_version, summary_json FROM readiness_verdicts WHERE id = ?",
                verdictId);
    }

    JsonNode summary(Map<String, Object> verdict) throws Exception {
        return json.readTree(verdict.get("SUMMARY_JSON").toString());
    }

    @Test
    void allPassingGivesGo() throws Exception {
        Map<String, Object> v = verdict(readiness.evaluateRun(runWithFailures()));
        assertThat(v.get("VERDICT")).isEqualTo("GO");
        assertThat(v.get("RULE_SET_VERSION")).isEqualTo("v1");
        JsonNode p1 = summary(v).path("priorities").get(0);
        assertThat(p1.path("priority").asText()).isEqualTo("P1");
        assertThat(p1.path("coverage_pct").asDouble()).isEqualTo(100.0);
    }

    @Test
    void p1DefectGivesNoGo() {
        long run = runWithFailures(P1_TEST);
        triage(run, P1_TEST, "DEFECT", 0.95);
        assertThat(verdict(readiness.evaluateRun(run)).get("VERDICT")).isEqualTo("NO_GO");
    }

    @Test
    void p3DefectWithinToleranceStillGo_butP2DefectGivesConditionalGo() {
        // P3 allows 25% failures and 5 defects: one P3 failure out of 4 P3 tests is 25%, within limits.
        long run = runWithFailures(P3_TEST);
        triage(run, P3_TEST, "DEFECT", 0.9);
        assertThat(verdict(readiness.evaluateRun(run)).get("VERDICT")).isEqualTo("GO");

        // P2 allows 10%: one failure out of the P2 tests is above that.
        long run2 = runWithFailures(P2_TEST);
        triage(run2, P2_TEST, "DEFECT", 0.9);
        assertThat(verdict(readiness.evaluateRun(run2)).get("VERDICT")).isEqualTo("CONDITIONAL_GO");
    }

    @Test
    void confidentEnvironmentOrBadTestFailuresDoNotBlockBelowP1() throws Exception {
        long run = runWithFailures(P2_TEST, P3_TEST);
        triage(run, P2_TEST, "ENVIRONMENT", 0.92);
        triage(run, P3_TEST, "BAD_TEST", 0.81);
        Map<String, Object> v = verdict(readiness.evaluateRun(run));
        assertThat(v.get("VERDICT")).isEqualTo("GO");
        assertThat(summary(v).path("needs_attention_failures").asInt()).isEqualTo(2);
        assertThat(readiness.needsAttention(run)).hasSize(2);
    }

    @Test
    void modelCannotDismissAP1FailureOnItsOwn() throws Exception {
        // The Phase 4 finding: a real P1 defect predicted BAD_TEST with high confidence.
        long run = runWithFailures(P1_TEST);
        triage(run, P1_TEST, "BAD_TEST", 0.88);
        Map<String, Object> v = verdict(readiness.evaluateRun(run));
        assertThat(v.get("VERDICT")).isEqualTo("NO_GO");
        assertThat(summary(v).path("needs_review_failures").asInt()).isEqualTo(1);
        assertThat(readiness.blockers(run)).singleElement()
                .satisfies(b -> assertThat(b.get("NEEDS_REVIEW")).isEqualTo("Y"));

        // A named person can still decide it was the test: then it stops blocking.
        jdbc.update("""
                UPDATE failure_triage SET human_override = 'BAD_TEST', overridden_by = 'qa-lead'
                WHERE result_id = (SELECT id FROM test_results WHERE run_id = ? AND test_id = ?)""", run, P1_TEST);
        assertThat(verdict(readiness.evaluateRun(run)).get("VERDICT")).isEqualTo("GO");
    }

    @Test
    void autoDismissFlagIsAnAuditedExitCriterion() {
        long run = runWithFailures(P1_TEST);
        triage(run, P1_TEST, "ENVIRONMENT", 0.95);
        jdbc.update("UPDATE readiness_rules SET auto_dismiss_allowed = 'Y' WHERE priority = 'P1'");
        try {
            assertThat(verdict(readiness.evaluateRun(run)).get("VERDICT")).isEqualTo("GO");
            Map<String, Object> audit = jdbc.queryForMap("""
                    SELECT old_auto_dismiss_allowed, new_auto_dismiss_allowed FROM readiness_rules_audit
                    ORDER BY id DESC FETCH FIRST 1 ROW ONLY""");
            assertThat(audit.get("OLD_AUTO_DISMISS_ALLOWED")).isEqualTo("N");
            assertThat(audit.get("NEW_AUTO_DISMISS_ALLOWED")).isEqualTo("Y");
        } finally {
            jdbc.update("UPDATE readiness_rules SET auto_dismiss_allowed = 'N' WHERE priority = 'P1'");
        }
    }

    @Test
    void lowConfidencePredictionCountsAsDefectAndIsFlagged() throws Exception {
        long run = runWithFailures(P1_TEST);
        triage(run, P1_TEST, "ENVIRONMENT", 0.55);
        Map<String, Object> v = verdict(readiness.evaluateRun(run));
        assertThat(v.get("VERDICT")).isEqualTo("NO_GO");
        assertThat(summary(v).path("needs_review_failures").asInt()).isEqualTo(1);
        assertThat(readiness.blockers(run)).singleElement()
                .satisfies(b -> assertThat(b.get("NEEDS_REVIEW")).isEqualTo("Y"));
    }

    @Test
    void untriagedFailureCountsAsDefect() {
        long run = runWithFailures(P1_TEST);
        assertThat(verdict(readiness.evaluateRun(run)).get("VERDICT")).isEqualTo("NO_GO");
    }

    @Test
    void humanOverrideWinsOverModel() {
        long run = runWithFailures(P1_TEST);
        triage(run, P1_TEST, "DEFECT", 0.99);
        jdbc.update("""
                UPDATE failure_triage SET human_override = 'ENVIRONMENT', overridden_by = 'qa-lead'
                WHERE result_id = (SELECT id FROM test_results WHERE run_id = ? AND test_id = ?)""", run, P1_TEST);
        assertThat(verdict(readiness.evaluateRun(run)).get("VERDICT")).isEqualTo("GO");
    }

    @Test
    void onlyApprovedTestsCount() {
        long run = runWithFailures(P1_TEST);
        // Failure on a test that is no longer approved is ignored; coverage still holds via T-AUTH etc.
        jdbc.update("UPDATE test_cases SET status = 'DRAFT', approved_by = NULL, approved_at = NULL WHERE id = ?",
                P1_TEST);
        // REQ-004 now has no approved test: P1 coverage drops below 100%.
        Map<String, Object> v = verdict(readiness.evaluateRun(run));
        assertThat(v.get("VERDICT")).isEqualTo("NO_GO");
        assertThat(readiness.coveragePct("P1")).isEqualTo(80.0);
        assertThat(readiness.blockers(run)).isEmpty();
    }

    @Test
    void ruleChangesAreAuditedAndUsedByNextVerdict() {
        long run = runWithFailures(P2_TEST);
        triage(run, P2_TEST, "DEFECT", 0.9);
        assertThat(verdict(readiness.evaluateRun(run)).get("VERDICT")).isEqualTo("CONDITIONAL_GO");

        int before = jdbc.queryForObject("SELECT COUNT(*) FROM readiness_rules_audit", Integer.class);
        jdbc.update("UPDATE readiness_rules SET max_fail_pct = 50 WHERE priority = 'P2' AND rule_set_version = 'v1'");
        try {
            List<Map<String, Object>> audit = jdbc.queryForList(
                    "SELECT action, old_max_fail_pct, new_max_fail_pct FROM readiness_rules_audit ORDER BY id DESC");
            assertThat(audit).hasSize(before + 1);
            assertThat(audit.get(0).get("ACTION")).isEqualTo("UPDATE");
            assertThat(((Number) audit.get(0).get("OLD_MAX_FAIL_PCT")).intValue()).isEqualTo(10);
            assertThat(((Number) audit.get(0).get("NEW_MAX_FAIL_PCT")).intValue()).isEqualTo(50);
            assertThat(verdict(readiness.evaluateRun(run)).get("VERDICT")).isEqualTo("GO");
        } finally {
            jdbc.update("UPDATE readiness_rules SET max_fail_pct = 10 WHERE priority = 'P2' AND rule_set_version = 'v1'");
        }
    }

    @Test
    void meaningfulErrorsForBadInput() {
        assertThatThrownBy(() -> readiness.evaluateRun(999_999))
                .isInstanceOf(DataAccessException.class)
                .satisfies(e -> assertThat(((SQLException) e.getCause()).getErrorCode()).isEqualTo(20001));
        long empty = newRun();
        assertThatThrownBy(() -> readiness.evaluateRun(empty))
                .satisfies(e -> assertThat(((SQLException) e.getCause()).getErrorCode()).isEqualTo(20003));
    }

    @Test
    void analyticalViewsAnswer() {
        long run = runWithFailures(P1_TEST);
        triage(run, P1_TEST, "DEFECT", 0.9);
        assertThat(readiness.passRateByPriority(run)).hasSize(3);
        assertThat(readiness.defectTrend()).isNotEmpty();
        assertThat(readiness.rtm()).anySatisfy(r -> {
            assertThat(r.get("TEST_ID")).isEqualTo(P1_TEST);
            assertThat(r.get("LATEST_OUTCOME")).isEqualTo("FAIL");
        });
        assertThat(jdbc.queryForList("SELECT * FROM v_requirements_at_risk WHERE run_id = ?", run)).hasSize(1);
    }

    @Test
    void nightlyJobIsScheduled() {
        Integer jobs = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_scheduler_jobs WHERE job_name = 'SIGNOFF_NIGHTLY_REEVALUATION' AND enabled = 'TRUE'",
                Integer.class);
        assertThat(jobs).isEqualTo(1);
    }
}
