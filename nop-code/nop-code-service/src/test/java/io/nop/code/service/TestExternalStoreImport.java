package io.nop.code.service;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.exceptions.NopException;
import io.nop.code.dao.dto.ExternalStoreImportResult;
import io.nop.code.dao.entity.NopCodeFile;
import io.nop.code.dao.entity.NopCodeSymbol;
import io.nop.code.dao.entity.NopResourceDependency;
import io.nop.code.service.graph.NopCodeResourceGraphBizModel;
import io.nop.code.service.graph.ResourceGraphBuilder;

import jakarta.inject.Inject;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI16 外部 store 导入主行为测试（plan 2641 Phase 3）：映射、provenance、formatVersion、
 * 节点符号（含孤立节点）、桥接、幂等、指纹回写、上限。
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestExternalStoreImport extends TestExternalStoreImportSupport {

    @Inject
    NopCodeResourceGraphBizModel resourceGraphBizModel;

    @Test
    public void testImportMapsEdgesGapsAndProvenance() {
        String indexId = newIndex("map");
        ExternalStoreImportResult result = importer.importStore(indexId, samplePath("external-graph.json"));

        assertEquals(2, result.getImported());
        assertEquals(1, result.getGapEdges());
        assertEquals(1, result.getIsolatedNodes(), "external://ORPHAN/ONLY is not referenced");
        assertEquals(0, result.getDedupedEdges());
        assertEquals(0, result.getBridgedNodeCount());
        assertEquals("analysis-store", result.getSourceSystem());
        assertNull(result.getFormatVersion(), "fixture omits formatVersion -> implicit v2");

        NopResourceDependency edge = row(indexId, "external://PROG1/MAIN", "external://PROG1/CALC");
        assertEquals("PERFORM", edge.getEdgeType());
        assertEquals("external", edge.getDeltaLayer());
        assertEquals("external/analysis-store", edge.getModuleId());
        assertEquals(0, edge.getLayerPriority());
        assertEquals(Boolean.TRUE, edge.getResolved());
        assertEquals(Boolean.FALSE, edge.getHeuristic());
        assertEquals(EXTRACTOR_ID, edge.getExtractorId());
        assertEquals(1, edge.getVersion());

        Map<String, Object> ext = extDataOf(edge);
        assertEquals("PERFORM", ext.get("edgeTypeRaw"));
        assertEquals("static", ext.get("provenance"));
        assertEquals("PARA", ext.get("sourceType"));
        assertEquals("PARA", ext.get("targetType"));
        assertEquals("2-implicit", ext.get("formatVersion"));
        assertEquals("analysis-store", ext.get("sourceSystem"));
        assertTrue(String.valueOf(ext.get("sourcePath")).contains("external-graph.json"));
        assertFalse(ext.containsKey("gapReason"), "edge extData has no gapReason");

        NopResourceDependency gap = row(indexId, "external://PROG2/ENTRY", "external://UNKNOWN/DYN");
        assertEquals(Boolean.FALSE, gap.getResolved());
        assertEquals(Boolean.FALSE, gap.getHeuristic());
        assertEquals(EXTRACTOR_ID, gap.getExtractorId(), "single extractorId for edges and gaps");
        Map<String, Object> gapExt = extDataOf(gap);
        assertEquals("dynamic-call", gapExt.get("gapReason"));
        assertEquals("PERFORM", gapExt.get("edgeTypeRaw"));
        assertEquals("PARA", gapExt.get("sourceType"));
        assertNull(gapExt.get("targetType"), "undeclared gap endpoint type is null");
    }

    @Test
    public void testNodeSymbolsIncludingIsolatedNodes() {
        String indexId = newIndex("nodes");
        importer.importStore(indexId, samplePath("external-graph.json"));

        NopCodeFile file = externalFile(indexId);
        assertNull(file.getLanguage(), "external store file carries no language");
        List<NopCodeSymbol> symbols = symbolsOfFile(file.getId());
        assertEquals(4, symbols.size(), "all nodes, including the isolated one");

        NopCodeSymbol isolated = symbolOfFile(file.getId(), "external://ORPHAN/ONLY");
        assertEquals("EXTERNAL_NODE", isolated.getKind());
        assertEquals("SECTION", isolated.getFieldType());
        assertEquals("ONLY", isolated.getName());
        assertEquals(EXTERNAL_FILE_PATH, isolated.getFilePath());
        assertNull(isolated.getLanguage(), "external node symbol carries no language");
        assertEquals(indexId, isolated.getIndexId());

        NopCodeSymbol node = symbolOfFile(file.getId(), "external://PROG1/MAIN");
        assertEquals("PARA", node.getFieldType());
        assertEquals("MAIN", node.getName());
    }

    @Test
    public void testReimportIsIdempotent() {
        String indexId = newIndex("idem");
        importer.importStore(indexId, samplePath("external-graph.json"));
        int rows = rowsOf(indexId).size();
        int symbols = symbolsOfFile(externalFile(indexId).getId()).size();
        String fingerprint = index(indexId).getGraphFingerprint();

        ExternalStoreImportResult second = importer.importStore(indexId, samplePath("external-graph.json"));
        assertEquals(2, second.getImported());
        assertEquals(rows, rowsOf(indexId).size(), "no row accumulation");
        assertEquals(symbols, symbolsOfFile(externalFile(indexId).getId()).size(), "no symbol accumulation");
        assertEquals(fingerprint, index(indexId).getGraphFingerprint(), "fingerprint stable");
    }

    @Test
    public void testGraphFingerprintWrittenBackAndQueryable() {
        String indexId = newIndex("fp");
        importer.importStore(indexId, samplePath("external-graph.json"));

        ResourceGraphBuilder.Fingerprint expected = ResourceGraphBuilder.computeFingerprint(rowsOf(indexId));
        assertEquals(expected.fingerprint, index(indexId).getGraphFingerprint());
        assertEquals(expected.extractors, index(indexId).getGraphExtractors());
        assertTrue(index(indexId).getGraphExtractors().contains("external-import-v1:1"));

        Map<String, Object> queryFace = resourceGraphBizModel.getGraphFingerprint(indexId);
        assertEquals(expected.fingerprint, queryFace.get("fingerprint"));
        assertEquals(expected.extractors, queryFace.get("extractors"));
    }

    @Test
    public void testMaxEdgesFailFastKeepsOldState() {
        String indexId = newIndex("cap");
        importer.importStore(indexId, samplePath("external-graph.json"));
        int rowsBefore = rowsOf(indexId).size();
        String fingerprintBefore = index(indexId).getGraphFingerprint();
        int originalMax = getMaxEdges();
        try {
            setMaxEdges(1);
            NopException e = importFails(indexId, samplePath("external-graph.json"));
            assertEquals(NopCodeErrors.ERR_CODE_RESOURCE_EDGE_COUNT_EXCEEDED.getErrorCode(), e.getErrorCode());
            assertEquals(3, e.getParam(NopCodeErrors.ARG_EDGE_COUNT));
            assertEquals(1, e.getParam(NopCodeErrors.ARG_LIMIT));
            assertEquals(indexId, e.getParam(NopCodeErrors.ARG_INDEX_ID));
        } finally {
            setMaxEdges(originalMax);
        }
        assertEquals(rowsBefore, rowsOf(indexId).size(), "old rows unchanged");
        assertEquals(fingerprintBefore, index(indexId).getGraphFingerprint(), "old fingerprint unchanged");
    }

    @Test
    public void testHeuristicProvenanceAndGapBoard() {
        String indexId = newIndex("heur");
        String json = "{\"sourceSystem\":\"analysis-store\",\"formatVersion\":\"2.1\","
                + "\"nodes\":[{\"id\":\"external://A/X\",\"type\":\"PARA\"},{\"id\":\"external://B/Y\",\"type\":\"PARA\"}],"
                + "\"edges\":[{\"source\":\"external://A/X\",\"target\":\"external://B/Y\",\"type\":\"call\","
                + "\"provenance\":\"HEURISTIC\"}],"
                + "\"gaps\":[{\"source\":\"external://B/Y\",\"target\":\"external://UNKNOWN/Z\",\"type\":\"perform\","
                + "\"reason\":\"indirect\"}]}";
        ExternalStoreImportResult result = importer.importStore(indexId, writeJson(json));
        assertEquals("2.1", result.getFormatVersion());

        NopResourceDependency edge = row(indexId, "external://A/X", "external://B/Y");
        assertEquals(Boolean.TRUE, edge.getHeuristic());
        assertEquals("HEURISTIC", extDataOf(edge).get("provenance"));
        assertEquals("2.1", extDataOf(edge).get("formatVersion"));
        assertEquals("CALL", edge.getEdgeType());

        Map<String, Object> gaps = resourceGraphBizModel.getGraphGaps(indexId);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> heuristicEdges = (List<Map<String, Object>>) gaps.get("heuristicEdges");
        assertTrue(heuristicEdges.stream().anyMatch(m -> "external://A/X".equals(m.get("fromPath"))),
                "heuristic edge disclosed: " + heuristicEdges);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> unresolved = (List<Map<String, Object>>) gaps.get("unresolvedEdges");
        assertTrue(unresolved.stream().anyMatch(m -> "external://UNKNOWN/Z".equals(m.get("toPath"))),
                "gap disclosed: " + unresolved);
        @SuppressWarnings("unchecked")
        Map<String, Object> summary = (Map<String, Object>) gaps.get("summary");
        assertEquals(Boolean.FALSE, summary.get("provenComplete"));
    }

    @Test
    public void testEdgeTypeNormalizationKeepsRawAndDedupes() {
        String indexId = newIndex("etype");
        String json = minimalGraph(
                "[{\"id\":\"external://A\",\"type\":\"PARA\"},{\"id\":\"external://B\",\"type\":\"PARA\"}]",
                "[{\"source\":\"external://A\",\"target\":\"external://B\",\"type\":\"perform  go\"},"
                        + "{\"source\":\"external://A\",\"target\":\"external://B\",\"type\":\"perform  go\"},"
                        + "{\"source\":\"external://B\",\"target\":\"external://A\",\"type\":\"call\"}]");
        ExternalStoreImportResult result = importer.importStore(indexId, writeJson(json));
        assertEquals(2, result.getImported());
        assertEquals(1, result.getDedupedEdges());

        NopResourceDependency perform = row(indexId, "external://A", "external://B");
        assertEquals("PERFORM_GO", perform.getEdgeType());
        assertEquals("perform  go", extDataOf(perform).get("edgeTypeRaw"));
        assertTrue(perform.getEdgeType().length() <= 30);

        NopResourceDependency call = row(indexId, "external://B", "external://A");
        assertEquals("CALL", call.getEdgeType(), "raw type stored after normalization");
    }

    @Test
    public void testModulePartitionIsExternal() {
        String indexId = newIndex("module");
        importer.importStore(indexId, samplePath("external-graph.json"));
        List<String> modules = resourceGraphBizModel.getResourceGraphModules(indexId);
        assertTrue(modules.contains("external/analysis-store"), "modules: " + modules);
        assertFalse(modules.contains(NopCodeResourceGraphBizModel.ROOT_PARTITION),
                "external rows must not collapse into (root): " + modules);
    }

    @Test
    public void testBridgedNodesAndPlatformRowsPreserved() {
        String indexId = newIndex("bridge");
        String platformPath = "file:/platform/analysis/base.xmeta";
        savePlatformRow(indexId, "external://PROG1/MAIN", platformPath, "BIZ_REF", true);
        savePlatformSymbol(indexId, "platform-sym-1", "external://PROG1/MAIN", "external://PROG1/MAIN", "CLASS");

        ExternalStoreImportResult result = importer.importStore(indexId, samplePath("external-graph.json"));
        assertEquals(1, result.getBridgedNodeCount());
        assertEquals(1, result.getBridgedNodes().size());
        ExternalStoreImportResult.BridgedNode bridged = result.getBridgedNodes().get(0);
        assertEquals("external://PROG1/MAIN", bridged.getNodeId());
        assertEquals("PARA", bridged.getExternalType());
        assertEquals(List.of("CLASS"), bridged.getPlatformKinds());

        // 平台行不被覆盖/删除
        assertTrue(rowsOf(indexId).stream().anyMatch(r -> "resource-dep-index-v1".equals(r.getExtractorId())
                && platformPath.equals(r.getToPath())), "platform row preserved");

        // 第二次导入不因自身外部符号扩大桥接集合
        ExternalStoreImportResult second = importer.importStore(indexId, samplePath("external-graph.json"));
        assertEquals(1, second.getBridgedNodeCount());
    }

    @Test
    public void testDuplicateNodeIdSameTypeDedupedAndFormatVersionExplicit() {
        String indexId = newIndex("node-dedupe");
        String json = "{\"sourceSystem\":\"analysis-store\",\"formatVersion\":\"2.0\","
                + "\"nodes\":[{\"id\":\"external://A\",\"type\":\"PARA\"},{\"id\":\"external://A\",\"type\":\"PARA\"}],"
                + "\"edges\":[]}";
        ExternalStoreImportResult result = importer.importStore(indexId, writeJson(json));
        assertEquals("2.0", result.getFormatVersion());
        assertEquals(1, symbolsOfFile(externalFile(indexId).getId()).size());
        assertNotNull(result.getSourceSystem());
    }
}
