package com.signoff.engine.run;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.signoff.engine.readiness.ReadinessRepository;
import com.signoff.engine.runner.SutClient;
import com.signoff.engine.runner.TestOutcome;
import com.signoff.engine.runner.TestRunner;
import com.signoff.engine.runner.TestRunner.RunnableTest;
import com.signoff.engine.testdef.TestCase;
import com.signoff.engine.testdef.TestCaseRepository;
import com.signoff.engine.testdef.TestDefinition;
import com.signoff.engine.triage.TriageClient;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;

/**
 * Orchestrates a UAT run end to end:
 * configure SUT -> run approved tests -> save results -> triage failures -> evaluate readiness.
 * Runs are executed one at a time because bug/fault switches are global to the SUT.
 */
@Service
public class RunService {

    private static final Logger log = LoggerFactory.getLogger(RunService.class);

    public record RunRequest(List<String> bugs, Map<String, Double> faults, String environmentLabel) {
        public RunRequest {
            bugs = bugs == null ? List.of() : List.copyOf(bugs);
            faults = faults == null ? Map.of() : new TreeMap<>(faults);
        }
    }

    private final TestCaseRepository tests;
    private final RunRepository runs;
    private final ReadinessRepository readiness;
    private final TestRunner runner;
    private final SutClient sut;
    private final TriageClient triage;
    private final ObjectMapper json;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> new Thread(r, "uat-run"));
    private final ReentrantLock sutLock = new ReentrantLock();

    public RunService(TestCaseRepository tests, RunRepository runs, ReadinessRepository readiness,
                      TestRunner runner, SutClient sut, TriageClient triage, ObjectMapper json) {
        this.tests = tests;
        this.runs = runs;
        this.readiness = readiness;
        this.runner = runner;
        this.sut = sut;
        this.triage = triage;
        this.json = json;
    }

    /** Creates the run row and executes it in the background; returns the run id at once. */
    public long startRun(RunRequest request) {
        List<RunnableTest> approved = approvedTests();
        long runId = runs.createRun(String.join(",", request.bugs()), describe(request.faults()),
                request.environmentLabel(), approved.size());
        executor.submit(() -> execute(runId, request, approved));
        return runId;
    }

    /** Same as startRun but waits for the verdict. Used by tests and the CLI. */
    public long runAndWait(RunRequest request) {
        List<RunnableTest> approved = approvedTests();
        long runId = runs.createRun(String.join(",", request.bugs()), describe(request.faults()),
                request.environmentLabel(), approved.size());
        execute(runId, request, approved);
        return runId;
    }

    /**
     * Runs arbitrary test definitions without storing anything. Used by the eval
     * harness and the triage dataset generator, which need raw outcomes only.
     */
    public List<TestOutcome> experiment(List<String> bugs, Map<String, Double> faults, List<RunnableTest> toRun) {
        sutLock.lock();
        try {
            sut.configure(bugs, faults);
            return runner.run(toRun, null);
        } finally {
            sutLock.unlock();
        }
    }

    private void execute(long runId, RunRequest request, List<RunnableTest> approved) {
        sutLock.lock();
        try {
            sut.configure(request.bugs(), request.faults());
            List<TestOutcome> outcomes = runner.run(approved, (o, done, total) -> runs.progress(runId, done));
            // Back to a clean SUT so a forgotten fault does not leak into the next manual check.
            sut.configure(List.of(), Map.of());
            runs.saveResults(runId, outcomes);
            triageFailures(runId);
            readiness.evaluateRun(runId);
            runs.finish(runId, "COMPLETED");
            log.info("Run {} completed: {} tests", runId, outcomes.size());
        } catch (RuntimeException e) {
            log.error("Run {} failed", runId, e);
            runs.finish(runId, "FAILED");
        } finally {
            sutLock.unlock();
        }
    }

    /** Asks the triage model about each failure; failures it cannot classify stay untriaged. */
    void triageFailures(long runId) {
        for (Map<String, Object> f : runs.failuresToTriage(runId)) {
            ObjectNode payload = json.createObjectNode();
            try {
                Object detail = f.get("FAILURE_DETAIL");
                if (detail != null) {
                    payload.setAll((ObjectNode) json.readTree(detail.toString()));
                }
            } catch (Exception e) {
                log.warn("Unreadable failure detail for result {}", f.get("RESULT_ID"));
            }
            payload.put("test_id", String.valueOf(f.get("TEST_ID")));
            payload.put("outcome", String.valueOf(f.get("OUTCOME")));
            payload.put("retry_passed", "Y".equals(f.get("RETRY_PASSED")));
            long resultId = ((Number) f.get("RESULT_ID")).longValue();
            triage.classify(payload).ifPresent(p ->
                    runs.saveTriage(resultId, p.predictedClass(), p.confidence(), p.modelVersion()));
        }
    }

    /** Re-evaluates after a human changed a triage class. */
    public long reevaluate(long runId) {
        return readiness.evaluateRun(runId);
    }

    public List<RunnableTest> approvedTests() {
        return toRunnable(tests.findByStatus("APPROVED"));
    }

    public List<RunnableTest> toRunnable(List<TestCase> cases) {
        return cases.stream().map(t -> new RunnableTest(t.id(), parse(t.definitionJson()))).toList();
    }

    private TestDefinition parse(String definitionJson) {
        try {
            JsonNode node = json.readTree(definitionJson);
            return json.treeToValue(node, TestDefinition.class);
        } catch (Exception e) {
            throw new IllegalStateException("Stored test definition is not valid JSON", e);
        }
    }

    static String describe(Map<String, Double> faults) {
        return faults.entrySet().stream().map(e -> e.getKey() + ":" + e.getValue())
                .collect(Collectors.joining(","));
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }
}
