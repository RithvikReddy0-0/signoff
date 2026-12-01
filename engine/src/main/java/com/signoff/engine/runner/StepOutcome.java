package com.signoff.engine.runner;

/**
 * Result of one step.
 *
 * @param error true when no assertion could be evaluated (timeout, connection error):
 *              the test outcome is then ERROR rather than FAIL
 */
public record StepOutcome(boolean passed, boolean error, Integer httpStatus, long latencyMs, FailureDetail failure) {

    public static StepOutcome pass(Integer httpStatus, long latencyMs) {
        return new StepOutcome(true, false, httpStatus, latencyMs, null);
    }

    public static StepOutcome fail(Integer httpStatus, long latencyMs, FailureDetail failure) {
        return new StepOutcome(false, false, httpStatus, latencyMs, failure);
    }

    public static StepOutcome error(long latencyMs, FailureDetail failure) {
        return new StepOutcome(false, true, null, latencyMs, failure);
    }
}
