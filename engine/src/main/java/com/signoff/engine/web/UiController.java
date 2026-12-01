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

/** The five server-rendered pages. Controllers stay thin: they read, call one service, redirect. */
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
        return "redirect:/requirements";
    }

    // ------------------------------------------------------------ 1. Requirements

    @GetMapping("/requirements")
    public String requirements(Model model) {
        model.addAttribute("rows", requirements.coverageOverview());
        Map<String, Double> coverage = new TreeMap<>();
        for (String p : List.of("P1", "P2", "P3")) {
            coverage.put(p, readiness.coveragePct(p));
        }
        model.addAttribute("coverage", coverage);
        model.addAttribute("rules", readiness.activeRules());
        return "requirements";
    }

    // ------------------------------------------------------------ 2. Test review

    @GetMapping("/tests")
    public String tests(@RequestParam(required = false) String req, Model model) {
        List<Requirement> all = requirements.findAll();
        Requirement selected = all.stream().filter(r -> r.id().equals(req)).findFirst()
                .orElse(all.isEmpty() ? null : all.get(0));
        model.addAttribute("requirements", all);
        model.addAttribute("selected", selected);
        model.addAttribute("promptVersions", PromptLibrary.VERSIONS);
        if (selected != null) {
            List<Map<String, Object>> rows = new ArrayList<>();
            for (TestCase t : tests.findByRequirement(selected.id())) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("test", t);
                m.put("pretty", pretty(t.definitionJson()));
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
            flash.addFlashAttribute("message", id + " approved by " + reviewer.trim());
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
                flash.addFlashAttribute("message", id + " saved and moved back to DRAFT for a fresh approval.");
            }
        } catch (Exception e) {
            flash.addFlashAttribute("error", "Not saved: " + e.getMessage());
        }
        return "redirect:/tests?req=" + t.requirementId();
    }

    // ------------------------------------------------------------ 3. Run

    @GetMapping("/runs")
    public String runs(Model model) {
        List<Map<String, Object>> all = runs.runs();
        model.addAttribute("runs", all);
        model.addAttribute("bugs", BUGS);
        model.addAttribute("faults", FAULTS);
        model.addAttribute("approvedCount", tests.findByStatus("APPROVED").size());
        model.addAttribute("anyRunning", all.stream().anyMatch(r -> "RUNNING".equals(r.get("STATUS"))));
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
        long id = runService.startRun(new RunRequest(bugs, faults, label.isBlank() ? "UAT" : label));
        flash.addFlashAttribute("message", "Run " + id + " started.");
        return "redirect:/runs";
    }

    // ------------------------------------------------------------ 4. Results and triage

    @GetMapping("/runs/{id}/results")
    public String results(@PathVariable long id, Model model) {
        model.addAttribute("run", runs.run(id).orElseThrow());
        model.addAttribute("results", runs.results(id));
        model.addAttribute("classes", List.of("DEFECT", "BAD_TEST", "ENVIRONMENT"));
        return "results";
    }

    @PostMapping("/runs/{id}/results/{resultId}/override")
    public String override(@PathVariable long id, @PathVariable long resultId, @RequestParam String humanClass,
                           @RequestParam String reviewer, RedirectAttributes flash) {
        if (reviewer.isBlank()) {
            flash.addFlashAttribute("error", "Enter your name: overrides are recorded against a person.");
            return "redirect:/runs/" + id + "/results";
        }
        if (runs.overrideTriage(resultId, humanClass, reviewer.trim()) == 0) {
            runs.overrideUntriaged(resultId, humanClass, reviewer.trim());
        }
        runService.reevaluate(id);
        flash.addFlashAttribute("message", "Classification updated and readiness re-evaluated.");
        return "redirect:/runs/" + id + "/results";
    }

    // ------------------------------------------------------------ 5. Go / No-Go

    @GetMapping("/runs/{id}/verdict")
    public String verdict(@PathVariable long id, Model model) throws Exception {
        model.addAttribute("run", runs.run(id).orElseThrow());
        var verdict = readiness.latestVerdict(id);
        model.addAttribute("verdict", verdict.orElse(null));
        if (verdict.isPresent()) {
            JsonNode summary = json.readTree(verdict.get().get("SUMMARY_JSON").toString());
            List<Map<String, Object>> priorities = new ArrayList<>();
            summary.path("priorities").forEach(p -> priorities.add(json.convertValue(p, Map.class)));
            model.addAttribute("priorities", priorities);
            model.addAttribute("summary", json.convertValue(summary, Map.class));
            model.addAttribute("blockers", readiness.blockers(id));
            model.addAttribute("attention", readiness.needsAttention(id));
        }
        model.addAttribute("rtm", readiness.rtmForRun(id));
        model.addAttribute("passRates", readiness.passRateByPriority(id));
        model.addAttribute("trend", readiness.defectTrend());
        return "verdict";
    }

    private String pretty(String text) {
        try {
            return json.writerWithDefaultPrettyPrinter().writeValueAsString(json.readTree(text));
        } catch (Exception e) {
            return text;
        }
    }
}
