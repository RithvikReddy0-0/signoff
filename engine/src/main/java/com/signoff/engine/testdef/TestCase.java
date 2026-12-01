package com.signoff.engine.testdef;

import java.time.LocalDateTime;

/** A row of test_cases: the definition plus its review status. */
public record TestCase(String id, String requirementId, String title, String definitionJson, String status,
                       String generatedBy, String promptVersion, String approvedBy, LocalDateTime approvedAt) {
}
