package com.signoff.engine.requirements;

import com.signoff.engine.requirements.Requirement.AcceptanceCriterion;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads requirements.md. Each requirement is a "## REQ-nnn — Title" heading
 * followed by "Priority:", "Description:" and "Acceptance criteria:" lines.
 * Strict on purpose: a malformed requirement fails loudly instead of loading half.
 */
public final class RequirementParser {

    private static final Pattern HEADING = Pattern.compile("^##\\s+(REQ-\\d{3})\\s+[—-]+\\s+(.+)$");
    private static final Pattern AC = Pattern.compile("^-\\s*(AC\\d+):\\s*(.+)$");

    private RequirementParser() {
    }

    public static List<Requirement> parse(String markdown) {
        List<Requirement> result = new ArrayList<>();
        String id = null;
        String title = null;
        String priority = null;
        String description = null;
        List<AcceptanceCriterion> criteria = new ArrayList<>();

        for (String raw : markdown.split("\\R")) {
            String line = raw.strip();
            Matcher heading = HEADING.matcher(line);
            if (heading.matches()) {
                if (id != null) {
                    result.add(build(id, title, priority, description, criteria));
                }
                id = heading.group(1);
                title = heading.group(2).strip();
                priority = null;
                description = null;
                criteria = new ArrayList<>();
            } else if (id != null && line.startsWith("Priority:")) {
                priority = line.substring("Priority:".length()).strip();
            } else if (id != null && line.startsWith("Description:")) {
                description = line.substring("Description:".length()).strip();
            } else if (id != null) {
                Matcher ac = AC.matcher(line);
                if (ac.matches()) {
                    criteria.add(new AcceptanceCriterion(ac.group(1), ac.group(2).strip()));
                }
            }
        }
        if (id != null) {
            result.add(build(id, title, priority, description, criteria));
        }
        return result;
    }

    private static Requirement build(String id, String title, String priority, String description,
                                     List<AcceptanceCriterion> criteria) {
        if (priority == null || !priority.matches("P[123]")) {
            throw new IllegalArgumentException(id + ": priority must be P1, P2 or P3 but was " + priority);
        }
        if (criteria.isEmpty()) {
            throw new IllegalArgumentException(id + ": at least one acceptance criterion is required");
        }
        return new Requirement(id, title, priority, description, List.copyOf(criteria));
    }
}
