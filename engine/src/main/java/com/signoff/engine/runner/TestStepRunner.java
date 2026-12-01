package com.signoff.engine.runner;

import com.signoff.engine.testdef.TestDefinition.Step;

/**
 * Strategy for executing one kind of step. The {@link TestRunner} picks the
 * implementation whose {@link #type()} matches the step's "type" field, so a
 * new kind of check (say, a message queue) is a new class, not a new if-branch.
 */
public interface TestStepRunner {

    /** The step type this runner handles, e.g. "rest" or "db_state". */
    String type();

    StepOutcome run(Step step, StepContext context);
}
