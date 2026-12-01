package com.signoff.engine.testdef;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;

/**
 * An acceptance test as stored in test_cases.definition_json. The same shape is
 * written by hand (fixtures) or drafted by the LLM, and validated against
 * resources/schema/test-definition.schema.json before it is accepted.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record TestDefinition(
        String title,
        @JsonProperty("requirement_id") String requirementId,
        @JsonProperty("covers_ac") List<String> coversAc,
        @JsonProperty("depends_on") List<String> dependsOn,
        List<Step> steps) {

    public TestDefinition {
        coversAc = coversAc == null ? List.of() : List.copyOf(coversAc);
        dependsOn = dependsOn == null ? List.of() : List.copyOf(dependsOn);
        steps = steps == null ? List.of() : List.copyOf(steps);
    }

    /** Steps without explicit auth=false need a bearer token. */
    public boolean needsToken() {
        return steps.stream().anyMatch(Step::authenticated);
    }

    /**
     * One step. {@code type} picks the runner: "rest" (default) calls the API,
     * "db_state" asserts on stored state through the SUT's read-only state endpoint.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Step(
            String type,
            String method,
            String path,
            Map<String, String> headers,
            JsonNode body,
            Boolean auth,
            String entity,
            Map<String, String> filter,
            Map<String, String> save,
            Expect expect) {

        public String typeOrDefault() {
            return type == null || type.isBlank() ? "rest" : type;
        }

        public boolean authenticated() {
            return !"db_state".equals(typeOrDefault()) && (auth == null || auth);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Expect(Integer status, List<JsonAssertion> json, Integer count) {
        public Expect {
            json = json == null ? List.of() : List.copyOf(json);
        }
    }

    /**
     * A check on the response body. Exactly one of equals / exists / matches is used.
     * Paths are a small JSONPath subset, see {@link com.signoff.engine.runner.JsonPaths}.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record JsonAssertion(String path, JsonNode equals, Boolean exists, String matches) {
    }
}
