package com.signoff.engine.runner;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Directed acyclic graph of tests: an edge A -> B means "B depends on A, run A first".
 * {@link #executionOrder()} is Kahn's algorithm:
 * 1. count each test's unmet dependencies (its in-degree);
 * 2. start with every test that has none;
 * 3. repeatedly take one, and lower the count of everything that depends on it;
 * 4. if tests are left over, they wait on each other: a cycle.
 * Ready tests are taken in alphabetical order so runs are repeatable.
 */
public final class DependencyGraph {

    private final Map<String, Set<String>> dependsOn = new TreeMap<>();

    /** @param dependencies test id -> ids it depends on (every referenced id must be a key) */
    public DependencyGraph(Map<String, ? extends java.util.Collection<String>> dependencies) {
        dependencies.forEach((test, deps) -> dependsOn.put(test, new TreeSet<>(deps)));
        List<String> unknown = new ArrayList<>();
        dependsOn.forEach((test, deps) -> deps.stream()
                .filter(d -> !dependsOn.containsKey(d))
                .forEach(d -> unknown.add(test + " -> " + d)));
        if (!unknown.isEmpty()) {
            throw new MissingDependencyException(unknown);
        }
    }

    public Set<String> dependenciesOf(String test) {
        return dependsOn.getOrDefault(test, Set.of());
    }

    public List<String> executionOrder() {
        Map<String, Integer> unmet = new HashMap<>();
        Map<String, List<String>> dependents = new HashMap<>();
        dependsOn.forEach((test, deps) -> {
            unmet.put(test, deps.size());
            deps.forEach(d -> dependents.computeIfAbsent(d, k -> new ArrayList<>()).add(test));
        });

        PriorityQueue<String> ready = new PriorityQueue<>();
        unmet.forEach((test, count) -> {
            if (count == 0) {
                ready.add(test);
            }
        });

        List<String> order = new ArrayList<>();
        while (!ready.isEmpty()) {
            String test = ready.poll();
            order.add(test);
            for (String dependent : dependents.getOrDefault(test, List.of())) {
                if (unmet.merge(dependent, -1, Integer::sum) == 0) {
                    ready.add(dependent);
                }
            }
        }

        if (order.size() < dependsOn.size()) {
            throw new CycleException(findCycle(unmet));
        }
        return order;
    }

    /**
     * Walks dependency edges from a test that never became ready until a test repeats;
     * the repeated stretch is the cycle. Gives a readable message like "A -> B -> C -> A".
     */
    private List<String> findCycle(Map<String, Integer> unmet) {
        String start = unmet.entrySet().stream().filter(e -> e.getValue() > 0)
                .map(Map.Entry::getKey).sorted().findFirst().orElseThrow();
        LinkedHashSet<String> path = new LinkedHashSet<>();
        String current = start;
        while (path.add(current)) {
            current = dependsOn.get(current).stream().filter(d -> unmet.get(d) > 0).findFirst().orElseThrow();
        }
        List<String> cycle = new ArrayList<>();
        boolean inCycle = false;
        for (String t : path) {
            inCycle |= t.equals(current);
            if (inCycle) {
                cycle.add(t);
            }
        }
        cycle.add(current);
        return cycle;
    }

    public static class CycleException extends RuntimeException {
        private final List<String> cycle;

        public CycleException(List<String> cycle) {
            super("Tests depend on each other in a cycle: " + String.join(" -> ", cycle)
                    + ". Remove one of these dependencies.");
            this.cycle = List.copyOf(cycle);
        }

        public List<String> cycle() {
            return cycle;
        }
    }

    public static class MissingDependencyException extends RuntimeException {
        public MissingDependencyException(List<String> edges) {
            super("Tests depend on tests that are not in this run: " + String.join(", ", edges));
        }
    }
}
