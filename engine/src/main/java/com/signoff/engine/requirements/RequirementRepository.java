package com.signoff.engine.requirements;

import com.signoff.engine.requirements.Requirement.AcceptanceCriterion;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Repository
public class RequirementRepository {

    private final JdbcTemplate jdbc;

    public RequirementRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Insert new requirements and update changed ones in one MERGE per row, batched. */
    @Transactional
    public void upsertAll(List<Requirement> requirements) {
        jdbc.batchUpdate("""
                MERGE INTO requirements r
                USING (SELECT ? AS id, ? AS title, ? AS priority, ? AS description, ? AS ac FROM dual) s
                ON (r.id = s.id)
                WHEN MATCHED THEN UPDATE SET r.title = s.title, r.priority = s.priority,
                     r.description = s.description, r.acceptance_criteria = s.ac
                WHEN NOT MATCHED THEN INSERT (id, title, priority, description, acceptance_criteria)
                     VALUES (s.id, s.title, s.priority, s.description, s.ac)
                """, requirements, requirements.size(), (ps, r) -> {
            ps.setString(1, r.id());
            ps.setString(2, r.title());
            ps.setString(3, r.priority());
            ps.setString(4, r.description());
            ps.setString(5, r.criteriaText());
        });
    }

    public List<Requirement> findAll() {
        return jdbc.query("SELECT id, title, priority, description, acceptance_criteria FROM requirements ORDER BY id",
                (rs, i) -> new Requirement(rs.getString("id"), rs.getString("title"), rs.getString("priority"),
                        rs.getString("description"), parseCriteria(rs.getString("acceptance_criteria"))));
    }

    public Optional<Requirement> findById(String id) {
        return findAll().stream().filter(r -> r.id().equals(id)).findFirst();
    }

    /**
     * Requirement list for the Requirements page: approved and draft test counts, and how its
     * approved tests did in their latest completed run (from the v_rtm view).
     */
    public List<Map<String, Object>> coverageOverview() {
        return jdbc.queryForList("""
                SELECT q.id, q.title, q.priority,
                       (SELECT COUNT(*) FROM test_cases t WHERE t.requirement_id = q.id AND t.status = 'APPROVED') AS approved_tests,
                       (SELECT COUNT(*) FROM test_cases t WHERE t.requirement_id = q.id AND t.status = 'DRAFT')    AS draft_tests,
                       (SELECT COUNT(*) FROM v_rtm m WHERE m.requirement_id = q.id AND m.latest_outcome = 'PASS')  AS passing,
                       (SELECT COUNT(*) FROM v_rtm m WHERE m.requirement_id = q.id
                                                       AND m.latest_outcome IN ('FAIL', 'ERROR'))                  AS failing,
                       (SELECT MAX(m.latest_run_id) FROM v_rtm m WHERE m.requirement_id = q.id)                     AS latest_run_id
                FROM   requirements q
                ORDER BY q.id
                """);
    }

    static List<AcceptanceCriterion> parseCriteria(String text) {
        if (text == null) {
            return List.of();
        }
        return Arrays.stream(text.split("\\R"))
                .map(String::strip)
                .filter(l -> l.matches("^-\\s*AC\\d+:.*"))
                .map(l -> {
                    String body = l.replaceFirst("^-\\s*", "");
                    int colon = body.indexOf(':');
                    return new AcceptanceCriterion(body.substring(0, colon), body.substring(colon + 1).strip());
                })
                .toList();
    }
}
