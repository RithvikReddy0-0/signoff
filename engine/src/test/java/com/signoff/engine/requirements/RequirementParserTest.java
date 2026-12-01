package com.signoff.engine.requirements;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.signoff.engine.testdef.TestDefinitionValidator;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RequirementParserTest {

    @Test
    void parsesTheRealRequirementsFile() throws IOException {
        List<Requirement> reqs = RequirementParser.parse(Files.readString(Path.of("../requirements/requirements.md")));
        assertThat(reqs).hasSize(15);
        Map<String, Long> byPriority = reqs.stream().collect(Collectors.groupingBy(Requirement::priority, Collectors.counting()));
        assertThat(byPriority).containsEntry("P1", 5L).containsEntry("P2", 6L).containsEntry("P3", 4L);
        Requirement r7 = reqs.stream().filter(r -> r.id().equals("REQ-007")).findFirst().orElseThrow();
        assertThat(r7.title()).isEqualTo("Order cancellation rules");
        assertThat(r7.acceptanceCriteria()).extracting(Requirement.AcceptanceCriterion::id).containsExactly("AC1", "AC2");
    }

    @Test
    void criteriaSurviveTheDatabaseRoundTrip() throws IOException {
        Requirement r = RequirementParser.parse(Files.readString(Path.of("../requirements/requirements.md"))).get(0);
        assertThat(RequirementRepository.parseCriteria(r.criteriaText())).isEqualTo(r.acceptanceCriteria());
    }

    @Test
    void missingPriorityFailsLoudly() {
        assertThatThrownBy(() -> RequirementParser.parse("## REQ-001 — X\nDescription: y\n- AC1: z"))
                .hasMessageContaining("REQ-001");
    }

    @Test
    void everyFixtureIsValidAndPointsAtARealRequirement() throws IOException {
        TestDefinitionValidator validator = new TestDefinitionValidator(new ObjectMapper());
        List<String> reqIds = RequirementParser.parse(Files.readString(Path.of("../requirements/requirements.md")))
                .stream().map(Requirement::id).toList();
        try (Stream<Path> files = Files.list(Path.of("fixtures"))) {
            for (Path f : files.toList()) {
                var node = new ObjectMapper().readTree(f.toFile());
                assertThat(validator.validate(node, null)).as(f.toString()).isEmpty();
                assertThat(reqIds).contains(node.path("requirement_id").asText());
            }
        }
    }
}
