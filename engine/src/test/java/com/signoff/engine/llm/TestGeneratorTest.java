package com.signoff.engine.llm;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.signoff.engine.requirements.Requirement;
import com.signoff.engine.requirements.Requirement.AcceptanceCriterion;
import com.signoff.engine.testdef.TestDefinitionValidator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Generation logic with a scripted LLM: no network, no cost. */
class TestGeneratorTest {

    static final String VALID = """
            {"tests": [{"title": "Cancel a new order", "requirement_id": "REQ-007", "covers_ac": ["AC1"],
              "steps": [{"method": "GET", "path": "/orders", "expect": {"status": 200}}]}]}""";
    static final String INVALID = """
            {"tests": [{"title": "Missing steps", "requirement_id": "REQ-007", "covers_ac": ["AC1"]}]}""";

    static class ScriptedLlm implements LlmClient {
        final Deque<String> answers;
        final List<List<Turn>> calls = new ArrayList<>();

        ScriptedLlm(String... answers) {
            this.answers = new ArrayDeque<>(List.of(answers));
        }

        @Override
        public Completion complete(String system, List<Turn> conversation) {
            calls.add(List.copyOf(conversation));
            return new Completion(answers.poll(), 1000, 200, 50, modelName());
        }

        @Override
        public String modelName() {
            return "scripted-model";
        }
    }

    final ObjectMapper json = new ObjectMapper();
    final Requirement req = new Requirement("REQ-007", "Order cancellation rules", "P1", "desc",
            List.of(new AcceptanceCriterion("AC1", "can cancel"), new AcceptanceCriterion("AC2", "cannot cancel shipped")));

    TestGenerator generator(LlmClient llm, Path cache) {
        return new TestGenerator(llm, new TestDefinitionValidator(json), json, cache, List.of());
    }

    @Test
    void invalidAnswerIsRetriedWithTheErrorsFedBack(@TempDir Path cache) {
        ScriptedLlm llm = new ScriptedLlm(INVALID, "not json at all", VALID);
        TestGenerator.Result r = generator(llm, cache).generate(req, "v1");

        assertThat(r.tests()).hasSize(1);
        assertThat(r.attempts()).hasSize(3);
        assertThat(r.inputTokens()).isEqualTo(3000);
        // The second call contains the first answer and the validation errors.
        List<LlmClient.Turn> second = llm.calls.get(1);
        assertThat(second).hasSize(3);
        assertThat(second.get(2).text()).contains("did not pass validation").contains("steps");
    }

    @Test
    void givesUpAfterTwoRetries(@TempDir Path cache) {
        ScriptedLlm llm = new ScriptedLlm(INVALID, INVALID, INVALID, VALID);
        TestGenerator.Result r = generator(llm, cache).generate(req, "v1");
        assertThat(r.tests()).isEmpty();
        assertThat(r.rejectedTests()).isEqualTo(1);
        assertThat(llm.calls).hasSize(3);
    }

    @Test
    void secondCallIsServedFromTheDiskCache(@TempDir Path cache) {
        ScriptedLlm llm = new ScriptedLlm(VALID);
        generator(llm, cache).generate(req, "v2");
        assertThat(Files.exists(cache.resolve("v2/REQ-007.json"))).isTrue();

        TestGenerator.Result again = generator(new ScriptedLlm(), cache).generate(req, "v2");
        assertThat(again.fromCache()).isTrue();
        assertThat(again.tests()).hasSize(1);
        assertThat(again.outputTokens()).isEqualTo(200);
    }

    @Test
    void wrongRequirementAndDependenciesAreRejected(@TempDir Path cache) {
        String wrong = """
                {"tests": [{"title": "Other requirement", "requirement_id": "REQ-001", "covers_ac": ["AC1"],
                  "steps": [{"method": "GET", "path": "/orders", "expect": {"status": 200}}]},
                 {"title": "Has a dependency", "requirement_id": "REQ-007", "covers_ac": ["AC1"], "depends_on": ["X"],
                  "steps": [{"method": "GET", "path": "/orders", "expect": {"status": 200}}]}]}""";
        TestGenerator.Result r = generator(new ScriptedLlm(wrong, wrong, wrong), cache).generate(req, "v1");
        assertThat(r.tests()).isEmpty();
        assertThat(r.rejectedTests()).isEqualTo(2);
    }

    @Test
    void everyPromptVersionRendersWithoutPlaceholdersLeft(@TempDir Path cache) {
        TestGenerator g = generator(new ScriptedLlm(), cache);
        for (String v : PromptLibrary.VERSIONS) {
            String prompt = g.buildPrompt(req, v);
            assertThat(prompt).contains("REQ-007").contains("AC2").doesNotContain("{{");
        }
    }

    @Test
    void extractsJsonWrappedInMarkdown() {
        assertThat(TestGenerator.extractJson("```json\n{\"tests\": []}\n```")).isEqualTo("{\"tests\": []}");
    }
}
