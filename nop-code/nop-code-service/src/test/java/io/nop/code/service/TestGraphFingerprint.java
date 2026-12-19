package io.nop.code.service;

import io.nop.api.core.beans.FilterBeans;
import io.nop.api.core.beans.query.QueryBean;
import io.nop.code.dao.entity.NopCodeIndex;
import io.nop.code.service.api.IResourceDependencyIndexService;
import io.nop.code.service.api.ICodeIndexService;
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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * WI10 图指纹测试（plan 2619）：
 * (a) 两次索引 fingerprint 稳定；(b) 边变更 → fingerprint 变化；
 * (c) extractors 聚合；(d) getGraphFingerprint 结构 + index 不存在 fail-fast。
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestGraphFingerprint extends JunitAutoTestCase {

    private static final String INDEX_ID = "test-graph-fingerprint";

    @Inject
    IResourceDependencyIndexService resourceDependencyIndexService;

    @Inject
    NopCodeResourceGraphBizModel resourceGraphBizModel;

    @Inject
    IDaoProvider daoProvider;

    @Inject
    ICodeIndexService codeIndexService;

    private String fixtureDir() {
        return Path.of("src/test/resources/resdep-models").toAbsolutePath().normalize().toString();
    }

    @SuppressWarnings("unchecked")
    @Test
    public void testGraphFingerprint() {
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

        // 第一次索引
        resourceDependencyIndexService.indexResourceDependencies(INDEX_ID, fixtureDir());
        NopCodeIndex index = dao.getEntityById(INDEX_ID);
        assertNotNull(index.getGraphFingerprint(), "首次索引应产出指纹");
        assertNotNull(index.getGraphExtractors(), "首次索引应产出提取器聚合");

        // (a) 两次索引 fingerprint 稳定
        resourceDependencyIndexService.indexResourceDependencies(INDEX_ID, fixtureDir());
        NopCodeIndex index2 = dao.getEntityById(INDEX_ID);
        assertEquals(index.getGraphFingerprint(), index2.getGraphFingerprint(),
                "无变更二次索引 fingerprint 应稳定");

        // (c) extractors 聚合含已知提取器
        String extractors = index2.getGraphExtractors();
        assertTrue(extractors.contains("resource-dep-index-v1"), "应含 resource-dep-index-v1，实际: " + extractors);
        assertTrue(extractors.contains("orm-ref-v1"), "应含 orm-ref-v1");

        // (b) 边变更 → fingerprint 变化（清空边表模拟漂移）
        QueryBean delQuery = new QueryBean();
        delQuery.addFilter(FilterBeans.eq("indexId", INDEX_ID));
        delQuery.addFilter(FilterBeans.eq("edgeType", "ORM_REF"));
        daoProvider.daoFor(io.nop.code.dao.entity.NopResourceDependency.class).deleteByQuery(delQuery);
        resourceDependencyIndexService.rebuildEdgesForChangedPaths(INDEX_ID,
                List.of("file:" + fixtureDir() + "/demo.xbiz"));
        NopCodeIndex index3 = dao.getEntityById(INDEX_ID);
        // 内容回到一致状态时 fingerprint 应仍稳定（delete+rebuild 恢复原边集）
        assertEquals(index.getGraphFingerprint(), index3.getGraphFingerprint(),
                "delete+rebuild 恢复原边集后 fingerprint 应一致（内容决定论）");

        // 强制变化：删除 ORM_REF 边且不重建 → 指纹变化
        daoProvider.daoFor(io.nop.code.dao.entity.NopResourceDependency.class)
                .deleteByQuery(delQuery);
        io.nop.code.service.graph.ResourceGraphBuilder builder =
                new io.nop.code.service.graph.ResourceGraphBuilder(daoProvider);
        io.nop.code.service.graph.ResourceGraphBuilder.GraphWithFingerprint gwf =
                builder.buildWithFingerprint(INDEX_ID);
        assertNotEquals(index.getGraphFingerprint(), gwf.fingerprint,
                "边集变更后 fingerprint 应变化");
        assertFalse(gwf.extractors.contains("orm-ref-v1"),
                "ORM_REF 边删除后 extractors 不应含 orm-ref-v1");

        // (d) getGraphFingerprint 结构 + fail-fast
        Map<String, Object> fp = resourceGraphBizModel.getGraphFingerprint(INDEX_ID);
        assertEquals(index.getGraphFingerprint(), fp.get("fingerprint"), "getGraphFingerprint 应回读落库值");
        try {
            resourceGraphBizModel.getGraphFingerprint("no-such-index");
            fail("index 不存在应抛错");
        } catch (io.nop.api.core.exceptions.NopException e) {
            assertEquals("nop.err.code.index-not-found", e.getErrorCode());
        }

        // (e) CLI-facing read-only accessors: same persisted facts, null for a missing index
        assertEquals(index.getRootPath(), codeIndexService.getIndexRootPath(INDEX_ID),
                "getIndexRootPath 应回读落库值");
        assertEquals(index.getGraphFingerprint(), codeIndexService.getGraphFingerprint(INDEX_ID),
                "getGraphFingerprint 应回读落库值");
        assertNull(codeIndexService.getIndexRootPath("no-such-index"));
        assertNull(codeIndexService.getGraphFingerprint("no-such-index"));
    }
}
