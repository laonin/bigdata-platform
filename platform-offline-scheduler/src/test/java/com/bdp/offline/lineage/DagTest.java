package com.bdp.offline.lineage;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** 驗證依賴決策的保留語義、實際閉環路徑與跨期分離。 */
class DagTest {
    private static final TableId INPUT = new TableId("dev", "cluster", "db", "src");
    private static final SqlLineage.Result RESULT = SqlLineage.parse(
            "DORIS_SQL", "select * from src", "dev", "cluster", "db");

    @Test
    void diamondAndIsolatedComponents() {
        var graph = Map.of(2L, List.of(1L), 3L, List.of(1L), 4L, List.of(2L, 3L), 6L, List.of(5L));
        assertEquals(List.of(), Dag.cycle(graph));
        assertEquals(Set.of(1L, 2L, 3L, 4L), Dag.downstream(1L, graph));
        assertEquals(Set.of(6L), Dag.downstream(6L, graph));
    }

    @Test
    void directSelfLoopAndTwoNodes() {
        assertEquals(List.of(2L, 2L), Dag.cycle(Map.of(2L, List.of(2L))));
        var graph = new LinkedHashMap<Long, List<Long>>();
        graph.put(1L, List.of(2L));
        graph.put(2L, List.of(1L));
        assertEquals(List.of(1L, 2L, 1L), Dag.cycle(graph));
    }

    @Test
    void cyclePathExcludesAcyclicPrefixAndSuffix() {
        var graph = new LinkedHashMap<Long, List<Long>>();
        graph.put(1L, List.of(2L));
        graph.put(2L, List.of(3L));
        graph.put(3L, List.of(9L, 4L));
        graph.put(4L, List.of(2L, 10L));
        assertEquals(List.of(2L, 3L, 4L, 2L), Dag.cycle(graph));
    }

    @Test
    void historicalSelfReferenceDoesNotBlockCurrentGraph() {
        var edges = List.of(new Dag.Edge(1, -1, "MANUAL_PINNED"), new Dag.Edge(2, 0, "AUTO_CONFIRMED"),
                new Dag.Edge(3, 0, "MANUAL_EXCLUDED"), new Dag.Edge(4, 0, "AUTO_SUGGESTED"));
        assertEquals(List.of(2L), Dag.sameCycle(edges));
        assertTrue(Dag.cycle(Map.of(1L, Dag.sameCycle(edges))).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> new Dag.Edge(1, 1, "MANUAL_PINNED"));
        assertThrows(IllegalArgumentException.class, () -> new Dag.Edge(1, 0, "INVALID"));
    }

    @Test
    void deepGraphsDoNotConsumeCallStack() {
        var graph = new LinkedHashMap<Long, List<Long>>();
        for (long i = 1; i < 50_000; i++) graph.put(i, List.of(i + 1));
        assertTrue(Dag.cycle(graph).isEmpty());
        assertEquals(50_000, Dag.downstream(50_000, graph).size());
        graph.put(50_000L, List.of(49_999L));
        assertEquals(List.of(49_999L, 50_000L, 49_999L), Dag.cycle(graph));
    }

    @Test
    void uniqueTrustedProducerCanReplaceObsoleteAutoEdge() {
        var obsolete = new Dag.Edge(5, 0, "AUTO_CONFIRMED");
        var resolution = Dag.resolve(1, RESULT, Map.of(INPUT, List.of(1L, 2L, 2L)), List.of(obsolete));
        assertEquals(Set.of(new Dag.Edge(2, 0, "AUTO_CONFIRMED")), resolution.added());
        assertEquals(Set.of(obsolete), resolution.removed());
    }

    @Test
    void neverInferFromAnotherEnvironmentOrSelf() {
        var other = new TableId("prod", "cluster", "db", "src");
        var result = Dag.resolve(1, RESULT, Map.of(other, List.of(2L), INPUT, List.of(1L)), List.of());
        assertTrue(result.edges().isEmpty());
        assertEquals(Set.of(INPUT), result.unresolved());
    }

    @Test
    void multipleProducersRequireManualChoice() {
        var result = Dag.resolve(1, RESULT, Map.of(INPUT, List.of(3L, 2L)), List.of());
        assertEquals(List.of(2L, 3L), result.multiple().get(INPUT));
        assertTrue(Dag.sameCycle(result.edges()).isEmpty());
        assertEquals(2, result.added().size());
    }

    @Test
    void manualDecisionsSurviveReparseAndExclusionIsPeriodSpecific() throws Exception {
        var decisions = List.of(new Dag.Edge(3, 0, "MANUAL_PINNED"), new Dag.Edge(2, 0, "MANUAL_EXCLUDED"),
                new Dag.Edge(2, -1, "MANUAL_PINNED"));
        var result = Dag.resolve(1, RESULT, Map.of(INPUT, List.of(2L)), decisions);
        assertEquals(decisions, result.edges());
        assertEquals(List.of(3L), Dag.sameCycle(result.edges()));
        assertTrue(result.added().isEmpty());
        assertTrue(result.removed().isEmpty());
        ObjectMapper mapper = new ObjectMapper();
        assertEquals(decisions.get(0), mapper.readValue(mapper.writeValueAsBytes(decisions.get(0)), Dag.Edge.class));
    }

    @Test
    void unreliableParseCannotEraseKnownUpstreams() {
        var old = new Dag.Edge(2, 0, "AUTO_CONFIRMED");
        var incomplete = SqlLineage.parse("HIVE_SQL", "select * from src where (", "dev", "cluster", "db");
        var result = Dag.resolve(1, incomplete, Map.of(INPUT, List.of(3L)), List.of(old));
        assertTrue(result.removed().isEmpty());
        assertEquals(Set.of(new Dag.Edge(3, 0, "AUTO_SUGGESTED")), result.added());
        assertEquals(List.of(2L), Dag.sameCycle(result.edges()));
    }
}
