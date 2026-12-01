package com.signoff.engine.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.signoff.engine.requirements.Requirement;
import com.signoff.engine.testdef.TestDefinitionValidator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Drafts acceptance tests for one requirement with one prompt version.
 * <ol>
 *   <li>If a cached response exists for (prompt version, requirement), reuse it: the eval can be
 *       rerun without paying for the same answer twice.</li>
 *   <li>Otherwise ask the model, then validate every test against the JSON Schema.</li>
 *   <li>If anything is invalid, send the errors back and ask again (at most 2 retries).</li>
 *   <li>Keep only the tests that are valid in the last answer.</li>
 * </ol>
 * Token usage of every attempt is logged and kept in the cache file.
 */
public class TestGenerator {

    private static final Logger log = LoggerFactory.getLogger(TestGenerator.class);
    static final int MAX_RETRIES = 2;

    public record Attempt(long inputTokens, long outputTokens, long latencyMs, List<String> errors) {
    }

    /** Outcome of one generation: valid tests plus what it cost to get them. */
    public record Result(String promptVersion, String requirementId, String model, List<JsonNode> tests,
                         int rejectedTests, List<Attempt> attempts, boolean fromCache) {
        public long inputTokens() {
            return attempts.stream().mapToLong(Attempt::inputTokens).sum();
        }

        public long outputTokens() {
            return attempts.stream().mapToLong(Attempt::outputTokens).sum();
        }

        public long latencyMs() {
            return attempts.stream().mapToLong(Attempt::latencyMs).sum();
        }
    }

    private final LlmClient llm;
    private final TestDefinitionValidator validator;
    private final ObjectMapper json;
    private final Path cacheDir;
    private final List<JsonNode> examples;

    /**
     * @param examples approved tests shown to few-shot prompts (v2, v3); never from the
     *                 requirement being generated, see {@link #examplesFor}
     */
    public TestGenerator(LlmClient llm, TestDefinitionValidator validator, ObjectMapper json, Path cacheDir,
                         List<JsonNode> examples) {
        this.llm = llm;
        this.validator = validator;
        this.json = json;
        this.cacheDir = cacheDir;
        this.examples = examples;
    }

    public Result generate(Requirement requirement, String promptVersion) {
        Path cacheFile = cacheDir.resolve(promptVersion).resolve(requirement.id() + ".json");
        if (Files.exists(cacheFile)) {
            return readCache(cacheFile);
        }

        String system = "You write precise, machine-checkable acceptance tests. Reply with JSON only.";
        List<LlmClient.Turn> conversation = new ArrayList<>();
        conversation.add(LlmClient.Turn.user(buildPrompt(requirement, promptVersion)));

        List<Attempt> attempts = new ArrayList<>();
        List<JsonNode> valid = List.of();
        int rejected = 0;
        String lastText = null;
        for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
            LlmClient.Completion c = llm.complete(system, conversation);
            lastText = c.text();
            Validation v = validate(c.text(), requirement.id());
            attempts.add(new Attempt(c.inputTokens(), c.outputTokens(), c.latencyMs(), v.errors));
            log.info("LLM {} {} attempt {}: {} in / {} out tokens, {} ms, {} valid, {} errors",
                    promptVersion, requirement.id(), attempt + 1, c.inputTokens(), c.outputTokens(),
                    c.latencyMs(), v.valid.size(), v.errors.size());
            valid = v.valid;
            rejected = v.rejected;
            if (v.errors.isEmpty()) {
                break;
            }
            // Feed the exact validation errors back; the model fixes its own JSON.
            conversation.add(LlmClient.Turn.assistant(c.text()));
            conversation.add(LlmClient.Turn.user("""
                    Your answer did not pass validation. Fix these problems and send the complete \
                    corrected {"tests": [...]} JSON again, with no other text:
                    """ + String.join("\n", v.errors)));
        }

        Result result = new Result(promptVersion, requirement.id(), llm.modelName(), valid, rejected, attempts, false);
        writeCache(cacheFile, result, lastText);
        return result;
    }

    String buildPrompt(Requirement requirement, String promptVersion) {
        String reqText = "## " + requirement.id() + " — " + requirement.title() + "\n"
                + "Priority: " + requirement.priority() + "\n"
                + "Description: " + requirement.description() + "\n"
                + "Acceptance criteria:\n" + requirement.criteriaText();
        return PromptLibrary.render(PromptLibrary.load(promptVersion + ".txt"), Map.of(
                "API_REFERENCE", PromptLibrary.load("api_reference.md"),
                "FORMAT", PromptLibrary.load("format.md"),
                "EXAMPLES", examplesFor(requirement.id()),
                "REQUIREMENT", reqText));
    }

    /** Two example tests from other requirements, so the model cannot copy the answer. */
    String examplesFor(String requirementId) {
        List<String> picked = examples.stream()
                .filter(e -> !requirementId.equals(e.path("requirement_id").asText()))
                .limit(2)
                .map(JsonNode::toPrettyString)
                .toList();
        return String.join("\n\n", picked);
    }

    private record Validation(List<JsonNode> valid, int rejected, List<String> errors) {
    }

    private Validation validate(String text, String requirementId) {
        JsonNode root;
        try {
            root = json.readTree(extractJson(text));
        } catch (Exception e) {
            return new Validation(List.of(), 0, List.of("The answer is not valid JSON: " + e.getMessage()));
        }
        JsonNode tests = root.path("tests");
        if (!tests.isArray() || tests.isEmpty()) {
            return new Validation(List.of(), 0, List.of("Expected a non-empty \"tests\" array at the top level"));
        }
        List<JsonNode> valid = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        int rejected = 0;
        for (int i = 0; i < tests.size(); i++) {
            JsonNode t = tests.get(i);
            List<String> e = new ArrayList<>(validator.validate(t, requirementId));
            if (t.has("depends_on") && !t.path("depends_on").isEmpty()) {
                e.add("generated tests must be self-contained: remove depends_on");
            }
            if (e.isEmpty()) {
                valid.add(t);
            } else {
                rejected++;
                int index = i;
                e.forEach(msg -> errors.add("tests[" + index + "]: " + msg));
            }
        }
        return new Validation(valid, rejected, errors);
    }

    /** Tolerates a model that wraps JSON in markdown fences or a sentence. */
    static String extractJson(String text) {
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end < start) {
            throw new IllegalArgumentException("no JSON object found");
        }
        return text.substring(start, end + 1);
    }

    private void writeCache(Path file, Result r, String rawText) {
        try {
            Files.createDirectories(file.getParent());
            ObjectNode node = json.createObjectNode();
            node.put("prompt_version", r.promptVersion());
            node.put("requirement_id", r.requirementId());
            node.put("model", r.model());
            node.put("rejected_tests", r.rejectedTests());
            node.set("attempts", json.valueToTree(r.attempts()));
            ArrayNode tests = node.putArray("tests");
            r.tests().forEach(tests::add);
            node.put("last_raw_response", rawText);
            json.writerWithDefaultPrettyPrinter().writeValue(file.toFile(), node);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private Result readCache(Path file) {
        try {
            JsonNode node = json.readTree(file.toFile());
            List<JsonNode> tests = new ArrayList<>();
            node.path("tests").forEach(tests::add);
            List<Attempt> attempts = List.of(json.treeToValue(node.path("attempts"), Attempt[].class));
            return new Result(node.path("prompt_version").asText(), node.path("requirement_id").asText(),
                    node.path("model").asText(), tests, node.path("rejected_tests").asInt(), attempts, true);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
