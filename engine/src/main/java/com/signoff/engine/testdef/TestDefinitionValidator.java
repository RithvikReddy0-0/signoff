package com.signoff.engine.testdef;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Checks a test definition against the JSON Schema, then a few rules a schema
 * cannot express (e.g. the test must belong to the requirement it was drafted for).
 * Returns human-readable errors: they are fed back to the LLM on a retry.
 */
@Component
public class TestDefinitionValidator {

    private final JsonSchema schema;
    private final ObjectMapper json;

    public TestDefinitionValidator(ObjectMapper json) {
        this.json = json;
        try (InputStream in = getClass().getResourceAsStream("/schema/test-definition.schema.json")) {
            JsonSchemaFactory factory = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012);
            this.schema = factory.getSchema(in);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot load test definition schema", e);
        }
    }

    public List<String> validate(JsonNode definition, String expectedRequirementId) {
        List<String> errors = new ArrayList<>();
        Set<ValidationMessage> messages = schema.validate(definition);
        messages.forEach(m -> errors.add(m.getMessage()));
        if (!errors.isEmpty()) {
            return errors;
        }
        String req = definition.path("requirement_id").asText();
        if (expectedRequirementId != null && !expectedRequirementId.equals(req)) {
            errors.add("requirement_id must be " + expectedRequirementId + " but was " + req);
        }
        return errors;
    }

    public TestDefinition parse(JsonNode definition) {
        return json.convertValue(definition, TestDefinition.class);
    }
}
