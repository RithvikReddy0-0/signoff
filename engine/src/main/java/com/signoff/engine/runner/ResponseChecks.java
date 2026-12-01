package com.signoff.engine.runner;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.signoff.engine.testdef.TestDefinition.JsonAssertion;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/** Assertion and variable-capture logic shared by the step runners. */
final class ResponseChecks {

    private ResponseChecks() {
    }

    static JsonNode parse(ObjectMapper json, String body) {
        if (body == null || body.isBlank()) {
            return MissingNode.getInstance();
        }
        try {
            return json.readTree(body);
        } catch (Exception e) {
            return MissingNode.getInstance();
        }
    }

    /** Returns the first failed assertion, if any. */
    static Optional<FailureDetail> checkJson(JsonNode body, List<JsonAssertion> assertions, Variables vars,
                                             Supplier<FailureDetail.Builder> failure) {
        for (JsonAssertion a : assertions) {
            Optional<JsonNode> actual = JsonPaths.read(body, a.path());
            if (a.exists() != null) {
                if (a.exists() && actual.isEmpty()) {
                    return Optional.of(failure.get().assertion("JSON_EXISTS").path(a.path()).diff("MISSING")
                            .values("present", "absent").message("Expected field " + a.path() + " is missing").build());
                }
                if (!a.exists() && actual.isPresent()) {
                    return Optional.of(failure.get().assertion("JSON_EXISTS").path(a.path()).diff("EXTRA")
                            .values("absent", actual.get().toString())
                            .message("Field " + a.path() + " should not be present").build());
                }
            } else if (a.matches() != null) {
                String pattern = vars.resolve(a.matches());
                if (actual.isEmpty()) {
                    return Optional.of(failure.get().assertion("JSON_MATCHES").path(a.path()).diff("MISSING")
                            .values(pattern, null).message("Expected field " + a.path() + " is missing").build());
                }
                if (!Pattern.compile(pattern).matcher(actual.get().asText()).find()) {
                    return Optional.of(failure.get().assertion("JSON_MATCHES").path(a.path()).diff("VALUE_MISMATCH")
                            .values(pattern, actual.get().asText())
                            .message(a.path() + " = " + actual.get().asText() + " does not match " + pattern).build());
                }
            } else {
                JsonNode expected = vars.resolve(a.equals());
                if (actual.isEmpty()) {
                    return Optional.of(failure.get().assertion("JSON_EQUALS").path(a.path()).diff("MISSING")
                            .values(text(expected), null).message("Expected field " + a.path() + " is missing").build());
                }
                Optional<BigDecimal> e = number(expected);
                Optional<BigDecimal> act = number(actual.get());
                boolean equal;
                Double numericDiff = null;
                if (e.isPresent() && act.isPresent()) {
                    equal = e.get().compareTo(act.get()) == 0;
                    numericDiff = act.get().subtract(e.get()).abs().doubleValue();
                } else {
                    equal = text(expected).equals(text(actual.get()));
                }
                if (!equal) {
                    return Optional.of(failure.get().assertion("JSON_EQUALS").path(a.path()).diff("VALUE_MISMATCH")
                            .values(text(expected), text(actual.get())).numericDiff(numericDiff)
                            .message(a.path() + " expected " + text(expected) + " but was " + text(actual.get())).build());
                }
            }
        }
        return Optional.empty();
    }

    /** Saves variables; returns the name of the first one that could not be found. */
    static Optional<String> save(JsonNode body, Map<String, String> save, Variables vars) {
        if (save == null) {
            return Optional.empty();
        }
        for (var entry : save.entrySet()) {
            Optional<JsonNode> value = JsonPaths.read(body, entry.getValue());
            if (value.isEmpty() || value.get().isNull()) {
                return Optional.of(entry.getKey());
            }
            vars.put(entry.getKey(), value.get().isValueNode() ? value.get().asText() : value.get().toString());
        }
        return Optional.empty();
    }

    /** "/orders/${orderId}/status?x=1" becomes "/orders/{orderId}/status": a stable name for triage features. */
    static String endpoint(String pathTemplate) {
        if (pathTemplate == null) {
            return null;
        }
        String noQuery = pathTemplate.split("\\?", 2)[0];
        return noQuery.replaceAll("\\$\\{([A-Za-z0-9_]+)}", "{$1}");
    }

    private static Optional<BigDecimal> number(JsonNode node) {
        if (node == null) {
            return Optional.empty();
        }
        if (node.isNumber()) {
            return Optional.of(node.decimalValue());
        }
        if (node.isTextual() && node.asText().matches("-?\\d+(\\.\\d+)?")) {
            return Optional.of(new BigDecimal(node.asText()));
        }
        return Optional.empty();
    }

    private static String text(JsonNode node) {
        if (node == null) {
            return "null";
        }
        return node.isValueNode() ? node.asText() : node.toString();
    }
}
