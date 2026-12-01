package com.signoff.engine;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.oracle.OracleContainer;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;

/**
 * One Oracle Free container shared by every database test in the JVM (starting
 * Oracle takes a while). The schema itself is created by Flyway when the Spring
 * context starts, exactly as in production.
 */
public abstract class OracleTestBase {

    protected static final OracleContainer ORACLE =
            new OracleContainer("gvenzl/oracle-free:23-slim-faststart")
                    .withUsername("signoff")
                    .withPassword("signoff_test_pw");

    static {
        ORACLE.start();
        grantSchedulerPrivilege();
    }

    /** Same grant as db/init/01_grants.sql does for docker compose. */
    private static void grantSchedulerPrivilege() {
        try (Connection c = DriverManager.getConnection(ORACLE.getJdbcUrl(), "system", ORACLE.getPassword());
             Statement s = c.createStatement()) {
            s.execute("GRANT CREATE JOB TO signoff");
        } catch (Exception e) {
            throw new IllegalStateException("Could not grant CREATE JOB to the test schema", e);
        }
    }

    @DynamicPropertySource
    static void oracleProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", ORACLE::getJdbcUrl);
        registry.add("spring.datasource.username", ORACLE::getUsername);
        registry.add("spring.datasource.password", ORACLE::getPassword);
        registry.add("signoff.fixtures-dir", () -> "fixtures");
        registry.add("signoff.triage.url", () -> "");
    }
}
