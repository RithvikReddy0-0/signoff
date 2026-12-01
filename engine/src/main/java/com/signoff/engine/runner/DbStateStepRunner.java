package com.signoff.engine.runner;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.signoff.engine.testdef.TestDefinition.Step;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Asserts on what the system actually stored, not on what the API answered.
 * Example: after sending the same order twice with one Idempotency-Key, exactly
 * one order must exist for the customer. Reads through the SUT's read-only state
 * endpoint (the SUT keeps its data in memory, so there is no database to query).
 */
@Component
public class DbStateStepRunner implements TestStepRunner {

    private final SutClient sut;
    private final ObjectMapper json;

    public DbStateStepRunner(SutClient sut, ObjectMapper json) {
        this.sut = sut;
        this.json = json;
    }

    @Override
    public String type() {
        return "db_state";
    }

    @Override
    public StepOutcome run(Step step, StepContext ctx) {
        String endpoint = "/state/" + step.entity();
        Map<String, String> filter;
        try {
            filter = ctx.variables().resolve(step.filter());
        } catch (Variables.UnknownVariableException e) {
            return StepOutcome.fail(null, 0, FailureDetail.at(ctx.stepIndex(), type(), "GET", endpoint)
                    .assertion("VARIABLE").diff("MISSING").message(e.getMessage()).build());
        }

        SutClient.Response res = sut.state(step.entity(), filter);
        Supplier<FailureDetail.Builder> failure = () -> FailureDetail.at(ctx.stepIndex(), type(), "GET", endpoint)
                .latency(res.latencyMs()).response(res.body());
        if (!res.received() || res.status() != 200) {
            return StepOutcome.error(res.latencyMs(), failure.get().assertion("CONNECTION_ERROR")
                    .timeout(res.timedOut())
                    .message("State query failed: " + (res.received() ? "HTTP " + res.status() : res.error()))
                    .build());
        }

        JsonNode state = ResponseChecks.parse(json, res.body());
        Integer expectedCount = step.expect() == null ? null : step.expect().count();
        int actualCount = state.path("count").asInt();
        if (expectedCount != null && expectedCount != actualCount) {
            return StepOutcome.fail(200, res.latencyMs(), failure.get().assertion("STATE_COUNT").path("$.count")
                    .diff("VALUE_MISMATCH").values(String.valueOf(expectedCount), String.valueOf(actualCount))
                    .numericDiff((double) Math.abs(actualCount - expectedCount))
                    .message("Expected " + expectedCount + " " + step.entity() + " but found " + actualCount)
                    .build());
        }

        Optional<FailureDetail> jsonFailure = ResponseChecks.checkJson(state,
                step.expect() == null ? List.of() : step.expect().json(), ctx.variables(), failure);
        if (jsonFailure.isPresent()) {
            return StepOutcome.fail(200, res.latencyMs(), jsonFailure.get());
        }
        Optional<String> missing = ResponseChecks.save(state, step.save(), ctx.variables());
        if (missing.isPresent()) {
            return StepOutcome.fail(200, res.latencyMs(), failure.get().assertion("JSON_EXISTS").diff("MISSING")
                    .message("Could not save ${" + missing.get() + "} from state").build());
        }
        return StepOutcome.pass(200, res.latencyMs());
    }
}
