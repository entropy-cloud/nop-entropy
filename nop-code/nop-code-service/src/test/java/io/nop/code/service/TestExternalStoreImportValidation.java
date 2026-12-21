package io.nop.code.service;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.exceptions.NopException;
import io.nop.code.dao.dto.ExternalStoreImportResult;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI16 外部 store 导入校验矩阵（plan 2641 Phase 3）：每条用例断言错误码 + 参数 +
 * 零写入 + 旧行/旧指纹不变；gap 端点未声明是合法情形。
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestExternalStoreImportValidation extends TestExternalStoreImportSupport {

    private static final String NODES_AB =
            "[{\"id\":\"external://A\",\"type\":\"PARA\"},{\"id\":\"external://B\",\"type\":\"PARA\"}]";

    private String preparedIndex(String tag) {
        String indexId = newIndex(tag);
        importer.importStore(indexId, samplePath("external-graph.json"));
        return indexId;
    }

    @Test
    public void testIndexAndFileErrors() {
        NopException missingIndexId = importFails("", samplePath("external-graph.json"));
        assertEquals(NopCodeErrors.ERR_CODE_INDEX_NOT_FOUND.getErrorCode(), missingIndexId.getErrorCode());

        NopException unknownIndex = importFails("no-such-index-" + System.nanoTime(), samplePath("external-graph.json"));
        assertEquals(NopCodeErrors.ERR_CODE_INDEX_NOT_FOUND.getErrorCode(), unknownIndex.getErrorCode());

        String indexId = newIndex("file-missing");
        String missingPath = Path.of("target", "no-such-file-" + System.nanoTime() + ".json")
                .toAbsolutePath().toString();
        NopException fileMissing = importFails(indexId, missingPath);
        assertEquals(NopCodeErrors.ERR_CODE_IMPORT_FORMAT.getErrorCode(), fileMissing.getErrorCode());
        assertEquals("path", fileMissing.getParam(NopCodeErrors.ARG_FIELD));
        assertEquals("file-not-found", fileMissing.getParam(NopCodeErrors.ARG_REASON));
    }

    @Test
    public void testRootAndTopLevelErrors() {
        String indexId = preparedIndex("root");
        assertFormatCase(indexId, "{", "root", "json-parse-failed");
        assertFormatCase(indexId, "[1,2]", "root", "not-object");
        assertFormatCase(indexId, "{\"nodes\":[],\"edges\":[]}", "sourceSystem", "missing");
        assertFormatCase(indexId, "{\"sourceSystem\":123,\"nodes\":[],\"edges\":[]}", "sourceSystem", "not-string");
        assertFormatCase(indexId, "{\"sourceSystem\":\"\",\"nodes\":[],\"edges\":[]}", "sourceSystem", "empty");
        assertFormatCase(indexId, "{\"sourceSystem\":\"" + "a".repeat(101) + "\",\"nodes\":[],\"edges\":[]}",
                "sourceSystem", "too-long");
        assertFormatCase(indexId, "{\"sourceSystem\":\"x\",\"formatVersion\":2,\"nodes\":[],\"edges\":[]}",
                "formatVersion", "not-string");
        assertFormatCase(indexId, "{\"sourceSystem\":\"x\",\"formatVersion\":\"1.0\",\"nodes\":[],\"edges\":[]}",
                "formatVersion", "unsupported-major");
        assertFormatCase(indexId, "{\"sourceSystem\":\"x\",\"formatVersion\":\"02\",\"nodes\":[],\"edges\":[]}",
                "formatVersion", "unsupported-major");
    }

    @Test
    public void testNodesErrors() {
        String indexId = preparedIndex("nodes");
        assertFormatCase(indexId, "{\"sourceSystem\":\"x\",\"edges\":[]}", "nodes", "missing");
        assertFormatCase(indexId, "{\"sourceSystem\":\"x\",\"nodes\":{},\"edges\":[]}", "nodes", "not-array");
        assertFormatCase(indexId, "{\"sourceSystem\":\"x\",\"nodes\":[1],\"edges\":[]}", "nodes", "item-not-object");
        assertFormatCase(indexId, "{\"sourceSystem\":\"x\",\"nodes\":[{\"type\":\"T\"}],\"edges\":[]}",
                "nodes.id", "missing");
        assertFormatCase(indexId, "{\"sourceSystem\":\"x\",\"nodes\":[{\"id\":\"A\"}],\"edges\":[]}",
                "nodes.type", "missing");
        assertFormatCase(indexId, "{\"sourceSystem\":\"x\",\"nodes\":[{\"id\":\"\",\"type\":\"T\"}],\"edges\":[]}",
                "nodes.id", "empty");
        assertFormatCase(indexId, "{\"sourceSystem\":\"x\",\"nodes\":[{\"id\":\"A\",\"type\":1}],\"edges\":[]}",
                "nodes.type", "not-string");
        assertFormatCase(indexId, "{\"sourceSystem\":\"x\",\"nodes\":[{\"id\":\"" + "a".repeat(501)
                + "\",\"type\":\"T\"}],\"edges\":[]}", "nodes.id", "too-long");
        assertFormatCase(indexId, "{\"sourceSystem\":\"x\",\"nodes\":[{\"id\":\"///\",\"type\":\"T\"}],\"edges\":[]}",
                "nodes.id", "empty-name-segment");
        assertFormatCase(indexId, "{\"sourceSystem\":\"x\",\"nodes\":[{\"id\":\"/" + "a".repeat(201)
                + "\",\"type\":\"T\"}],\"edges\":[]}", "nodes.id", "name-too-long");
        assertFormatCase(indexId, "{\"sourceSystem\":\"x\",\"nodes\":[{\"id\":\"A\",\"type\":\"T1\"},"
                + "{\"id\":\"A\",\"type\":\"T2\"}],\"edges\":[]}", "nodes.id", "duplicate-id-type-conflict");
    }

    @Test
    public void testEdgesErrors() {
        String indexId = preparedIndex("edges");
        assertFormatCase(indexId, "{\"sourceSystem\":\"x\",\"nodes\":" + NODES_AB + "}", "edges", "missing");
        assertFormatCase(indexId, "{\"sourceSystem\":\"x\",\"nodes\":" + NODES_AB + ",\"edges\":{}}",
                "edges", "not-array");
        assertFormatCase(indexId, "{\"sourceSystem\":\"x\",\"nodes\":" + NODES_AB + ",\"edges\":[1]}",
                "edges", "item-not-object");
        assertFormatCase(indexId, minimalGraph(NODES_AB, "[{\"target\":\"external://B\",\"type\":\"T\"}]"),
                "edges.source", "missing");
        assertFormatCase(indexId, minimalGraph(NODES_AB, "[{\"source\":\"external://A\",\"type\":\"T\"}]"),
                "edges.target", "missing");
        assertFormatCase(indexId, minimalGraph(NODES_AB, "[{\"source\":\"external://A\",\"target\":\"external://B\"}]"),
                "edges.type", "missing");
        assertFormatCase(indexId, minimalGraph(NODES_AB,
                "[{\"source\":\"external://C\",\"target\":\"external://B\",\"type\":\"T\"}]"),
                "edges.source", "undeclared-endpoint");
        assertFormatCase(indexId, minimalGraph(NODES_AB,
                "[{\"source\":\"external://A\",\"target\":\"external://B\",\"type\":\"T\",\"provenance\":5}]"),
                "edges.provenance", "not-string");
        assertFormatCase(indexId, minimalGraph(NODES_AB,
                "[{\"source\":\"external://A\",\"target\":\"external://B\",\"type\":\"T\",\"provenance\":\""
                        + "a".repeat(101) + "\"}]"), "edges.provenance", "too-long");
        assertFormatCase(indexId, minimalGraph(NODES_AB,
                "[{\"source\":\"external://A\",\"target\":\"external://B\",\"type\":\"///\"}]"),
                "edges.type", "empty-after-normalization");
        assertFormatCase(indexId, minimalGraph(NODES_AB,
                "[{\"source\":\"external://A\",\"target\":\"external://B\",\"type\":\"" + "A".repeat(31) + "\"}]"),
                "edges.type", "edge-type-too-long");
        assertFormatCase(indexId, minimalGraph(NODES_AB,
                "[{\"source\":\"external://A\",\"target\":\"external://B\",\"type\":\"per-form\"},"
                        + "{\"source\":\"external://A\",\"target\":\"external://B\",\"type\":\"PER_FORM\"}]"),
                "edges.type", "normalized-type-conflict");
        assertFormatCase(indexId, minimalGraph(NODES_AB,
                "[{\"source\":\"external://A\",\"target\":\"external://B\",\"type\":\"T\",\"provenance\":\"static\"},"
                        + "{\"source\":\"external://A\",\"target\":\"external://B\",\"type\":\"T\",\"provenance\":\"inferred\"}]"),
                "edges", "duplicate-key-payload-conflict");
        assertFormatCase(indexId, minimalGraph(NODES_AB,
                "[{\"source\":\"" + "a".repeat(501) + "\",\"target\":\"external://B\",\"type\":\"T\"}]"),
                "edges.source", "too-long");
        assertFormatCase(indexId, minimalGraph(NODES_AB,
                "[{\"source\":\"external://A\",\"target\":\"external://B\",\"type\":\"A" + "-".repeat(5000) + "\"}]"),
                "edges", "ext-data-too-large");
    }

    @Test
    public void testNativeEdgeTypeCollisionRejected() {
        String indexId = preparedIndex("native-collision");
        assertFormatCase(indexId, minimalGraph(NODES_AB,
                        "[{\"source\":\"external://A\",\"target\":\"external://B\",\"type\":\"IMPORT\"}]"),
                "edges.type", "native-edge-type-collision");
    }

    @Test
    public void testGapsErrors() {
        String indexId = preparedIndex("gaps");
        assertFormatCase(indexId, graph(NODES_AB, "[]", "{}"), "gaps", "not-array");
        assertFormatCase(indexId, graph(NODES_AB, "[]", "[1]"), "gaps", "item-not-object");
        assertFormatCase(indexId, graph(NODES_AB, "[]", "[{\"target\":\"external://B\",\"type\":\"T\"}]"),
                "gaps.source", "missing");
        assertFormatCase(indexId, graph(NODES_AB, "[]",
                "[{\"source\":\"external://A\",\"target\":\"external://B\",\"type\":\"T\",\"reason\":5}]"),
                "gaps.reason", "not-string");
        assertFormatCase(indexId, graph(NODES_AB, "[]",
                "[{\"source\":\"external://A\",\"target\":\"external://B\",\"type\":\"T\",\"reason\":\""
                        + "a".repeat(201) + "\"}]"), "gaps.reason", "too-long");
        assertFormatCase(indexId, graph(NODES_AB,
                "[{\"source\":\"external://A\",\"target\":\"external://B\",\"type\":\"T\"}]",
                "[{\"source\":\"external://A\",\"target\":\"external://B\",\"type\":\"T\"}]"),
                "gaps", "gap-conflicts-resolved-edge");
    }

    @Test
    public void testGapEndpointUndeclaredIsLegal() {
        String indexId = newIndex("gap-endpoint");
        String json = graph(NODES_AB, "[]",
                "[{\"source\":\"external://UNKNOWN/ONE\",\"target\":\"external://UNKNOWN/TWO\",\"type\":\"PERFORM\","
                        + "\"reason\":\"dynamic\"}]");
        ExternalStoreImportResult result = importer.importStore(indexId, writeJson(json));
        assertEquals(0, result.getImported());
        assertEquals(1, result.getGapEdges());
        assertTrue(result.getIsolatedNodes() == 2, "both declared nodes are isolated");
    }
}
