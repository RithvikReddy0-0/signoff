package com.signoff.engine.requirements;

import java.util.List;

/** A business requirement as written by the analyst. */
public record Requirement(String id, String title, String priority, String description,
                          List<AcceptanceCriterion> acceptanceCriteria) {

    public record AcceptanceCriterion(String id, String text) {
    }

    /** The acceptance criteria as one text block, the way they are stored and shown. */
    public String criteriaText() {
        StringBuilder sb = new StringBuilder();
        acceptanceCriteria.forEach(ac -> sb.append("- ").append(ac.id()).append(": ").append(ac.text()).append('\n'));
        return sb.toString().strip();
    }
}
