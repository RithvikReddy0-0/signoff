package com.signoff.engine.runner;

/**
 * What a step can see while it runs: the variables so far and the bearer token
 * for this attempt (null when the test only has unauthenticated steps).
 */
public record StepContext(Variables variables, String token, int stepIndex) {
}
