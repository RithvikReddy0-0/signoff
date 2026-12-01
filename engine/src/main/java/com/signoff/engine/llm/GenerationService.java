package com.signoff.engine.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.signoff.engine.requirements.Requirement;
import com.signoff.engine.requirements.RequirementRepository;
import com.signoff.engine.testdef.TestCase;
import com.signoff.engine.testdef.TestCaseRepository;
import com.signoff.engine.testdef.TestDefinitionValidator;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Drafts tests with the LLM and stores them as DRAFT, waiting for a human to approve or reject. */
@Service
public class GenerationService {

    private final ObjectProvider<LlmClient> llm;
    private final TestDefinitionValidator validator;
    private final RequirementRepository requirements;
    private final TestCaseRepository tests;
    private final ObjectMapper json;
    private final Path cacheDir;

    public GenerationService(ObjectProvider<LlmClient> llm, TestDefinitionValidator validator,
                             RequirementRepository requirements, TestCaseRepository tests, ObjectMapper json,
                             @Value("${signoff.llm.cache-dir}") String cacheDir) {
        this.llm = llm;
        this.validator = validator;
        this.requirements = requirements;
        this.tests = tests;
        this.json = json;
        this.cacheDir = Path.of(cacheDir);
    }

    public record Summary(int stored, int rejected, boolean fromCache, long inputTokens, long outputTokens) {
    }

    public Summary generateDrafts(String requirementId, String promptVersion) {
        if (!PromptLibrary.VERSIONS.contains(promptVersion)) {
            throw new IllegalArgumentException("Unknown prompt version " + promptVersion);
        }
        Requirement req = requirements.findById(requirementId)
                .orElseThrow(() -> new IllegalArgumentException("Unknown requirement " + requirementId));
        String prefix = "G-" + promptVersion + "-" + requirementId + "-";
        if (tests.findByRequirement(requirementId).stream().anyMatch(t -> t.id().startsWith(prefix))) {
            throw new IllegalStateException("Drafts from prompt " + promptVersion + " already exist for " + requirementId);
        }

        TestGenerator generator = new TestGenerator(llm.getObject(), validator, json, cacheDir, approvedExamples());
        TestGenerator.Result result = generator.generate(req, promptVersion);
        int n = 0;
        for (JsonNode def : result.tests()) {
            n++;
            String id = prefix + String.format("%02d", n);
            tests.insert(new TestCase(id, requirementId, def.path("title").asText(), def.toString(), "DRAFT",
                    result.model(), promptVersion, null, null), List.of());
        }
        return new Summary(n, result.rejectedTests(), result.fromCache(), result.inputTokens(), result.outputTokens());
    }

    /** Hand-written approved tests, used as few-shot examples. */
    List<JsonNode> approvedExamples() {
        List<JsonNode> out = new ArrayList<>();
        for (TestCase t : tests.findByStatus("APPROVED")) {
            if ("HUMAN".equals(t.generatedBy()) && !t.definitionJson().contains("depends_on")) {
                try {
                    out.add(json.readTree(t.definitionJson()));
                } catch (Exception ignored) {
                    // stored definitions are validated on insert; skip anything unreadable
                }
            }
        }
        return out;
    }
}
