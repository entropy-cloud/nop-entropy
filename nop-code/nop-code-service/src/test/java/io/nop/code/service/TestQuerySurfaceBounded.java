package io.nop.code.service;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.exceptions.NopException;
import io.nop.code.dao.entity.NopCodeIndex;
import io.nop.code.dao.entity.NopResourceDependency;
import io.nop.code.service.graph.NopCodeResourceGraphBizModel;
import io.nop.code.service.graph.ResourceGraphPageDto;
import io.nop.dao.api.IDaoProvider;
import io.nop.dao.api.IEntityDao;
import io.nop.autotest.junit.JunitAutoTestCase;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2649 Phase 1 查询面「有界 + 鉴权」契约：
 * (a) limit=0/负数在全部有界出口 fail-fast（F-01，含 findTracePath k/maxHops 与 getTraceImpact maxHops）；
 * (b) getGraphGaps 超过硬上限 fail-fast（F-03 前半）；
 * (c) getTraceImpact 命中节点上限时响应带 truncated 标志（F-03 后半）；
 * (d) getResourceGraphPage 游标推进不丢边界节点剩余出边（F-02）。
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestQuerySurfaceBounded extends JunitAutoTestCase {

    private static final String INDEX_ID = "test-query-surface-bounded";

    @Inject
    NopCodeResourceGraphBizModel bizModel;

    @Inject
    IDaoProvider daoProvider;

    private void ensureIndex() {
        IEntityDao<NopCodeIndex> indexDao = daoProvider.daoFor(NopCodeIndex.class);
        if (indexDao.getEntityById(INDEX_ID) == null) {
            NopCodeIndex index = indexDao.newEntity();
            index.setId(INDEX_ID);
            index.setName(INDEX_ID);
            index.setRootPath("/test");
            index.setLanguage("MIXED");
            index.setStatus("COMPLETED");
            indexDao.saveEntity(index);
        }
    }

    private void insertEdge(String fromPath, String toPath) {
        IEntityDao<NopResourceDependency> dao = daoProvider.daoFor(NopResourceDependency.class);
        NopResourceDependency edge = dao.newEntity();
        edge.setIndexId(INDEX_ID);
        edge.setFromPath(fromPath);
        edge.setToPath(toPath);
        edge.setEdgeType("TEST_REF");
        edge.setDeltaLayer("base");
        edge.setModuleId("m");
        edge.setResolved(true);
        edge.setHeuristic(false);
        edge.setExtractorId("test");
        edge.setVersion(1);
        edge.setCreateTime(new Timestamp(0));
        edge.setUpdateTime(new Timestamp(0));
        dao.saveEntity(edge);
    }

    private boolean trySetIntField(String name, int value) {
        try {
            Field f = NopCodeResourceGraphBizModel.class.getDeclaredField(name);
            f.setAccessible(true);
            f.setInt(bizModel, value);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private int readIntField(String name) {
        try {
            Field f = NopCodeResourceGraphBizModel.class.getDeclaredField(name);
            f.setAccessible(true);
            return f.getInt(bizModel);
        } catch (Exception e) {
            return -1;
        }
    }

    /** (a) F-01：limit<=0 必须显式拒绝（NopException），不得退化为无 LIMIT 全量返回 */
    @Test
    public void testLimitZeroOrNegativeRejectedOnAllBoundedExits() {
        ensureIndex();
        insertEdge("/a", "/b");
        for (Integer bad : new Integer[]{0, -1}) {
            assertThrows(NopException.class, () -> bizModel.getResourceDeps(INDEX_ID, "/a", bad),
                    "getResourceDeps limit=" + bad);
            assertThrows(NopException.class, () -> bizModel.getReverseResourceDeps(INDEX_ID, "/b", bad),
                    "getReverseResourceDeps limit=" + bad);
            assertThrows(NopException.class, () -> bizModel.getDeltaOverrides(INDEX_ID, "/a", bad),
                    "getDeltaOverrides limit=" + bad);
            assertThrows(NopException.class, () -> bizModel.getResourceNodeDetail(INDEX_ID, "/a", bad),
                    "getResourceNodeDetail limit=" + bad);
            assertThrows(NopException.class, () -> bizModel.getDeltaMatrix(INDEX_ID, bad),
                    "getDeltaMatrix limit=" + bad);
            assertThrows(NopException.class, () -> bizModel.getResourceGraphPage(INDEX_ID, "m", null, bad),
                    "getResourceGraphPage limit=" + bad);
            assertThrows(NopException.class, () -> bizModel.findTracePath(INDEX_ID, "/a", "/d", bad, null),
                    "findTracePath k=" + bad);
            assertThrows(NopException.class, () -> bizModel.getTraceImpact(INDEX_ID, "/a", "up", bad),
                    "getTraceImpact maxHops=" + bad);
        }
    }

    /** (b) F-03 前半：getGraphGaps 超过硬上限 fail-fast，不得全量拉取 */
    @Test
    public void testGraphGapsBoundedFailFast() {
        ensureIndex();
        for (int i = 0; i < 3; i++) {
            NopResourceDependency edge = insertGapsRow("/u" + i, "/t" + i, false, false);
            daoProvider.daoFor(NopResourceDependency.class).saveEntity(edge);
        }
        int savedMaxLimit = readIntField("maxLimit");
        trySetIntField("maxLimit", 2);
        try {
            assertThrows(NopException.class, () -> bizModel.getGraphGaps(INDEX_ID),
                    "unresolved count 3 > maxLimit 2 must fail fast, not return everything");
        } finally {
            trySetIntField("maxLimit", savedMaxLimit);
        }
    }

    private NopResourceDependency insertGapsRow(String fromPath, String toPath, boolean resolved, boolean heuristic) {
        IEntityDao<NopResourceDependency> dao = daoProvider.daoFor(NopResourceDependency.class);
        NopResourceDependency edge = dao.newEntity();
        edge.setIndexId(INDEX_ID);
        edge.setFromPath(fromPath);
        edge.setToPath(toPath);
        edge.setEdgeType("TEST_REF");
        edge.setDeltaLayer("base");
        edge.setModuleId("m");
        edge.setResolved(resolved);
        edge.setHeuristic(heuristic);
        edge.setExtractorId("test");
        edge.setVersion(1);
        edge.setCreateTime(new Timestamp(0));
        edge.setUpdateTime(new Timestamp(0));
        return edge;
    }

    /** (c) F-03 后半：getTraceImpact 命中节点上限时响应必须带 truncated 标志（非静默截断） */
    @Test
    @SuppressWarnings("unchecked")
    public void testTraceImpactTruncatedFlag() {
        ensureIndex();
        insertEdge("/a", "/b");
        insertEdge("/b", "/c");
        insertEdge("/c", "/d");
        // 命中上限：maxNodes=2 时 down 方向 impacted=[b,c] 即截断
        trySetIntField("maxImpactNodes", 2);
        Map<String, Object> result = bizModel.getTraceImpact(INDEX_ID, "/a", "down", null);
        assertTrue(result.containsKey("truncated"),
                "getTraceImpact response must carry a truncated flag (silent truncation is forbidden)");
    }

    /** (d) F-02：单节点出边数 > limit 时翻页不得静默丢弃该节点剩余出边，且无重复 */
    @Test
    public void testPageCursorKeepsNodeRemainderEdges() {
        ensureIndex();
        // 节点 /a 有 5 条出边；/b、/c 各 1 条。limit=3 必须跨页取回全部 7 条且不重不漏
        for (int i = 1; i <= 5; i++)
            insertEdge("/a", "/a-t" + i);
        insertEdge("/b", "/b-t1");
        insertEdge("/c", "/c-t1");

        Set<String> collected = new HashSet<>();
        int pages = 0;
        String cursor = null;
        while (pages < 10) {
            ResourceGraphPageDto page = bizModel.getResourceGraphPage(INDEX_ID, "m", cursor, 3);
            for (var node : page.getNodes()) {
                if (node.getOutEdges() != null)
                    for (var e : node.getOutEdges())
                        assertTrue(collected.add(node.getNodeId() + "->" + e.getToPath()),
                                "duplicate edge across pages: " + node.getNodeId() + "->" + e.getToPath());
            }
            pages++;
            cursor = page.getNextCursor();
            if (cursor == null)
                break;
        }
        assertEquals(7, collected.size(),
                "all edges of the boundary node must be returned across pages, got: " + new ArrayList<>(collected));
    }
}
