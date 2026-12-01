package com.signoff.engine.testdef;

import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

@Repository
public class TestCaseRepository {

    private static final String COLUMNS =
            "id, requirement_id, title, definition_json, status, generated_by, prompt_version, approved_by, approved_at";

    private static final RowMapper<TestCase> MAPPER = (rs, i) -> new TestCase(
            rs.getString("id"), rs.getString("requirement_id"), rs.getString("title"),
            rs.getString("definition_json"), rs.getString("status"), rs.getString("generated_by"),
            rs.getString("prompt_version"), rs.getString("approved_by"),
            rs.getTimestamp("approved_at") == null ? null : rs.getTimestamp("approved_at").toLocalDateTime());

    private final JdbcTemplate jdbc;

    public TestCaseRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Inserts a test and its dependency rows together so the two never disagree. */
    @Transactional
    public void insert(TestCase t, List<String> dependsOn) {
        jdbc.update("INSERT INTO test_cases (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                t.id(), t.requirementId(), t.title(), t.definitionJson(), t.status(), t.generatedBy(),
                t.promptVersion(), t.approvedBy(), t.approvedAt() == null ? null : Timestamp.valueOf(t.approvedAt()));
        replaceDependencies(t.id(), dependsOn);
    }

    public boolean exists(String id) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM test_cases WHERE id = ?", Integer.class, id);
        return n != null && n > 0;
    }

    public Optional<TestCase> findById(String id) {
        try {
            return Optional.ofNullable(jdbc.queryForObject("SELECT " + COLUMNS + " FROM test_cases WHERE id = ?",
                    MAPPER, id));
        } catch (EmptyResultDataAccessException e) {
            return Optional.empty();
        }
    }

    public List<TestCase> findByStatus(String status) {
        return jdbc.query("SELECT " + COLUMNS + " FROM test_cases WHERE status = ? ORDER BY id", MAPPER, status);
    }

    public List<TestCase> findAll() {
        return jdbc.query("SELECT " + COLUMNS + " FROM test_cases ORDER BY requirement_id, id", MAPPER);
    }

    public List<TestCase> findByRequirement(String requirementId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM test_cases WHERE requirement_id = ? ORDER BY id",
                MAPPER, requirementId);
    }

    /** Approval is the human sign-off: who and when are recorded with it. */
    public void approve(String id, String approvedBy) {
        jdbc.update("""
                UPDATE test_cases SET status = 'APPROVED', approved_by = ?, approved_at = SYSTIMESTAMP
                WHERE id = ?""", approvedBy, id);
    }

    public void reject(String id) {
        jdbc.update("UPDATE test_cases SET status = 'REJECTED', approved_by = NULL, approved_at = NULL WHERE id = ?",
                id);
    }

    /** Editing a test sends it back to DRAFT: an edited test needs a fresh approval. */
    @Transactional
    public void updateDefinition(String id, String title, String definitionJson, List<String> dependsOn) {
        jdbc.update("""
                UPDATE test_cases SET title = ?, definition_json = ?, status = 'DRAFT',
                       approved_by = NULL, approved_at = NULL
                WHERE id = ?""", title, definitionJson, id);
        replaceDependencies(id, dependsOn);
    }

    private void replaceDependencies(String id, List<String> dependsOn) {
        jdbc.update("DELETE FROM test_dependencies WHERE test_id = ?", id);
        jdbc.batchUpdate("INSERT INTO test_dependencies (test_id, depends_on_test_id) VALUES (?, ?)",
                dependsOn, dependsOn.size(), (ps, dep) -> {
                    ps.setString(1, id);
                    ps.setString(2, dep);
                });
    }
}
