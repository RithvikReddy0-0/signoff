package com.signoff.engine.runner;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JsonPathsAndVariablesTest {

    final ObjectMapper json = new ObjectMapper();

    @Test
    void readsNestedFieldsArraysAndLength() throws Exception {
        JsonNode doc = json.readTree("{\"items\":[{\"id\":7},{\"id\":8}],\"total\":29.50,\"empty\":null}");
        assertThat(JsonPaths.read(doc, "$.items[1].id")).hasValueSatisfying(n -> assertThat(n.asInt()).isEqualTo(8));
        assertThat(JsonPaths.read(doc, "$.items.length()")).hasValueSatisfying(n -> assertThat(n.asInt()).isEqualTo(2));
        assertThat(JsonPaths.read(doc, "$.total")).isPresent();
        assertThat(JsonPaths.read(doc, "$.missing")).isEmpty();
        assertThat(JsonPaths.read(doc, "$.items[5].id")).isEmpty();
        assertThat(JsonPaths.read(json.readTree("[1,2,3]"), "$.length()"))
                .hasValueSatisfying(n -> assertThat(n.asInt()).isEqualTo(3));
    }

    @Test
    void rejectsUnsupportedSyntax() throws Exception {
        JsonNode doc = json.readTree("{}");
        assertThatThrownBy(() -> JsonPaths.read(doc, "$..id")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> JsonPaths.read(doc, "items")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void substitutesVariablesAndKeepsNumbersNumeric() throws Exception {
        Variables vars = new Variables(Map.of("custId", "1001", "name", "Acme"));
        JsonNode body = vars.resolve(json.readTree("{\"customerId\":\"${custId}\",\"note\":\"for ${name}\",\"n\":[\"${custId}\"]}"));
        assertThat(body.get("customerId").isNumber()).isTrue();
        assertThat(body.get("note").asText()).isEqualTo("for Acme");
        assertThat(body.get("n").get(0).asLong()).isEqualTo(1001);
        assertThat(vars.resolve("/orders/${custId}/status")).isEqualTo("/orders/1001/status");
    }

    @Test
    void unknownVariableIsAnError() {
        Variables vars = new Variables(Map.of());
        assertThatThrownBy(() -> vars.resolve("/orders/${orderId}"))
                .isInstanceOf(Variables.UnknownVariableException.class)
                .hasMessageContaining("orderId");
    }

    @Test
    void endpointNameHidesVariablesAndQuery() {
        assertThat(ResponseChecks.endpoint("/orders/${orderId}/status")).isEqualTo("/orders/{orderId}/status");
        assertThat(ResponseChecks.endpoint("/customers?email=x@y.z")).isEqualTo("/customers");
    }
}
