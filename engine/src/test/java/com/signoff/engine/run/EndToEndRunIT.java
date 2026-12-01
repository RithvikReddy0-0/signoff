package com.signoff.engine.run;

import com.signoff.engine.OracleTestBase;
import com.signoff.engine.readiness.ReadinessRepository;
import com.signoff.engine.run.RunService.RunRequest;
import com.signoff.sut.SutApplication;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Phase 2 acceptance: the hand-written tests on a clean SUT give GO, and with
 * bug B02 (credit limit off-by-one, a P1 requirement) the verdict is NO_GO.
 * Real Oracle (Testcontainers) + the real SUT started in this JVM on a random port.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class EndToEndRunIT extends OracleTestBase {

    static ConfigurableApplicationContext sut;

    @DynamicPropertySource
    static void sutProperties(DynamicPropertyRegistry registry) {
        if (sut == null) {
            sut = new SpringApplicationBuilder(SutApplication.class)
                    .properties(
                            "server.port=0",
                            // The engine's application.yml is on this classpath too; keep the SUT away from it.
                            "spring.config.name=sut-under-test",
                            "spring.flyway.enabled=false",
                            "spring.autoconfigure.exclude="
                                    + "org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration")
                    .run();
        }
        String port = sut.getEnvironment().getProperty("local.server.port");
        registry.add("signoff.sut.base-url", () -> "http://localhost:" + port);
    }

    @AfterAll
    static void stopSut() {
        if (sut != null) {
            sut.close();
            sut = null;
        }
    }

    @Autowired
    RunService runs;
    @Autowired
    ReadinessRepository readiness;
    @Autowired
    JdbcTemplate jdbc;

    @Test
    void cleanSystemIsReadyToGoLive() {
        long run = runs.runAndWait(new RunRequest(List.of(), Map.of(), "clean"));
        assertThat(jdbc.queryForObject("SELECT status FROM test_runs WHERE id = ?", String.class, run))
                .isEqualTo("COMPLETED");
        assertThat(jdbc.queryForList("SELECT test_id, failure_detail FROM test_results WHERE run_id = ? AND outcome <> 'PASS'", run))
                .as("every hand-written test passes on the clean SUT").isEmpty();
        assertThat(readiness.latestVerdict(run).orElseThrow().get("VERDICT")).isEqualTo("GO");
    }

    @Test
    void creditLimitBugBlocksGoLive() {
        long run = runs.runAndWait(new RunRequest(List.of("B02"), Map.of(), "B02"));
        assertThat(readiness.latestVerdict(run).orElseThrow().get("VERDICT")).isEqualTo("NO_GO");
        assertThat(readiness.blockers(run)).extracting(b -> b.get("TEST_ID")).containsExactly("T-CREDIT-LIMIT");
    }

    @Test
    void everySeededBugIsCaughtByAtLeastOneFixture() {
        for (String bug : List.of("B01", "B02", "B03", "B04", "B05", "B06", "B07", "B08", "B09", "B10", "B11", "B12")) {
            long run = runs.runAndWait(new RunRequest(List.of(bug), Map.of(), bug));
            Integer failures = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM test_results WHERE run_id = ? AND outcome IN ('FAIL', 'ERROR')",
                    Integer.class, run);
            assertThat(failures).as("failures with %s enabled", bug).isPositive();
        }
    }
}
