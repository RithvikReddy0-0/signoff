package com.signoff.engine.web;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

import java.util.Map;

/**
 * Data every page's sidebar shows: how many drafts wait for review (the one queue that
 * needs action) and the latest run's verdict, so the answer is one click away from anywhere.
 */
@ControllerAdvice(assignableTypes = UiController.class)
public class ShellModel {

    private final JdbcTemplate jdbc;

    public ShellModel(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @ModelAttribute("draftCount")
    public int draftCount() {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM test_cases WHERE status = 'DRAFT'", Integer.class);
        return n == null ? 0 : n;
    }

    @ModelAttribute("latestRun")
    public Map<String, Object> latestRun() {
        return jdbc.queryForList("""
                SELECT r.id, r.environment_label, r.status,
                       (SELECT v.verdict FROM readiness_verdicts v WHERE v.run_id = r.id
                        ORDER BY v.decided_at DESC, v.id DESC FETCH FIRST 1 ROW ONLY) AS verdict
                FROM test_runs r ORDER BY r.id DESC FETCH FIRST 1 ROW ONLY""")
                .stream().findFirst().orElse(null);
    }
}
