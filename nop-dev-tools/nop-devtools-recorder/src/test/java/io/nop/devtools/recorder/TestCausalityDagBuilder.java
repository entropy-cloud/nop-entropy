package io.nop.devtools.recorder;

import io.nop.devtools.recorder.causality.CausalityDagBuilder;
import io.nop.devtools.recorder.lineage.RecordedStep;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class TestCausalityDagBuilder {

    private RecordedStep step(int index, String op, String entity) {
        RecordedStep step = new RecordedStep(index, "req-" + index, "graphql", "op" + index, index, index);
        if (op != null) {
            Map<String, Object> write = new java.util.LinkedHashMap<>();
            write.put("entity", entity);
            write.put("rowKey", entity + "#" + index);
            write.put("op", op);
            step.setCommittedWrites(List.of(write));
        }
        return step;
    }

    @Test
    public void testLamportBarrierEdges() {
        List<RecordedStep> steps = new ArrayList<>();
        steps.add(step(0, null, null));
        steps.add(step(1, null, null));
        steps.add(step(2, null, null));
        Map<String, Object> dag = new CausalityDagBuilder().build(steps, List.of(), List.of());

        assertEquals(3, ((List<?>) dag.get("apiCalls")).size());
        List<Map<String, Object>> edges = edges(dag);
        assertEquals(2, edges.stream().filter(e -> "lamport-barrier".equals(e.get("kind"))).count());
        assertTrue(edges.stream().anyMatch(e ->
                Integer.valueOf(0).equals(e.get("from")) && Integer.valueOf(1).equals(e.get("to"))));
    }

    @Test
    public void testWriteReadAndWriteWriteEdges() {
        List<RecordedStep> steps = new ArrayList<>();
        steps.add(step(0, "insert", "Order"));   // 写 Order
        steps.add(step(1, "insert", "OrderItem")); // 写 OrderItem
        steps.add(step(2, null, null));
        steps.get(2).setReadEntities(List.of("Order")); // 读 Order

        Map<String, Object> dag = new CausalityDagBuilder().build(steps, List.of(), List.of());
        List<Map<String, Object>> edges = edges(dag);
        assertTrue(edges.stream().anyMatch(e ->
                "write-read".equals(e.get("kind"))
                        && Integer.valueOf(0).equals(e.get("from"))
                        && Integer.valueOf(2).equals(e.get("to"))));
        assertEquals(2, ((List<?>) dag.get("dbOps")).size());
    }

    @Test
    public void testWriteWriteEdge() {
        List<RecordedStep> steps = new ArrayList<>();
        steps.add(step(0, "update", "Order"));
        steps.add(step(1, "update", "Order"));
        Map<String, Object> dag = new CausalityDagBuilder().build(steps, List.of(), List.of());
        List<Map<String, Object>> edges = edges(dag);
        assertTrue(edges.stream().anyMatch(e ->
                "write-write".equals(e.get("kind"))
                        && Integer.valueOf(0).equals(e.get("from"))
                        && Integer.valueOf(1).equals(e.get("to"))));
    }

    @Test
    public void testDataDepEdges() {
        List<RecordedStep> steps = new ArrayList<>();
        steps.add(step(0, "insert", "Order"));
        steps.add(step(1, "insert", "OrderItem"));

        List<Map<String, Object>> bindings = List.of(
                Map.of("kind", "request", "stepIndex", 1, "varName", "Order_orderId"));
        List<int[]> dataDepEdges = List.of(new int[]{0, 1});

        Map<String, Object> dag = new CausalityDagBuilder().build(steps, bindings, dataDepEdges);
        List<Map<String, Object>> edges = edges(dag);
        assertTrue(edges.stream().anyMatch(e ->
                "data-dep".equals(e.get("kind"))
                        && Integer.valueOf(0).equals(e.get("from"))
                        && Integer.valueOf(1).equals(e.get("to"))));
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> edges(Map<String, Object> dag) {
        return (List<Map<String, Object>>) dag.get("causalEdges");
    }
}
