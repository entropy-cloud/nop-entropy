package io.nop.code.service;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.beans.ApiResponse;
import io.nop.code.dao.dto.ExternalStoreImportResult;
import io.nop.code.dao.entity.NopCodeSymbol;
import io.nop.code.dao.entity.NopResourceDependency;
import io.nop.code.service.api.IResourceDependencyIndexService;
import io.nop.code.service.graph.NopCodeResourceGraphBizModel;
import io.nop.code.service.graph.ResourceNodeDetailDto;
import io.nop.graphql.core.ast.GraphQLOperationType;

import jakarta.inject.Inject;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI16 跨系统端到端证明（plan 2641 Phase 4）：平台模型索引 + 外部 store 导入在同一图中，
 * 经 GraphQL RPC mutation 接线，覆盖路径/影响/gap/节点详情/层隔离/anti-hollow。
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestExternalStoreImportGraphE2E extends TestExternalStoreImportSupport {

    @Inject
    IResourceDependencyIndexService resourceDependencyIndexService;

    @Inject
    NopCodeResourceGraphBizModel resourceGraphBizModel;

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> impactedNodes(Map<String, Object> impact) {
        return (List<Map<String, Object>>) impact.get("impactedNodes");
    }

    private boolean containsNode(List<Map<String, Object>> nodes, String nodeId) {
        return nodes.stream().anyMatch(n -> nodeId.equals(n.get("nodeId")));
    }

    /** 建一个已索引的平台 index，返回 [indexId, 平台桥接路径, 平台符号 kind]。 */
    private Object[] preparePlatformIndex(String tag) {
        String indexId = newIndex(tag);
        resourceDependencyIndexService.indexResourceDependencies(indexId, fixtureDir());
        List<NopResourceDependency> rows = rowsOf(indexId);
        assertFalse(rows.isEmpty(), "platform fixture must produce dependency rows");

        // 选一个有平台符号的路径作为桥接节点（symbol.filePath 命中）
        String bridgedPath = null;
        List<String> kinds = new ArrayList<>();
        for (NopCodeSymbol symbol : daoProvider.daoFor(NopCodeSymbol.class).findAllByQuery(
                new io.nop.api.core.beans.query.QueryBean())) {
            if (!indexId.equals(symbol.getIndexId()) || symbol.getFilePath() == null)
                continue;
            bridgedPath = symbol.getFilePath();
            kinds.add(symbol.getKind());
            break;
        }
        assertNotNull(bridgedPath, "platform fixture must persist at least one symbol");
        return new Object[]{indexId, bridgedPath, kinds.get(0)};
    }

    @Test
    public void testMutationWiringReachesImporter() {
        String indexId = newIndex("wiring");
        Map<String, Object> args = new HashMap<>();
        args.put("indexId", indexId);
        args.put("jsonPath", samplePath("external-graph.json"));

        ApiResponse<?> response = rpc(GraphQLOperationType.mutation, "NopCodeIndex__importExternalStore", args);
        assertTrue(response.isOk(), "rpc failed: " + response);
        assertEquals(3, externalRowsOf(indexId).size(), "mutation really reached the importer");
    }

    @Test
    public void testCrossSystemTracePathAndBridge() {
        Object[] platform = preparePlatformIndex("e2e-trace");
        String indexId = (String) platform[0];
        String bridgedPath = (String) platform[1];

        String json = "{\"sourceSystem\":\"analysis-store\",\"nodes\":["
                + "{\"id\":\"external://EXT/CALLER\",\"type\":\"PROGRAM\"},"
                + "{\"id\":\"PROG1/MAIN\",\"type\":\"SECTION\"},"
                + "{\"id\":\"" + bridgedPath.replace("\\", "\\\\") + "\",\"type\":\"EXTERNAL_PROGRAM\"}],"
                + "\"edges\":[{\"source\":\"external://EXT/CALLER\",\"target\":\""
                + bridgedPath.replace("\\", "\\\\")
                + "\",\"type\":\"CALL\",\"provenance\":\"static\"}]}";
        ExternalStoreImportResult result = importer.importStore(indexId, writeJson(json));
        assertFalse(result.getBridgedNodes().isEmpty(), "bridged node reported");
        assertEquals(bridgedPath, result.getBridgedNodes().get(0).getNodeId());

        List<io.nop.code.service.graph.TracePathDto> paths =
                resourceGraphBizModel.findTracePath(indexId, "external://EXT/CALLER", bridgedPath, 3, 8);
        assertFalse(paths.isEmpty(), "external resolved edge must enter the path graph");
        List<String> pathNodes = paths.get(0).getNodeIds();
        assertTrue(pathNodes.contains("external://EXT/CALLER"));
        assertTrue(pathNodes.contains(bridgedPath), "path crosses system boundary: " + pathNodes);

        // deltaLayer 隔离：外部 hop = external；平台 hop = base
        Map<String, Object> externalHop = paths.get(0).getHops().get(0);
        assertEquals("external", externalHop.get("deltaLayer"));
        NopResourceDependency platformRow = rowsOf(indexId).stream()
                .filter(r -> "base".equals(r.getDeltaLayer())).findFirst().orElseThrow();
        List<io.nop.code.service.graph.TracePathDto> platformPaths = resourceGraphBizModel.findTracePath(
                indexId, platformRow.getFromPath(), platformRow.getToPath(), 1, 3);
        assertFalse(platformPaths.isEmpty());
        assertEquals("base", platformPaths.get(0).getHops().get(0).get("deltaLayer"));
    }

    @Test
    public void testTraceImpactBothDirections() {
        Object[] platform = preparePlatformIndex("e2e-impact");
        String indexId = (String) platform[0];
        String bridgedPath = (String) platform[1];

        String json = "{\"sourceSystem\":\"analysis-store\",\"nodes\":["
                + "{\"id\":\"external://EXT/CALLER\",\"type\":\"PROGRAM\"},"
                + "{\"id\":\"" + bridgedPath.replace("\\", "\\\\") + "\",\"type\":\"EXTERNAL_PROGRAM\"}],"
                + "\"edges\":[{\"source\":\"external://EXT/CALLER\",\"target\":\""
                + bridgedPath.replace("\\", "\\\\")
                + "\",\"type\":\"CALL\",\"provenance\":\"static\"}]}";
        importer.importStore(indexId, writeJson(json));

        Map<String, Object> down = resourceGraphBizModel.getTraceImpact(indexId, bridgedPath, "down", 5);
        assertTrue(containsNode(impactedNodes(down), "external://EXT/CALLER"),
                "down from target finds external caller: " + down);
        Map<String, Object> up = resourceGraphBizModel.getTraceImpact(indexId, "external://EXT/CALLER", "up", 5);
        assertTrue(containsNode(impactedNodes(up), bridgedPath),
                "up from caller finds target: " + up);
    }

    @Test
    public void testNodeDetailWithoutSchemePrefixAndBridge() {
        Object[] platform = preparePlatformIndex("e2e-detail");
        String indexId = (String) platform[0];
        String bridgedPath = (String) platform[1];
        String platformKind = (String) platform[2];

        String json = "{\"sourceSystem\":\"analysis-store\",\"nodes\":["
                + "{\"id\":\"external://EXT/CALLER\",\"type\":\"PROGRAM\"},"
                + "{\"id\":\"PROG1/MAIN\",\"type\":\"SECTION\"},"
                + "{\"id\":\"" + bridgedPath.replace("\\", "\\\\") + "\",\"type\":\"EXTERNAL_PROGRAM\"}],"
                + "\"edges\":[]}";
        importer.importStore(indexId, writeJson(json));

        ResourceNodeDetailDto externalDetail = resourceGraphBizModel.getResourceNodeDetail(
                indexId, "external://EXT/CALLER", 100);
        Map<String, Object> externalSymbol = firstSymbol(externalDetail, "EXTERNAL_NODE");
        assertEquals("PROGRAM", externalSymbol.get("fieldType"));
        assertEquals("CALLER", externalSymbol.get("name"));

        ResourceNodeDetailDto plainDetail = resourceGraphBizModel.getResourceNodeDetail(indexId, "PROG1/MAIN", 100);
        assertNotNull(firstSymbol(plainDetail, "EXTERNAL_NODE"), "query does not rely on scheme prefix");

        ResourceNodeDetailDto bridgeDetail = resourceGraphBizModel.getResourceNodeDetail(indexId, bridgedPath, 100);
        assertNotNull(firstSymbol(bridgeDetail, "EXTERNAL_NODE"), "external representation kept");
        assertNotNull(firstSymbol(bridgeDetail, platformKind), "platform representation kept");
        Map<String, Object> bridgeExternal = firstSymbol(bridgeDetail, "EXTERNAL_NODE");
        assertEquals("EXTERNAL_PROGRAM", bridgeExternal.get("fieldType"));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> firstSymbol(ResourceNodeDetailDto detail, String kind) {
        for (Map<String, Object> symbol : detail.getSymbols()) {
            if (kind != null && kind.equals(symbol.get("kind")))
                return symbol;
        }
        return null;
    }

    @Test
    public void testMixedGraphGaps() {
        Object[] platform = preparePlatformIndex("e2e-gaps");
        String indexId = (String) platform[0];
        savePlatformRow(indexId, "file:/platform/unresolved-from", "file:/platform/unresolved-to",
                "LOADER_REF", false);

        String json = "{\"sourceSystem\":\"analysis-store\",\"nodes\":[],"
                + "\"edges\":[],\"gaps\":[{\"source\":\"external://GAP/A\",\"target\":\"external://GAP/B\","
                + "\"type\":\"PERFORM\",\"reason\":\"dynamic\"}]}";
        importer.importStore(indexId, writeJson(json));

        Map<String, Object> gaps = resourceGraphBizModel.getGraphGaps(indexId);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> unresolved = (List<Map<String, Object>>) gaps.get("unresolvedEdges");
        assertTrue(unresolved.stream().anyMatch(m -> "file:/platform/unresolved-to".equals(m.get("toPath"))),
                "platform unresolved edge kept: " + unresolved);
        assertTrue(unresolved.stream().anyMatch(m -> "external://GAP/B".equals(m.get("toPath"))),
                "imported gap disclosed: " + unresolved);
        @SuppressWarnings("unchecked")
        Map<String, Object> summary = (Map<String, Object>) gaps.get("summary");
        assertEquals(Boolean.FALSE, summary.get("provenComplete"));
    }

    @Test
    public void testGraphFingerprintCoversBothSystems() {
        Object[] platform = preparePlatformIndex("e2e-fp");
        String indexId = (String) platform[0];
        String before = index(indexId).getGraphFingerprint();
        importer.importStore(indexId, samplePath("external-graph.json"));
        String after = index(indexId).getGraphFingerprint();
        assertNotNull(after);
        assertNotEquals(before, after, "external edges change the all-resolved fingerprint");
        assertEquals(io.nop.code.service.graph.ResourceGraphBuilder
                .computeFingerprint(rowsOf(indexId)).fingerprint, after);
    }
}
