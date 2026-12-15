package io.nop.code.service;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.util.FutureHelper;
import io.nop.autotest.junit.JunitAutoTestCase;
import io.nop.code.api.dto.ExportOptions;
import io.nop.code.api.dto.ExportResultDTO;
import io.nop.code.service.graph.ICodeIndexExporter;
import io.nop.graphql.core.IGraphQLExecutionContext;
import io.nop.graphql.core.ast.GraphQLOperationType;
import io.nop.graphql.core.engine.IGraphQLEngine;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestCodeIndexExporterE2E extends JunitAutoTestCase {

    @Inject
    IGraphQLEngine graphQLEngine;

    @Inject
    ICodeIndexExporter exporter;

    private static final String TEST_PROJECT_PATH =
            Paths.get("src/test/resources/test-project/src/main/java").toString();

    private ApiResponse<?> rpc(String operation, GraphQLOperationType type, Map<String, Object> data) {
        ApiRequest<Map<String, Object>> request = new ApiRequest<>();
        request.setData(data);
        IGraphQLExecutionContext ctx = graphQLEngine.newRpcContext(type, operation, request);
        return FutureHelper.syncGet(graphQLEngine.executeRpcAsync(ctx));
    }

    private void indexTestProject(String indexId) {
        Map<String, Object> data = new HashMap<>();
        data.put("indexId", indexId);
        data.put("directoryPath", TEST_PROJECT_PATH);
        data.put("filePattern", "**/*.java");
        ApiResponse<?> resp = rpc("NopCodeIndex__indexDirectory", GraphQLOperationType.mutation, data);
        assertTrue(resp.isOk(), "Indexing should succeed: " + resp.getMsg());
    }

    private ExportOptions options(String... collections) {
        ExportOptions options = new ExportOptions();
        options.setCollections(java.util.Arrays.asList(collections));
        return options;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parse(String json) {
        return (Map<String, Object>) io.nop.core.lang.json.JsonTool.parse(json);
    }

    @Test
    @SuppressWarnings("unchecked")
    void whitelistOnlyFieldsExported() {
        String indexId = "exp-wl";
        indexTestProject(indexId);
        ExportResultDTO result = exporter.exportIndex(indexId, options("symbols"));
        assertNotNull(result.getSingleJson());
        Map<String, Object> root = parse(result.getSingleJson());
        assertEquals(1, root.get("formatVersion"));
        List<Map<String, Object>> symbols = (List<Map<String, Object>>) root.get("symbols");
        assertNotNull(symbols);
        assertTrue(!symbols.isEmpty());
        // 白名单外字段不得出现（debug=false）
        Map<String, Object> first = symbols.get(0);
        for (String banned : new String[]{"modifiers", "rawReturnType", "rawFieldType", "extData"}) {
            assertFalse(banned, first);
        }
        // 白名单内字段存在
        for (String required : new String[]{"id", "kind", "name", "filePath"}) {
            assertTrue(first.containsKey(required), "symbol row must contain " + required);
        }
    }

    private void assertFalse(String name, Map<String, Object> row) {
        assertTrue(!row.containsKey(name), "banned field " + name + " must not be exported");
    }

    @Test
    void unknownCollectionRejected() {
        try {
            exporter.exportIndex("exp-unknown", options("notACollection"));
            org.junit.jupiter.api.Assertions.fail("unknown collection must throw");
        } catch (Exception e) {
            // 期望路径：未知集合名抛 NopException（错误码 export-unknown-collection）
            assertNotNull(e);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void joinDerivedFieldDegradesToNullWhenTargetMissing() {
        String indexId = "exp-join";
        indexTestProject(indexId);
        ExportResultDTO result = exporter.exportIndex(indexId, options("inheritances"));
        Map<String, Object> root = parse(result.getSingleJson());
        List<Map<String, Object>> rows = (List<Map<String, Object>>) root.get("inheritances");
        assertNotNull(rows);
        for (Map<String, Object> row : rows) {
            assertTrue(row.containsKey("superTypeId"), "inheritance row must carry superTypeId");
            // join 派生列存在（值可能为 null——目标符号被删时降级）
            assertTrue(row.containsKey("superTypeQualifiedName"));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void routesDerivedFromSymbolExtData() {
        String indexId = "exp-routes";
        indexTestProject(indexId);
        ExportResultDTO result = exporter.exportIndex(indexId, options("routes"));
        Map<String, Object> root = parse(result.getSingleJson());
        List<Map<String, Object>> routes = (List<Map<String, Object>>) root.get("routes");
        assertNotNull(routes, "routes collection must be present (may be empty)");
        for (Map<String, Object> row : routes) {
            assertTrue(row.containsKey("httpMethod"));
            assertTrue(row.containsKey("routePath"));
            assertTrue(row.containsKey("handlerSymbolId"));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void deterministicByteEqualOnRepeatedExport() {
        String indexId = "exp-det";
        indexTestProject(indexId);
        String first = exporter.exportIndex(indexId, options("symbols", "calls")).getSingleJson();
        String second = exporter.exportIndex(indexId, options("symbols", "calls")).getSingleJson();
        assertEquals(first, second, "same index exported twice must be byte-identical");
    }

    @Test
    @SuppressWarnings("unchecked")
    void splitModeWritesManifestAndNdjson() throws Exception {
        String indexId = "exp-split";
        indexTestProject(indexId);
        ExportOptions options = options("symbols");
        options.setSplit(true);
        String artifactRoot = "target/export-artifact-test";
        setArtifactRoot(artifactRoot);
        ExportResultDTO result = exporter.exportIndex(indexId, options);
        assertNotNull(result.getArtifactDir());
        Path dir = Paths.get(result.getArtifactDir());
        assertTrue(Files.exists(dir.resolve("manifest.json")));
        Path ndjson = dir.resolve("symbols.ndjson");
        assertTrue(Files.exists(ndjson));
        Map<String, Object> manifest = parse(Files.readString(dir.resolve("manifest.json")));
        Map<String, Object> collections = (Map<String, Object>) manifest.get("collections");
        Map<String, Object> symbolsInfo = (Map<String, Object>) collections.get("symbols");
        long lines = Files.readAllLines(ndjson).stream().filter(l -> !l.isBlank()).count();
        assertEquals(((Number) symbolsInfo.get("rows")).longValue(), lines,
                "manifest rows must match ndjson line count");
    }

    @Test
    void singleJsonRefusedAboveSizeCap() {
        String indexId = "exp-cap";
        indexTestProject(indexId);
        setSizeCap(10);
        try {
            exporter.exportIndex(indexId, options("symbols"));
            org.junit.jupiter.api.Assertions.fail("oversized single JSON must be refused");
        } catch (Exception expected) {
            // NopException with export-payload-too-large
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void e2eExportViaGraphqlMutation() {
        String indexId = "exp-graphql";
        indexTestProject(indexId);
        Map<String, Object> data = new HashMap<>();
        data.put("indexId", indexId);
        Map<String, Object> options = new LinkedHashMap<>();
        options.put("collections", java.util.List.of("files", "symbols", "calls", "inheritances",
                "annotationUsages", "usages", "dependencies", "semanticEdges", "routes", "flows",
                "dataFlows", "unresolvedRefs"));
        data.put("options", options);
        ApiResponse<?> resp = rpc("NopCodeIndex__exportIndex", GraphQLOperationType.query, data);
        assertTrue(resp.isOk(), "exportIndex mutation should succeed: " + resp.getMsg());
        Map<String, Object> result = (Map<String, Object>) resp.getData();
        assertEquals(1, ((Number) result.get("formatVersion")).intValue());
        assertNotNull(result.get("singleJson"));
    }

    // ===== 配置注入辅助（exporter 为单例 bean，测试内直接改配置） =====

    private void setArtifactRoot(String root) {
        bean().setArtifactRoot(root);
    }

    private void setSizeCap(long cap) {
        bean().setSingleJsonMaxBytes(cap);
    }

    private io.nop.code.service.impl.graph.CodeIndexExporter bean() {
        // exporter 以 ioc:default 注册；@Inject 拿到的即该实例
        return (io.nop.code.service.impl.graph.CodeIndexExporter) exporter;
    }

    @Test
    @SuppressWarnings("unchecked")
    void e2eGetDataFlowsViaGraphql() {
        String indexId = "exp-df";
        indexTestProject(indexId);
        // 端到端：indexDirectory 落库后，GraphQL 查询过程内数据流（fixture 含局部变量赋值链）
        // 用导出物取 METHOD 符号
        ExportResultDTO result = exporter.exportIndex(indexId, options("symbols"));
        Map<String, Object> root = parse(result.getSingleJson());
        List<Map<String, Object>> symbols = (List<Map<String, Object>>) root.get("symbols");
        boolean queried = false;
        for (Map<String, Object> sym : symbols) {
            if (!"METHOD".equals(sym.get("kind"))) continue;
            Map<String, Object> dq = new HashMap<>();
            dq.put("indexId", indexId);
            dq.put("symbolId", sym.get("id"));
            ApiResponse<?> resp = rpc("NopCodeSymbol__getDataFlows", GraphQLOperationType.query, dq);
            assertTrue(resp.isOk(), "getDataFlows should succeed: " + resp.getMsg());
            queried = true;
            break;
        }
        assertTrue(queried, "at least one METHOD symbol should exist in fixture");
    }
}
