package com.signoff.engine.runner;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.IntNode;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A deliberately small JSONPath subset, enough for acceptance tests and easy to explain:
 * {@code $}, {@code $.a.b}, {@code $.items[0].id}, {@code $[1]}, and a trailing
 * {@code .length()} that returns the size of an array or object.
 * Anything else is rejected rather than silently misread.
 */
public final class JsonPaths {

    private static final Pattern SEGMENT = Pattern.compile("\\.([A-Za-z_][A-Za-z0-9_]*)|\\[(\\d+)]");

    private JsonPaths() {
    }

    /** Empty when the path does not exist in the document. */
    public static Optional<JsonNode> read(JsonNode root, String path) {
        if (path == null || !path.startsWith("$")) {
            throw new IllegalArgumentException("JSON path must start with $: " + path);
        }
        boolean length = path.endsWith(".length()");
        String body = length ? path.substring(1, path.length() - ".length()".length()) : path.substring(1);

        JsonNode current = root;
        Matcher m = SEGMENT.matcher(body);
        int consumed = 0;
        while (m.find()) {
            if (m.start() != consumed) {
                throw new IllegalArgumentException("Unsupported JSON path: " + path);
            }
            consumed = m.end();
            if (current == null || current.isMissingNode() || current.isNull()) {
                return Optional.empty();
            }
            if (m.group(1) != null) {
                if (!current.isObject() || !current.has(m.group(1))) {
                    return Optional.empty();
                }
                current = current.get(m.group(1));
            } else {
                int index = Integer.parseInt(m.group(2));
                if (!current.isArray() || index >= current.size()) {
                    return Optional.empty();
                }
                current = current.get(index);
            }
        }
        if (consumed != body.length()) {
            throw new IllegalArgumentException("Unsupported JSON path: " + path);
        }
        if (length) {
            if (current == null || !(current.isArray() || current.isObject())) {
                return Optional.empty();
            }
            return Optional.of(IntNode.valueOf(current.size()));
        }
        return Optional.ofNullable(current);
    }
}
