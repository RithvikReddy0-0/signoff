package com.signoff.engine.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.signoff.engine.llm.LlmClient;
import com.signoff.engine.llm.LlmConfig;
import com.signoff.engine.llm.PromptLibrary;
import com.signoff.engine.llm.TestGenerator;
import com.signoff.engine.requirements.Requirement;
import com.signoff.engine.requirements.RequirementParser;
import com.signoff.engine.runner.DbStateStepRunner;
import com.signoff.engine.runner.RestStepRunner;
import com.signoff.engine.runner.SutClient;
import com.signoff.engine.runner.TestOutcome;
import com.signoff.engine.runner.TestRunner;
import com.signoff.engine.runner.TestRunner.RunnableTest;
import com.signoff.engine.testdef.TestDefinition;
import com.signoff.engine.testdef.TestDefinitionValidator;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Compares prompt versions on what matters for UAT:
 * <ul>
 *   <li>bug detection rate: share of the 12 seeded bugs caught by at least one test
 *       (a test only "catches" a bug if it passes on the clean SUT and fails with the bug on);</li>
 *   <li>false failure rate: share of tests failing on the clean SUT (invented expectations);</li>
 *   <li>AC coverage: share of acceptance criteria claimed by at least one valid test;</li>
 *   <li>cost and latency of generation.</li>
 * </ul>
 * Plain Java on purpose (no Spring, no database): it only needs the LLM, the runner and a SUT.
 * Run with eval/run_eval.ps1 or eval/run_eval.sh, which start the SUT first.
 *
 * Usage: EvalHarness [--prompts v1,v2,v3] [--sut http://localhost:8081] [--out eval]
 */
public final class EvalHarness {

    static final List<String> BUGS = List.of("B01", "B02", "B03", "B04", "B05", "B06",
            "B07", "B08", "B09", "B10", "B11", "B12");

    /** USD per million tokens (input, output), from Anthropic's published price list. */
    static final Map<String, double[]> PRICES = Map.of(
            "claude-opus-5-5", new double[]{4.00, 20.00},
            "claude-sonnet-5-5", new double[]{2.00, 10.00},
            "claude-haiku-5-5", new double[]{0.10, 0.50});

    public static void main(String[] args) throws Exception {
        Map<String, String> opts = parseArgs(args);
        List<String> versions = List.of(opts.getOrDefault("prompts", "v1,v2,v3").split(","));
        Path out = Path.of(opts.getOrDefault("out", "eval"));
        Path repo = Path.of(opts.getOrDefault("repo", "."));
        String sutUrl = opts.getOrDefault("sut", "http://localhost:8081");

        ObjectMapper json = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
        TestDefinitionValidator validator = new TestDefinitionValidator(json);
        SutClient sut = new SutClient(json, sutUrl, "uat-client", "uat-secret");
        TestRunner runner = new TestRunner(List.of(new RestStepRunner(sut, json), new DbStateStepRunner(sut, json)), sut);

        List<Requirement> requirements = RequirementParser.parse(
                Files.readString(repo.resolve("requirements/requirements.md")));
        List<JsonNode> examples = loadExamples(repo.resolve("engine/fixtures"), json);
        Path cacheDir = out.resolve("cache");

        // The LLM is only created if some answer is not cached yet, so a fully cached eval needs no key.
        LlmClient llm = needsLlm(versions, requirements, cacheDir)
                ? LlmConfig.create(env("LLM_PROVIDER", "anthropic"), env("LLM_MODEL", "claude-opus-5-5"),
                16000, System.getenv("ANTHROPIC_API_KEY"))
                : new CacheOnlyClient();

        List<Map<String, Object>> rows = new ArrayList<>();
        for (String version : versions) {
            rows.add(evaluate(version, requirements, new TestGenerator(llm, validator, json, cacheDir, examples),
                    runner, sut));
        }

        Files.createDirectories(out.resolve("results"));
        json.writeValue(out.resolve("results/metrics.json").toFile(), rows);
        Files.writeString(out.resolve("results/metrics_table.md"), table(rows), StandardCharsets.UTF_8);
        System.out.println(table(rows));
        System.out.println("Wrote " + out.resolve("results/metrics.json") + " and metrics_table.md");
    }

    static Map<String, Object> evaluate(String version, List<Requirement> requirements, TestGenerator generator,
                                        TestRunner runner, SutClient sut) {
        List<RunnableTest> tests = new ArrayList<>();
        Set<String> coveredAc = new LinkedHashSet<>();
        long inTokens = 0;
        long outTokens = 0;
        long latency = 0;
        int rejected = 0;
        int retries = 0;
        String model = null;
        for (Requirement req : requirements) {
            TestGenerator.Result r = generator.generate(req, version);
            model = r.model();
            inTokens += r.inputTokens();
            outTokens += r.outputTokens();
            latency += r.latencyMs();
            rejected += r.rejectedTests();
            retries += r.attempts().size() - 1;
            int n = 0;
            for (JsonNode def : r.tests()) {
                String id = "G-" + version + "-" + req.id() + "-" + String.format("%02d", ++n);
                tests.add(new RunnableTest(id, new ObjectMapper().convertValue(def, TestDefinition.class)));
                def.path("covers_ac").forEach(ac -> coveredAc.add(req.id() + ":" + ac.asText()));
            }
        }
        Set<String> allAc = requirements.stream()
                .flatMap(r -> r.acceptanceCriteria().stream().map(ac -> r.id() + ":" + ac.id()))
                .collect(Collectors.toCollection(LinkedHashSet::new));
        coveredAc.retainAll(allAc); // ignore ACs the model invented

        sut.configure(List.of(), Map.of());
        Set<String> failingOnClean = failing(runner.run(tests, null));
        List<RunnableTest> trustworthy = tests.stream().filter(t -> !failingOnClean.contains(t.id())).toList();

        Map<String, List<String>> caughtBy = new LinkedHashMap<>();
        for (String bug : BUGS) {
            sut.configure(List.of(bug), Map.of());
            caughtBy.put(bug, new ArrayList<>(failing(runner.run(trustworthy, null))));
        }
        sut.configure(List.of(), Map.of());
        long detected = caughtBy.values().stream().filter(l -> !l.isEmpty()).count();

        double[] price = PRICES.getOrDefault(model, new double[]{Double.NaN, Double.NaN});
        double cost = inTokens / 1e6 * price[0] + outTokens / 1e6 * price[1];

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("prompt_version", version);
        row.put("model", model);
        row.put("valid_tests", tests.size());
        row.put("rejected_tests", rejected);
        row.put("retries", retries);
        row.put("bug_detection_rate", (double) detected / BUGS.size());
        row.put("bugs_detected", detected);
        row.put("false_failure_rate", tests.isEmpty() ? 0.0 : (double) failingOnClean.size() / tests.size());
        row.put("tests_failing_on_clean", new ArrayList<>(failingOnClean));
        row.put("ac_coverage", (double) coveredAc.size() / allAc.size());
        row.put("input_tokens", inTokens);
        row.put("output_tokens", outTokens);
        row.put("cost_usd", cost);
        row.put("generation_latency_ms", latency);
        row.put("caught_by", caughtBy);
        row.put("date", LocalDate.now().toString());
        return row;
    }

    static Set<String> failing(List<TestOutcome> outcomes) {
        return outcomes.stream().filter(o -> !o.passed()).map(TestOutcome::testId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    static String table(List<Map<String, Object>> rows) {
        StringBuilder sb = new StringBuilder();
        sb.append("| Prompt | Model | Valid tests | Rejected | Retries | Bug detection | False failures | AC coverage | Cost (USD) | Generation time (s) |\n");
        sb.append("|---|---|---|---|---|---|---|---|---|---|\n");
        for (Map<String, Object> r : rows) {
            sb.append(String.format(Locale.ROOT, "| %s | %s | %d | %d | %d | %d/12 (%.0f%%) | %.1f%% | %.1f%% | %.4f | %.1f |%n",
                    r.get("prompt_version"), r.get("model"), r.get("valid_tests"), r.get("rejected_tests"),
                    r.get("retries"), r.get("bugs_detected"), 100 * (double) r.get("bug_detection_rate"),
                    100 * (double) r.get("false_failure_rate"), 100 * (double) r.get("ac_coverage"),
                    r.get("cost_usd"), ((Long) r.get("generation_latency_ms")) / 1000.0));
        }
        return sb.toString();
    }

    static boolean needsLlm(List<String> versions, List<Requirement> reqs, Path cacheDir) {
        return versions.stream().anyMatch(v -> reqs.stream()
                .anyMatch(r -> !Files.exists(cacheDir.resolve(v).resolve(r.id() + ".json"))));
    }

    static List<JsonNode> loadExamples(Path fixtures, ObjectMapper json) throws Exception {
        List<JsonNode> out = new ArrayList<>();
        try (Stream<Path> files = Files.list(fixtures)) {
            for (Path f : files.sorted().toList()) {
                JsonNode node = json.readTree(f.toFile());
                if (!node.has("depends_on")) {
                    ((com.fasterxml.jackson.databind.node.ObjectNode) node).remove("id");
                    out.add(node);
                }
            }
        }
        return out;
    }

    private static Map<String, String> parseArgs(String[] args) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < args.length; i += 2) {
            m.put(args[i].replaceFirst("^--", ""), args[i + 1]);
        }
        return m;
    }

    private static String env(String name, String fallback) {
        String v = System.getenv(name);
        return v == null || v.isBlank() ? fallback : v;
    }

    /** Used when every answer is cached: any call to it would be a bug. */
    static final class CacheOnlyClient implements LlmClient {
        @Override
        public Completion complete(String system, List<Turn> conversation) {
            throw new IllegalStateException("Expected a cached answer");
        }

        @Override
        public String modelName() {
            return "cached";
        }
    }

    private EvalHarness() {
    }
}
