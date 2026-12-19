package io.nop.code.service;

import io.nop.api.core.beans.FilterBeans;
import io.nop.api.core.beans.query.QueryBean;
import io.nop.code.dao.entity.NopCodeIndex;
import io.nop.code.service.api.IResourceDependencyIndexService;
import io.nop.code.service.graph.NopCodeResourceGraphBizModel;
import io.nop.dao.api.IDaoProvider;
import io.nop.dao.api.IEntityDao;
import io.nop.autotest.junit.JunitAutoTestCase;
import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * WI11 诚实信封查询测试（plan 2620）：
 * (a) 夹具索引后 gaps 包含 load-failure self-edge / noSuchObj 信封边；
 * (b) provenComplete 固定 false；(c) index 不存在 fail-fast。
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestGraphGaps extends JunitAutoTestCase {

    private static final String INDEX_ID = "test-graph-gaps";

    @Inject
    IResourceDependencyIndexService resourceDependencyIndexService;

    @Inject
    NopCodeResourceGraphBizModel resourceGraphBizModel;

    @Inject
    IDaoProvider daoProvider;

    private String fixtureDir() {
        return Path.of("src/test/resources/resdep-models").toAbsolutePath().normalize().toString();
    }

    @SuppressWarnings("unchecked")
    @Test
    public void testGraphGaps() {
        IEntityDao<NopCodeIndex> dao = daoProvider.daoFor(NopCodeIndex.class);
        if (dao.getEntityById(INDEX_ID) == null) {
            NopCodeIndex index = new NopCodeIndex();
            index.setId(INDEX_ID);
            index.setName(INDEX_ID);
            index.setRootPath(fixtureDir());
            index.setLanguage("MIXED");
            index.setStatus("COMPLETED");
            dao.saveEntity(index);
        }

        resourceDependencyIndexService.indexResourceDependencies(INDEX_ID, fixtureDir());

        Map<String, Object> gaps = resourceGraphBizModel.getGraphGaps(INDEX_ID);

        // (a) 信封边存在
        List<Map<String, Object>> unresolved = (List<Map<String, Object>>) gaps.get("unresolvedEdges");
        assertNotNull(unresolved, "unresolvedEdges 不应为 null");
        assertTrue(unresolved.stream().anyMatch(e ->
                String.valueOf(e.get("extractorId")).equals("load-failure")),
                "应含 load-failure self-edge，实际: " + unresolved);
        assertTrue(unresolved.stream().anyMatch(e ->
                String.valueOf(e.get("extractorId")).endsWith("-unresolved")),
                "应含 unresolvable 引用信封边");

        // heuristicEdges 可为空列表（夹具无 heuristic 边）
        List<Map<String, Object>> heuristic = (List<Map<String, Object>>) gaps.get("heuristicEdges");
        assertNotNull(heuristic, "heuristicEdges 不应为 null");

        // (b) provenComplete 固定 false
        Map<String, Object> summary = (Map<String, Object>) gaps.get("summary");
        assertEquals(Boolean.FALSE, summary.get("provenComplete"),
                "provenComplete 必须固定 false（诚实信封，不宣称完整）");
        assertTrue(((Number) summary.get("unresolvedCount")).intValue() > 0);

        // (c) index 不存在 fail-fast
        try {
            resourceGraphBizModel.getGraphGaps("no-such-index");
            fail("index 不存在应抛错");
        } catch (io.nop.api.core.exceptions.NopException e) {
            assertEquals("nop.err.code.index-not-found", e.getErrorCode());
        }
    }
}
