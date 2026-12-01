package com.signoff.engine.runner;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.signoff.engine.runner.TestRunner.RunnableTest;
import com.signoff.engine.testdef.TestDefinition;
import com.signoff.engine.testdef.TestDefinition.Expect;
import com.signoff.engine.testdef.TestDefinition.Step;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Runner behaviour with a scripted step runner instead of a real SUT: ordering,
 * skipping, retries and variable passing between dependent tests.
 */
class TestRunnerTest {

    /** Plays back a queue of outcomes per test title, and records what ran. */
    static class ScriptedRunner implements TestStepRunner {
        final Map<String, Deque<Boolean>> script;
        final List<String> calls = new ArrayList<>();

        ScriptedRunner(Map<String, List<Boolean>> script) {
            this.script = new java.util.HashMap<>();
            script.forEach((k, v) -> this.script.put(k, new ArrayDeque<>(v)));
        }

        @Override
        public String type() {
            return "rest";
        }

        @Override
        public StepOutcome run(Step step, StepContext ctx) {
            String name = step.path();
            calls.add(name + " uniq=" + ctx.variables().asMap().get("uniq"));
            Deque<Boolean> queue = script.get(name);
            boolean pass = queue == null || queue.isEmpty() || queue.poll();
            if (pass) {
                ctx.variables().put("from_" + name.substring(1), "value-" + name.substring(1));
                return StepOutcome.pass(200, 5);
            }
            return StepOutcome.fail(500, 5, FailureDetail.at(0, "rest", "GET", name).assertion("STATUS")
                    .message("scripted failure").build());
        }
    }

    /** A SutClient that never touches the network: tests below only use auth=false steps. */
    static SutClient offlineSut() {
        return new SutClient(new ObjectMapper(), "http://unused", "id", "secret");
    }

    static RunnableTest test(String id, String... dependsOn) {
        Step step = new Step("rest", "GET", "/" + id, null, null, false, null, null, null, new Expect(200, null, null));
        return new RunnableTest(id, new TestDefinition(id + " title", "REQ-001", List.of("AC1"), List.of(dependsOn),
                List.of(step)));
    }

    @Test
    void dependentsAreSkippedWhenADependencyFails() {
        ScriptedRunner steps = new ScriptedRunner(Map.of("/A", List.of(false, false)));
        TestRunner runner = new TestRunner(List.of(steps), offlineSut());

        List<TestOutcome> out = runner.run(List.of(test("B", "A"), test("A"), test("C", "B"), test("D")), null);

        assertThat(out).extracting(TestOutcome::testId).containsExactly("A", "B", "C", "D");
        assertThat(out).extracting(TestOutcome::outcome).containsExactly("FAIL", "SKIPPED", "SKIPPED", "PASS");
        assertThat(out.get(0).retryPassed()).isFalse();
        assertThat(out.get(1).failure().message()).contains("dependency A");
    }

    @Test
    void failedTestIsRetriedOnceAndRetryPassIsRecorded() {
        ScriptedRunner steps = new ScriptedRunner(Map.of("/A", List.of(false, true)));
        TestRunner runner = new TestRunner(List.of(steps), offlineSut());

        List<TestOutcome> out = runner.run(List.of(test("A"), test("B", "A")), null);

        assertThat(out.get(0).outcome()).isEqualTo("FAIL");
        assertThat(out.get(0).retryPassed()).isTrue();
        // B may run because A's retry passed, and B sees the variables A saved on the retry.
        assertThat(out.get(1).outcome()).isEqualTo("PASS");
        assertThat(out.get(1).variables()).containsEntry("from_A", "value-A");
        // two attempts of A, each with its own ${uniq}
        List<String> aCalls = steps.calls.stream().filter(c -> c.startsWith("/A")).toList();
        assertThat(aCalls).hasSize(2);
        assertThat(aCalls.get(0)).isNotEqualTo(aCalls.get(1));
    }

    @Test
    void passingTestHasNoRetryFlag() {
        TestRunner runner = new TestRunner(List.of(new ScriptedRunner(Map.of())), offlineSut());
        TestOutcome only = runner.run(List.of(test("A")), null).get(0);
        assertThat(only.outcome()).isEqualTo("PASS");
        assertThat(only.retryPassed()).isNull();
    }

    @Test
    void cycleStopsTheRunBeforeAnythingExecutes() {
        ScriptedRunner steps = new ScriptedRunner(Map.of());
        TestRunner runner = new TestRunner(List.of(steps), offlineSut());
        assertThatThrownBy(() -> runner.run(List.of(test("A", "B"), test("B", "A"), test("C")), null))
                .isInstanceOf(DependencyGraph.CycleException.class);
        assertThat(steps.calls).isEmpty();
    }

    @Test
    void progressIsReportedPerTest() {
        TestRunner runner = new TestRunner(List.of(new ScriptedRunner(Map.of())), offlineSut());
        List<String> progress = new ArrayList<>();
        runner.run(List.of(test("A"), test("B")), (o, done, total) -> progress.add(done + "/" + total));
        assertThat(progress).containsExactly("1/2", "2/2");
    }
}
