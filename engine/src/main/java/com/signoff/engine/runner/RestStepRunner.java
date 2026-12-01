package com.signoff.engine.runner;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.signoff.engine.testdef.TestDefinition.Expect;
import com.signoff.engine.testdef.TestDefinition.Step;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/** Calls an API endpoint and checks status, body fields, then saves variables. */
@Component
public class RestStepRunner implements TestStepRunner {

    private final SutClient sut;
    private final ObjectMapper json;

    public RestStepRunner(SutClient sut, ObjectMapper json) {
        this.sut = sut;
        this.json = json;
    }

    @Override
    public String type() {
        return "rest";
    }

    @Override
    public StepOutcome run(Step step, StepContext ctx) {
        String endpoint = ResponseChecks.endpoint(step.path());
        String path;
        Map<String, String> headers;
        JsonNode body;
        try {
            path = ctx.variables().resolve(step.path());
            headers = new LinkedHashMap<>(ctx.variables().resolve(step.headers()));
            body = ctx.variables().resolve(step.body());
        } catch (Variables.UnknownVariableException e) {
            return StepOutcome.fail(null, 0, FailureDetail.at(ctx.stepIndex(), type(), step.method(), endpoint)
                    .assertion("VARIABLE").diff("MISSING").message(e.getMessage()).build());
        }
        if (step.authenticated() && ctx.token() != null) {
            headers.put("Authorization", "Bearer " + ctx.token());
        }

        SutClient.Response res = sut.send(step.method(), path, headers, body);
        var failure = (java.util.function.Supplier<FailureDetail.Builder>) () ->
                FailureDetail.at(ctx.stepIndex(), type(), step.method(), endpoint)
                        .status(expectedStatus(step.expect()), res.received() ? res.status() : null)
                        .latency(res.latencyMs()).response(res.body());

        if (res.timedOut()) {
            return StepOutcome.error(res.latencyMs(), failure.get().assertion("TIMEOUT").timeout(true)
                    .message(res.error()).build());
        }
        if (!res.received()) {
            return StepOutcome.error(res.latencyMs(), failure.get().assertion("CONNECTION_ERROR")
                    .message(res.error()).build());
        }

        Integer expected = expectedStatus(step.expect());
        if (expected != null && expected != res.status()) {
            return StepOutcome.fail(res.status(), res.latencyMs(), failure.get().assertion("STATUS")
                    .diff("VALUE_MISMATCH").values(String.valueOf(expected), String.valueOf(res.status()))
                    .message("Expected HTTP " + expected + " but got " + res.status() + errorCode(res.body()))
                    .build());
        }

        JsonNode responseJson = ResponseChecks.parse(json, res.body());
        Optional<FailureDetail> jsonFailure = ResponseChecks.checkJson(responseJson,
                step.expect() == null ? java.util.List.of() : step.expect().json(), ctx.variables(), failure);
        if (jsonFailure.isPresent()) {
            return StepOutcome.fail(res.status(), res.latencyMs(), jsonFailure.get());
        }

        Optional<String> missing = ResponseChecks.save(responseJson, step.save(), ctx.variables());
        if (missing.isPresent()) {
            return StepOutcome.fail(res.status(), res.latencyMs(), failure.get().assertion("JSON_EXISTS")
                    .path(step.save().get(missing.get())).diff("MISSING")
                    .message("Could not save ${" + missing.get() + "}: " + step.save().get(missing.get())
                            + " not found in response").build());
        }
        return StepOutcome.pass(res.status(), res.latencyMs());
    }

    private static Integer expectedStatus(Expect expect) {
        return expect == null ? null : expect.status();
    }

    /** Adds the API's error code to the message: "got 422 (CREDIT_LIMIT_EXCEEDED)". */
    private String errorCode(String body) {
        JsonNode node = ResponseChecks.parse(json, body);
        String code = node.path("error").asText("");
        return code.isEmpty() ? "" : " (" + code + ")";
    }
}
