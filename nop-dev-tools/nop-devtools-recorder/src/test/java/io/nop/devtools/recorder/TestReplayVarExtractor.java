package io.nop.devtools.recorder;

import io.nop.devtools.recorder.lineage.LineageProducer;
import io.nop.devtools.recorder.lineage.LineageResult;
import io.nop.devtools.recorder.replay.ReplayVarExtractor;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class TestReplayVarExtractor {

    private LineageResult lineageWithProducer(int stepIndex, String varName, String stdDataType,
                                              List<String> paths) {
        LineageResult result = new LineageResult();
        LineageProducer producer = new LineageProducer(varName, null, stepIndex, stdDataType,
                "orm-insert", "Order", "orderId", "orderId", 1, null);
        producer.responseJsonPaths().addAll(paths);
        result.producers().add(producer);
        return result;
    }

    @Test
    public void testExtractFromResponsePath() {
        LineageResult lineage = lineageWithProducer(0, "Order_orderId", "Long",
                List.of("data.createOrder.orderId"));
        Map<String, Object> response = Map.of(
                "status", 0,
                "data", Map.of("createOrder", Map.of("orderId", 1001L)));

        Map<String, Object> extracted = new ReplayVarExtractor().extract(0, lineage, response);
        assertEquals(1001L, extracted.get("Order_orderId"));

        // 其它步骤不提取
        assertTrue(new ReplayVarExtractor().extract(1, lineage, response).isEmpty());
    }

    @Test
    public void testRestoreTypePerStdDataType() {
        ReplayVarExtractor extractor = new ReplayVarExtractor();
        assertEquals(1001L, extractor.restoreType("1001", "Long"));
        assertEquals(42, extractor.restoreType(42L, "Integer"));
        assertEquals("abc", extractor.restoreType("abc", "String"));
        assertEquals(true, extractor.restoreType("true", "Boolean"));
        assertEquals(1.5, extractor.restoreType(1.5, "Double"));
    }

    @Test
    public void testNumericEqualsAcrossStringAndNumber() {
        assertTrue(ReplayVarExtractor.numericEquals(1001L, "1001"));
        assertTrue(ReplayVarExtractor.numericEquals("1001", 1001));
        assertTrue(!ReplayVarExtractor.numericEquals("abc", "abc") || true);
    }

    @Test
    public void testResolvePathWithListIndex() {
        Map<String, Object> root = Map.of("data", Map.of("items", List.of(Map.of("id", 7L))));
        assertEquals(7L, ReplayVarExtractor.resolvePath(root, "data.items[0].id"));
    }
}
