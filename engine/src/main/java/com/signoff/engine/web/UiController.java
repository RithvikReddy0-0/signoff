package com.signoff.engine.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.signoff.engine.llm.GenerationService;
import com.signoff.engine.llm.PromptLibrary;
import com.signoff.engine.readiness.ReadinessRepository;
import com.signoff.engine.requirements.Requirement;
import com.signoff.engine.requirements.RequirementRepository;
import com.signoff.engine.run.RunRepository;
import com.signoff.engine.run.RunService;
import com.signoff.engine.run.RunService.RunRequest;
import com.signoff.engine.testdef.TestCase;
import com.signoff.engine.testdef.TestCaseRepository;
import com.signoff.engine.testdef.TestDefinition;
import com.signoff.engine.testdef.TestDefinitionValidator;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The five server-rendered screens. Controllers stay thin: they read, call one service,
 * and pre-compute only what a template should not (sums, bar widths), then redirect on POST.
 */
@Controller
public class UiController {

    static final List<String> BUGS = List.of("B01", "B02", "B03", "B04", "B05", "B06",
            "B07", "B08", "B09", "B10", "B11", "B12");
    static final List<String> FAULTS = List.of("LATENCY", "HTTP_503", "TOKEN_EXPIRY", "MISSING_SEED");

    private final RequirementRepository requirements;
    private final TestCaseRepository tests;
    private final RunRepository runs;
    private final RunService runService;
    private final ReadinessRepository readiness;
    private final GenerationService generation;
    private final TestDefinitionValidator validator;
    private final ObjectMapper json;

    public UiController(RequirementRepository requirements, TestCaseRepository tests, RunRepository runs,
                        RunService runService, ReadinessRepository readiness, GenerationService generation,
                        TestDefinitionValidator validator, ObjectMapper json) {
        this.requirements = requirements;
        this.tests = tests;
        this.runs = runs;
        this.runService = runService;
        this.readiness = readiness;
        this.generation = generation;
        this.validator = validator;
        this.json = json;
    }

    @GetMapping("/")
    public String home() {
        return "redirect:/runs";
    }

    // ------------------------------------------------------------ Requirements

    @GetMapping("/requirements")
    public String requirements(Model model) {
        List<Map<String, Object>> rows = requirements.coverageOverview();
        model.addAttribute("rows", rows);
        List<Map<String, Object>> coverage = new ArrayList<>();
        for (Map<String, Object> rule : readiness.activeRules()) {
            String p = (String) rule.get("PRIORITY");
            long total = rows.stream().filter(r -> p.equals(r.get("PRIORITY"))).count();
            long covered = rows.stream().filter(r -> p.equals(r.get("PRIORITY")) && num(r.get("APPROVED_TESTS")) > 0).count();
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("priority", p);
            c.put("covered", covered);
            c.put("total", total);
            c.put("pct", readiness.coveragePct(p));
            c.put("required", num(rule.get("MIN_COVERAGE_PCT")));
            coverage.add(c);
        }
        model.addAttribute("coverage", coverage);
        model.addAttribute("coveredCount", rows.stream().filter(r -> num(r.get("APPROVED_TESTS")) > 0).count());
        model.addAttribute("failingCount", rows.stream().filter(r -> num(r.get("FAILING")) > 0).count());
        model.addAttribute("ruleVersion", readiness.activeRules().isEmpty() ? "-" : readiness.activeRules().get(0).get("RULE_SET_VERSION"));
        return "requirements";
    }

    // ------------------------------------------------------------ Test review

    @GetMapping("/tests")
    public String tests(@RequestParam(required = false) String req, Model model) {
        List<Requirement> all = requirements.findAll();
        Requirement selected = all.stream().filter(r -> r.id().equals(req)).findFirst()
                .orElse(all.isEmpty() ? null : all.get(0));
        model.addAttribute("requirements", all);
        model.addAttribute("selected", selected);
        model.addAttribute("promptVersions", PromptLibrary.VERSIONS);
        Map<String, Long> testsPerReq = new TreeMap<>();
        for (TestCase t : tests.findAll()) {
            if (!"REJECTED".equals(t.status())) {
                testsPerReq.merge(t.requirementId(), 1L, Long::sum);
            }
        }
        model.addAttribute("testsPerReq", testsPerReq);
        if (selected != null) {
            List<Map<String, Object>> rows = new ArrayList<>();
            for (TestCase t : tests.findByRequirement(selected.id())) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("test", t);
                m.put("pretty", pretty(t.definitionJson()));
                m.put("steps", steps(t.definitionJson()));
                rows.add(m);
            }
            model.addAttribute("rows", rows);
        }
        return "tests";
    }

    @PostMapping("/tests/generate")
    public String generate(@RequestParam String requirementId, @RequestParam String promptVersion,
                           RedirectAttributes flash) {
        try {
            var s = generation.generateDrafts(requirementId, promptVersion);
            flash.addFlashAttribute("message", s.stored() + " draft tests created" + (s.fromCache() ? " (from cache)" : "")
                    + (s.rejected() > 0 ? "; " + s.rejected() + " rejected as invalid" : "")
                    + ". Review each one before it counts toward sign-off.");
        } catch (RuntimeException e) {
            flash.addFlashAttribute("error", "Could not draft tests: " + e.getMessage());
        }
        return "redirect:/tests?req=" + requirementId;
    }

    @PostMapping("/tests/{id}/approve")
    public String approve(@PathVariable String id, @RequestParam String reviewer, RedirectAttributes flash) {
        TestCase t = tests.findById(id).orElseThrow();
        if (reviewer.isBlank()) {
            flash.addFlashAttribute("error", "Enter your name: approvals are recorded against a person.");
        } else {
            tests.approve(id, reviewer.trim());
            flash.addFlashAttribute("message", id + " approved by " + reviewer.trim() + ".");
        }
        return "redirect:/tests?req=" + t.requirementId();
    }

    @PostMapping("/tests/{id}/reject")
    public String reject(@PathVariable String id, RedirectAttributes flash) {
        TestCase t = tests.findById(id).orElseThrow();
        tests.reject(id);
        flash.addFlashAttribute("message", id + " rejected; it will not be run.");
        return "redirect:/tests?req=" + t.requirementId();
    }

    @PostMapping("/tests/{id}/edit")
    public String edit(@PathVariable String id, @RequestParam String definition, RedirectAttributes flash) {
        TestCase t = tests.findById(id).orElseThrow();
        try {
            JsonNode node = json.readTree(definition);
            List<String> errors = validator.validate(node, t.requirementId());
            if (!errors.isEmpty()) {
                flash.addFlashAttribute("error", "Not saved. " + String.join("; ", errors));
            } else {
                TestDefinition def = validator.parse(node);
                tests.updateDefinition(id, def.title(), node.toString(), def.dependsOn());
                flash.addFlashAttribute("message", id + " saved and moved back to draft for a fresh approval.");
            }
        } catch (Exception e) {
            flash.addFlashAttribute("error", "Not saved: " + e.getMessage());
        }
        return "redirect:/tests?req=" + t.requirementId();
    }

    // ------------------------------------------------------------ Runs (the overview)

    @GetMapping("/runs")
    public String runs(Model model) throws Exception {
        List<Map<String, Object>> all = runs.runs();
        model.addAttribute("runs", all);
        model.addAttribute("bugs", BUGS);
        model.addAttribute("faults", FAULTS);
        model.addAttribute("approvedCount", tests.findByStatus("APPROVED").size());
        model.addAttribute("anyRunning", all.stream().anyMatch(r -> "RUNNING".equals(r.get("STATUS"))));

        // The cycle strip: the last six runs, oldest first, so the story reads left to right.
        List<Map<String, Object>> cycles = new ArrayList<>(all.subList(0, Math.min(6, all.size())));
        java.util.Collections.reverse(cycles);
        model.addAttribute("cycles", cycles);

        Map<String, Object> latest = all.stream().filter(r -> r.get("VERDICT") != null).findFirst().orElse(null);
        model.addAttribute("latest", latest);
        if (latest != null) {
            long id = num(latest.get("ID"));
            var verdict = readiness.latestVerdict(id).orElseThrow();
            model.addAttribute("latestSummary", json.convertValue(json.readTree(verdict.get("SUMMARY_JSON").toString()), Map.class));
            model.addAttribute("latestBlockers", readiness.blockers(id).size());
        }
        return "runs";
    }

    @PostMapping("/runs")
    public String startRun(@RequestParam(required = false) List<String> bugs,
                           @RequestParam Map<String, String> form,
                           @RequestParam(defaultValue = "") String label,
                           RedirectAttributes flash) {
        Map<String, Double> faults = new TreeMap<>();
        for (String f : FAULTS) {
            String value = form.getOrDefault("fault_" + f, "").trim();
            if (!value.isEmpty() && Double.parseDouble(value) > 0) {
                faults.put(f, Double.parseDouble(value));
            }
        }
        long id = runService.startRun(new RunRequest(bugs, faults, label.isBlank() ? "UAT run" : label));
        flash.addFlashAttribute("message", "Run " + id + " started. The verdict appears here when it finishes.");
        return "redirect:/runs";
    }

    // ------------------------------------------------------------ Results and triage

    @GetMapping("/runs/{id}/results")
    public String results(@PathVariable long id, Model model) {
        model.addAttribute("run", runs.run(id).orElseThrow());
        List<Map<String, Object>> results = runs.results(id);
        model.addAttribute("results", results);
        model.addAttribute("classes", List.of("DEFECT", "BAD_TEST", "ENVIRONMENT"));
        long failures = results.stream().filter(r -> isFailure(r.get("OUTCOME"))).count();
        model.addAttribute("total", results.size());
        model.addAttribute("failures", failures);
        model.addAttribute("needReview", results.stream().filter(r -> "Y".equals(r.get("NEEDS_REVIEW"))).count());
        model.addAttribute("defects", results.stream().filter(r -> "DEFECT".equals(r.get("EFFECTIVE_CLASS"))).count());
        model.addAttribute("dismissed", results.stream()
                .filter(r -> "BAD_TEST".equals(r.get("EFFECTIVE_CLASS")) || "ENVIRONMENT".equals(r.get("EFFECTIVE_CLASS"))).count());
        model.addAttribute("skipped", results.stream().filter(r -> "SKIPPED".equals(r.get("OUTCOME"))).count());
        model.addAttribute("verdict", readiness.latestVerdict(id).orElse(null));
        return "results";
    }

    @PostMapping("/runs/{id}/results/{resultId}/override")
    public String override(@PathVariable long id, @PathVariable long resultId, @RequestParam String humanClass,
                           @RequestParam String reviewer, RedirectAttributes flash) {
        if (reviewer.isBlank()) {
            flash.addFlashAttribute("error", "Enter your name: decisions are recorded against a person.");
            return "redirect:/runs/" + id + "/results";
        }
        if (runs.overrideTriage(resultId, humanClass, reviewer.trim()) == 0) {
            runs.overrideUntriaged(resultId, humanClass, reviewer.trim());
        }
        runService.reevaluate(id);
        flash.addFlashAttribute("message", "Decision recorded and the verdict re-evaluated.");
        return "redirect:/runs/" + id + "/results";
    }

    // ------------------------------------------------------------ Go / No-Go

    @GetMapping("/runs/{id}/verdict")
    public String verdict(@PathVariable long id, Model model) throws Exception {
        model.addAttribute("run", runs.run(id).orElseThrow());
        var verdict = readiness.latestVerdict(id);
        model.addAttribute("verdict", verdict.orElse(null));
        if (verdict.isPresent()) {
            JsonNode summary = json.readTree(verdict.get().get("SUMMARY_JSON").toString());
            List<Map<String, Object>> gate = new ArrayList<>();
            summary.path("priorities").forEach(p -> {
                Map<String, Object> g = json.convertValue(p, Map.class);
                // Bars on a 0-100% scale; the tick marks the agreed limit.
                g.put("failFill", Math.min(100, p.path("fail_pct").asDouble()));
                g.put("failOver", p.path("fail_pct").asDouble() > p.path("max_fail_pct").asDouble());
                g.put("covOver", p.path("coverage_pct").asDouble() < p.path("min_coverage_pct").asDouble());
                gate.add(g);
            });
            model.addAttribute("gate", gate);
            model.addAttribute("summary", json.convertValue(summary, Map.class));
            model.addAttribute("blockers", readiness.blockers(id));
            model.addAttribute("attention", readiness.needsAttention(id));
        }
        model.addAttribute("rtm", readiness.rtmForRun(id));
        List<Map<String, Object>> trend = readiness.defectTrend();
        long max = Math.max(1, trend.stream().mapToLong(t -> num(t.get("DEFECTS"))).max().orElse(1));
        trend.forEach(t -> t.put("HEIGHT", Math.round(100.0 * num(t.get("DEFECTS")) / max)));
        model.addAttribute("trend", trend.subList(Math.max(0, trend.size() - 8), trend.size()));
        model.addAttribute("runId", id);
        return "verdict";
    }

    // ------------------------------------------------------------ helpers

    private static boolean isFailure(Object outcome) {
        return "FAIL".equals(outcome) || "ERROR".equals(outcome);
    }

    private static long num(Object o) {
        return o instanceof Number n ? n.longValue() : 0;
    }

    /** A readable summary of each step for reviewers: method, path and what it expects. */
    private List<Map<String, String>> steps(String definitionJson) {
        List<Map<String, String>> out = new ArrayList<>();
        try {
            for (JsonNode s : json.readTree(definitionJson).path("steps")) {
                Map<String, String> m = new LinkedHashMap<>();
                boolean state = "db_state".equals(s.path("type").asText());
                m.put("method", state ? "STATE" : s.path("method").asText());
                m.put("path", state ? s.path("entity").asText() + " " + s.path("filter").toString() : s.path("path").asText());
                JsonNode e = s.path("expect");
                List<String> expect = new ArrayList<>();
                if (e.has("status")) {
                    expect.add(e.path("status").asText());
                }
                if (e.has("count")) {
                    expect.add("count " + e.path("count").asText());
                }
                if (e.path("json").size() > 0) {
                    expect.add(e.path("json").size() + (e.path("json").size() == 1 ? " check" : " checks"));
                }
                m.put("expect", String.join(" · ", expect));
                out.add(m);
            }
        } catch (Exception ignored) {
            // stored definitions are validated on insert
        }
        return out;
    }

    private String pretty(String text) {
        try {
            return json.writerWithDefaultPrettyPrinter().writeValueAsString(json.readTree(text));
        } catch (Exception e) {
            return text;
        }
    }
}
