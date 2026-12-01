package com.signoff.engine.runner;

import com.signoff.engine.testdef.TestDefinition;
import com.signoff.engine.testdef.TestDefinition.Step;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Runs a set of tests against the SUT:
 * - orders them by dependencies (Kahn's algorithm, cycles rejected before anything runs);
 * - skips a test when any dependency did not pass;
 * - gives each test a fresh token and a unique ${uniq} value per attempt;
 * - retries a failed test once and records whether the retry passed.
 * The runner never talks to the database; persisting results is RunService's job.
 */
@Component
public class TestRunner {

    public record RunnableTest(String id, TestDefinition definition) {
    }

    public interface Listener {
        void testFinished(TestOutcome outcome, int done, int total);
    }

    private final Map<String, TestStepRunner> stepRunners;
    private final SutClient sut;

    public TestRunner(List<TestStepRunner> runners, SutClient sut) {
        this.stepRunners = runners.stream().collect(Collectors.toMap(TestStepRunner::type, Function.identity()));
        this.sut = sut;
    }

    public List<TestOutcome> run(List<RunnableTest> tests, Listener listener) {
        Map<String, RunnableTest> byId = new LinkedHashMap<>();
        tests.forEach(t -> byId.put(t.id(), t));
        DependencyGraph graph = new DependencyGraph(byId.values().stream()
                .collect(Collectors.toMap(RunnableTest::id, t -> t.definition().dependsOn())));
        List<String> order = graph.executionOrder();

        Map<String, TestOutcome> finished = new HashMap<>();
        List<TestOutcome> results = new ArrayList<>();
        for (String id : order) {
            TestOutcome outcome = runOne(byId.get(id), graph, finished);
            finished.put(id, outcome);
            results.add(outcome);
            if (listener != null) {
                listener.testFinished(outcome, results.size(), order.size());
            }
        }
        return results;
    }

    private TestOutcome runOne(RunnableTest test, DependencyGraph graph, Map<String, TestOutcome> finished) {
        Map<String, String> inherited = new HashMap<>();
        for (String dep : graph.dependenciesOf(test.id())) {
            TestOutcome depOutcome = finished.get(dep);
            if (!depOutcome.usableByDependents()) {
                FailureDetail why = FailureDetail.at(null, null, null, null).assertion("DEPENDENCY")
                        .message("Skipped because dependency " + dep + " did not pass").build();
                return new TestOutcome(test.id(), "SKIPPED", null, 0, why, null, Map.of());
            }
            inherited.putAll(depOutcome.variables());
        }

        Attempt first = attempt(test.definition(), inherited);
        if (first.outcome.passed()) {
            return finish(test.id(), first, null);
        }
        Attempt retry = attempt(test.definition(), inherited);
        // Keep the first failure as the evidence; a passing retry hints at an environment problem.
        TestOutcome base = finish(test.id(), first, retry.outcome.passed());
        return new TestOutcome(base.testId(), base.outcome(), base.httpStatus(), base.latencyMs(), base.failure(),
                base.retryPassed(), retry.outcome.passed() ? retry.variables.asMap() : Map.of());
    }

    private record Attempt(StepOutcome outcome, long totalLatency, Variables variables) {
    }

    private Attempt attempt(TestDefinition def, Map<String, String> inherited) {
        Variables vars = new Variables(inherited);
        // A unique value per attempt keeps retries from tripping over data the first attempt created.
        vars.put("uniq", UUID.randomUUID().toString().substring(0, 8));
        long total = 0;

        String token = null;
        if (def.needsToken()) {
            SutClient.Response tokenRes = sut.token();
            total += tokenRes.latencyMs();
            token = tokenRes.received() && tokenRes.status() == 200 ? sut.readToken(tokenRes) : null;
            if (token == null) {
                FailureDetail d = FailureDetail.at(null, "rest", "POST", "/auth/token").assertion("AUTH_SETUP")
                        .status(200, tokenRes.received() ? tokenRes.status() : null)
                        .timeout(tokenRes.timedOut()).latency(tokenRes.latencyMs()).response(tokenRes.body())
                        .message("Could not obtain an access token: "
                                + (tokenRes.received() ? "HTTP " + tokenRes.status() : tokenRes.error()))
                        .build();
                return new Attempt(StepOutcome.error(total, d), total, vars);
            }
        }

        StepOutcome last = null;
        List<Step> steps = def.steps();
        for (int i = 0; i < steps.size(); i++) {
            Step step = steps.get(i);
            TestStepRunner runner = stepRunners.get(step.typeOrDefault());
            if (runner == null) {
                throw new IllegalArgumentException("No runner for step type " + step.typeOrDefault());
            }
            last = runner.run(step, new StepContext(vars, token, i));
            total += last.latencyMs();
            if (!last.passed()) {
                return new Attempt(last, total, vars);
            }
        }
        return new Attempt(last, total, vars);
    }

    private TestOutcome finish(String id, Attempt a, Boolean retryPassed) {
        StepOutcome o = a.outcome;
        String outcome = o.passed() ? "PASS" : o.error() ? "ERROR" : "FAIL";
        return new TestOutcome(id, outcome, o.httpStatus(), a.totalLatency, o.failure(), retryPassed,
                a.variables.asMap());
    }
}
