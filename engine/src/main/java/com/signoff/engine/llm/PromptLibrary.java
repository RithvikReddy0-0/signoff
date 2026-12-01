package com.signoff.engine.llm;

import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Prompt templates live in eval/prompts/ (packaged as classpath:prompts/) so they can be
 * read, diffed and versioned like code. A template uses {{PLACEHOLDER}} slots.
 */
public final class PromptLibrary {

    public static final List<String> VERSIONS = List.of("v1", "v2", "v3");

    private PromptLibrary() {
    }

    public static String load(String name) {
        try {
            return new ClassPathResource("prompts/" + name).getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Prompt " + name + " not found", e);
        }
    }

    /** Fills {{KEY}} slots; a slot left unfilled is a bug in the caller, so it fails. */
    public static String render(String template, java.util.Map<String, String> values) {
        String out = template;
        for (var e : values.entrySet()) {
            out = out.replace("{{" + e.getKey() + "}}", e.getValue());
        }
        if (out.matches("(?s).*\\{\\{[A-Z_]+}}.*")) {
            throw new IllegalArgumentException("Prompt has unfilled placeholders");
        }
        return out;
    }
}
