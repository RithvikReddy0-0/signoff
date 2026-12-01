package com.signoff.engine.runner;

import java.util.Map;

/**
 * Final result of one test in a run.
 *
 * @param outcome     PASS, FAIL, ERROR or SKIPPED
 * @param retryPassed null if the first attempt passed (or the test was skipped);
 *                    otherwise whether the single retry passed
 * @param variables   variables at the end of the test, visible to tests that depend on it
 */
public record TestOutcome(String testId, String outcome, Integer httpStatus, long latencyMs,
                          FailureDetail failure, Boolean retryPassed, Map<String, String> variables) {

    public boolean passed() {
        return "PASS".equals(outcome);
    }

    /** Whether dependents may run: the test passed, or its retry did. */
    public boolean usableByDependents() {
        return passed() || Boolean.TRUE.equals(retryPassed);
    }
}
