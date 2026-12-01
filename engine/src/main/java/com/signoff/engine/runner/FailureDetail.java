package com.signoff.engine.runner;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Everything known about why a test did not pass. Stored as JSON in
 * test_results.failure_detail and sent as-is to the triage model, so field
 * names are snake_case and stable.
 *
 * @param assertionType STATUS, JSON_EQUALS, JSON_EXISTS, JSON_MATCHES, STATE_COUNT, TIMEOUT,
 *                      CONNECTION_ERROR, AUTH_SETUP, VARIABLE, DEPENDENCY
 * @param diffKind      MISSING (expected field absent), EXTRA (field present that should not be),
 *                      VALUE_MISMATCH, or NONE
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record FailureDetail(
        @JsonProperty("step_index") Integer stepIndex,
        @JsonProperty("step_type") String stepType,
        String method,
        String endpoint,
        @JsonProperty("assertion_type") String assertionType,
        @JsonProperty("expected_status") Integer expectedStatus,
        @JsonProperty("actual_status") Integer actualStatus,
        @JsonProperty("json_path") String jsonPath,
        String expected,
        String actual,
        @JsonProperty("diff_kind") String diffKind,
        @JsonProperty("numeric_diff") Double numericDiff,
        boolean timeout,
        @JsonProperty("latency_ms") long latencyMs,
        String message,
        @JsonProperty("response_snippet") String responseSnippet) {

    /** Builder-style helper so call sites name only the fields that matter. */
    public static Builder at(Integer stepIndex, String stepType, String method, String endpoint) {
        return new Builder(stepIndex, stepType, method, endpoint);
    }

    public static final class Builder {
        private final Integer stepIndex;
        private final String stepType;
        private final String method;
        private final String endpoint;
        private String assertionType;
        private Integer expectedStatus;
        private Integer actualStatus;
        private String jsonPath;
        private String expected;
        private String actual;
        private String diffKind = "NONE";
        private Double numericDiff;
        private boolean timeout;
        private long latencyMs;
        private String message;
        private String responseSnippet;

        private Builder(Integer stepIndex, String stepType, String method, String endpoint) {
            this.stepIndex = stepIndex;
            this.stepType = stepType;
            this.method = method;
            this.endpoint = endpoint;
        }

        public Builder assertion(String type) { this.assertionType = type; return this; }
        public Builder status(Integer expected, Integer actual) { this.expectedStatus = expected; this.actualStatus = actual; return this; }
        public Builder path(String path) { this.jsonPath = path; return this; }
        public Builder values(String expected, String actual) { this.expected = expected; this.actual = actual; return this; }
        public Builder diff(String kind) { this.diffKind = kind; return this; }
        public Builder numericDiff(Double diff) { this.numericDiff = diff; return this; }
        public Builder timeout(boolean timeout) { this.timeout = timeout; return this; }
        public Builder latency(long ms) { this.latencyMs = ms; return this; }
        public Builder message(String message) { this.message = message; return this; }
        public Builder response(String body) {
            this.responseSnippet = body == null ? null : body.substring(0, Math.min(300, body.length()));
            return this;
        }

        public FailureDetail build() {
            return new FailureDetail(stepIndex, stepType, method, endpoint, assertionType, expectedStatus,
                    actualStatus, jsonPath, expected, actual, diffKind, numericDiff, timeout, latencyMs,
                    message, responseSnippet);
        }
    }
}
