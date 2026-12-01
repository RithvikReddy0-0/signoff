package com.signoff.sut.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Collection;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.stream.Collectors;

/**
 * Which seeded bugs (B01..B12) are switched on. With an empty set the SUT must
 * behave exactly as the requirements say; every bug check in the code reads
 * {@code bugs.on("Bxx")} so the faulty branch is easy to find and explain.
 */
@Component
public class BugToggles {

    public static final Set<String> ALL = Set.of(
            "B01", "B02", "B03", "B04", "B05", "B06",
            "B07", "B08", "B09", "B10", "B11", "B12");

    private final Set<String> enabled = new CopyOnWriteArraySet<>();

    public BugToggles(@Value("${SUT_BUGS:}") String initial) {
        set(parse(initial));
    }

    public boolean on(String bugId) {
        return enabled.contains(bugId);
    }

    public void set(Collection<String> bugIds) {
        Set<String> cleaned = bugIds.stream()
                .map(String::trim).map(String::toUpperCase)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toCollection(TreeSet::new));
        Set<String> unknown = new TreeSet<>(cleaned);
        unknown.removeAll(ALL);
        if (!unknown.isEmpty()) {
            throw new IllegalArgumentException("Unknown bug ids: " + unknown);
        }
        enabled.clear();
        enabled.addAll(cleaned);
    }

    public Set<String> enabled() {
        return new TreeSet<>(enabled);
    }

    static Set<String> parse(String csv) {
        if (csv == null || csv.isBlank()) {
            return Set.of();
        }
        return Arrays.stream(csv.split(",")).map(String::trim)
                .filter(s -> !s.isEmpty()).collect(Collectors.toSet());
    }
}
