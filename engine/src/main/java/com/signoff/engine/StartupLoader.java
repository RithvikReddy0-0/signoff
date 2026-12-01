package com.signoff.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.signoff.engine.requirements.Requirement;
import com.signoff.engine.requirements.RequirementParser;
import com.signoff.engine.requirements.RequirementRepository;
import com.signoff.engine.runner.DependencyGraph;
import com.signoff.engine.testdef.TestCase;
import com.signoff.engine.testdef.TestCaseRepository;
import com.signoff.engine.testdef.TestDefinition;
import com.signoff.engine.testdef.TestDefinitionValidator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * On startup: load requirements.md into the database, then the hand-written
 * fixture tests. Fixtures were reviewed by the UAT lead when written, so they are
 * stored as APPROVED. Existing tests are never overwritten (a reviewer may have edited them).
 */
@Component
public class StartupLoader implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(StartupLoader.class);
    static final String FIXTURE_APPROVER = "uat-lead (hand-written fixture)";

    private final RequirementRepository requirements;
    private final TestCaseRepository tests;
    private final TestDefinitionValidator validator;
    private final ObjectMapper json;
    private final Path fixturesDir;

    public StartupLoader(RequirementRepository requirements, TestCaseRepository tests,
                         TestDefinitionValidator validator, ObjectMapper json,
                         @Value("${signoff.fixtures-dir}") String fixturesDir) {
        this.requirements = requirements;
        this.tests = tests;
        this.validator = validator;
        this.json = json;
        this.fixturesDir = Path.of(fixturesDir);
    }

    @Override
    public void run(ApplicationArguments args) throws IOException {
        String markdown = new ClassPathResource("requirements/requirements.md").getContentAsString(StandardCharsets.UTF_8);
        List<Requirement> parsed = RequirementParser.parse(markdown);
        requirements.upsertAll(parsed);
        log.info("Loaded {} requirements", parsed.size());
        loadFixtures();
    }

    void loadFixtures() throws IOException {
        if (!Files.isDirectory(fixturesDir)) {
            log.warn("Fixture directory {} not found; no hand-written tests loaded", fixturesDir.toAbsolutePath());
            return;
        }
        List<JsonNode> fixtures = new ArrayList<>();
        try (Stream<Path> files = Files.list(fixturesDir)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".json")).sorted().toList()) {
                fixtures.add(json.readTree(file.toFile()));
            }
        }
        // Insert in dependency order so the foreign keys on test_dependencies are satisfied.
        Map<String, JsonNode> byId = new HashMap<>();
        Map<String, List<String>> deps = new HashMap<>();
        for (JsonNode f : fixtures) {
            byId.put(f.path("id").asText(), f);
            deps.put(f.path("id").asText(), validator.parse(f).dependsOn());
        }
        int added = 0;
        for (String id : new DependencyGraph(deps).executionOrder()) {
            JsonNode fixture = byId.get(id);
            List<String> errors = validator.validate(fixture, null);
            if (!errors.isEmpty()) {
                throw new IllegalStateException("Fixture " + id + " is invalid: " + errors);
            }
            if (tests.exists(id)) {
                continue;
            }
            TestDefinition def = validator.parse(fixture);
            ObjectNode stored = ((ObjectNode) fixture.deepCopy());
            stored.remove("id");
            tests.insert(new TestCase(id, def.requirementId(), def.title(), json.writeValueAsString(stored),
                    "APPROVED", "HUMAN", null, FIXTURE_APPROVER, LocalDateTime.now()), def.dependsOn());
            added++;
        }
        log.info("Loaded {} new fixture tests from {}", added, fixturesDir);
    }
}
