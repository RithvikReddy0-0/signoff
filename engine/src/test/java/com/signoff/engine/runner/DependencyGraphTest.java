package com.signoff.engine.runner;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DependencyGraphTest {

    @Test
    void independentTestsRunInAlphabeticalOrder() {
        var graph = new DependencyGraph(Map.of("C", List.of(), "A", List.of(), "B", List.of()));
        assertThat(graph.executionOrder()).containsExactly("A", "B", "C");
    }

    @Test
    void dependenciesRunFirst() {
        var graph = new DependencyGraph(Map.of(
                "ORDER", List.of("CUSTOMER"),
                "INVOICE", List.of("ORDER"),
                "CUSTOMER", List.of()));
        assertThat(graph.executionOrder()).containsExactly("CUSTOMER", "ORDER", "INVOICE");
    }

    @Test
    void diamondIsOrderedSoEveryEdgeIsRespected() {
        var graph = new DependencyGraph(Map.of(
                "D", List.of("B", "C"),
                "B", List.of("A"),
                "C", List.of("A"),
                "A", List.of()));
        List<String> order = graph.executionOrder();
        assertThat(order).containsExactly("A", "B", "C", "D");
    }

    @Test
    void readyTestsAreTakenAlphabeticallyEvenWhenUnlockedLater() {
        var graph = new DependencyGraph(Map.of(
                "Z", List.of(),
                "B", List.of("Z"),
                "M", List.of()));
        // M is ready at the start, B only after Z: M, Z, B
        assertThat(graph.executionOrder()).containsExactly("M", "Z", "B");
    }

    @Test
    void cycleIsReportedWithItsMembers() {
        var graph = new DependencyGraph(Map.of(
                "A", List.of("C"),
                "B", List.of("A"),
                "C", List.of("B"),
                "D", List.of()));
        assertThatThrownBy(graph::executionOrder)
                .isInstanceOf(DependencyGraph.CycleException.class)
                .hasMessageContaining("cycle")
                .satisfies(e -> {
                    List<String> cycle = ((DependencyGraph.CycleException) e).cycle();
                    assertThat(cycle).first().isEqualTo(cycle.get(cycle.size() - 1));
                    assertThat(cycle).containsAll(List.of("A", "B", "C")).doesNotContain("D");
                });
    }

    @Test
    void testWaitingBehindACycleIsNotReportedAsPartOfIt() {
        var graph = new DependencyGraph(Map.of(
                "A", List.of("B"),
                "B", List.of("A"),
                "AFTER", List.of("A")));
        assertThatThrownBy(graph::executionOrder)
                .isInstanceOfSatisfying(DependencyGraph.CycleException.class,
                        e -> assertThat(e.cycle()).doesNotContain("AFTER"));
    }

    @Test
    void selfDependencyIsACycle() {
        var graph = new DependencyGraph(Map.of("A", List.of("A")));
        assertThatThrownBy(graph::executionOrder)
                .isInstanceOfSatisfying(DependencyGraph.CycleException.class,
                        e -> assertThat(e.cycle()).containsExactly("A", "A"));
    }

    @Test
    void unknownDependencyIsRejectedUpFront() {
        assertThatThrownBy(() -> new DependencyGraph(Map.of("A", List.of("MISSING"))))
                .isInstanceOf(DependencyGraph.MissingDependencyException.class)
                .hasMessageContaining("A -> MISSING");
    }

    @Test
    void emptyGraphHasEmptyOrder() {
        assertThat(new DependencyGraph(Map.of()).executionOrder()).isEmpty();
    }
}
