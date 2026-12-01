package com.signoff.engine.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.signoff.engine.run.RunService;
import com.signoff.engine.run.RunService.RunRequest;
import com.signoff.engine.runner.TestOutcome;
import com.signoff.engine.runner.TestRunner.RunnableTest;
import com.signoff.engine.testdef.TestCase;
import com.signoff.engine.testdef.TestCaseRepository;
import com.signoff.engine.testdef.TestDefinition;
import com.signoff.engine.testdef.TestDefinitionValidator;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * JSON API used by scripts (the triage dataset generator) rather than by people.
 * /api/experiments/run executes test definitions without storing anything.
 */
@RestController
@RequestMapping("/api")
public class ApiController {

    private final TestCaseRepository tests;
    private final RunService runs;
    private final TestDefinitionValidator validator;
    private final ObjectMapper json;

    public ApiController(TestCaseRepository tests, RunService runs, TestDefinitionValidator validator,
                         ObjectMapper json) {
        this.tests = tests;
        this.runs = runs;
        this.validator = validator;
        this.json = json;
    }

    /** status=ALL returns every test; otherwise DRAFT, APPROVED or REJECTED. */
    @GetMapping("/tests")
    public List<Map<String, Object>> tests(@RequestParam(defaultValue = "APPROVED") String status) throws Exception {
        List<TestCase> found = "ALL".equals(status) ? tests.findAll() : tests.findByStatus(status);
        List<Map<String, Object>> out = new ArrayList<>();
        for (TestCase t : found) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", t.id());
            m.put("status", t.status());
            m.put("generated_by", t.generatedBy());
            m.put("definition", json.readTree(t.definitionJson()));
            out.add(m);
        }
        return out;
    }

    public record ExperimentTest(String id, JsonNode definition) {
    }

    public record ExperimentRequest(List<String> bugs, Map<String, Double> faults, List<ExperimentTest> tests) {
    }

    @PostMapping("/experiments/run")
    public ResponseEntity<?> experiment(@RequestBody ExperimentRequest req) {
        List<RunnableTest> toRun = new ArrayList<>();
        for (ExperimentTest t : req.tests()) {
            List<String> errors = validator.validate(t.definition(), null);
            if (!errors.isEmpty()) {
                return ResponseEntity.badRequest().body(Map.of("test", t.id(), "errors", errors));
            }
            toRun.add(new RunnableTest(t.id(), json.convertValue(t.definition(), TestDefinition.class)));
        }
        List<TestOutcome> outcomes = runs.experiment(
                req.bugs() == null ? List.of() : req.bugs(),
                req.faults() == null ? Map.of() : req.faults(), toRun);
        return ResponseEntity.ok(outcomes);
    }

    @PostMapping("/runs")
    public Map<String, Object> startRun(@RequestBody RunRequest req) {
        return Map.of("run_id", runs.startRun(req));
    }
}
