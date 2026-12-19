package io.nop.code.service;

import io.nop.api.core.beans.FilterBeans;
import io.nop.api.core.beans.query.QueryBean;
import io.nop.code.dao.entity.NopCodeIndex;
import io.nop.code.service.api.IResourceDependencyIndexService;
import io.nop.code.service.graph.NopCodeResourceGraphBizModel;
import io.nop.code.service.graph.TracePathDto;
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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * WI8 端到端测试（plan 2617 Phase 2）：
 * (a) 全链 page→view→xbiz→meta.xmeta#data 可发现；
 * (b) 每跳 provenance 字段；(c) k 上限与排序；(d) 不可达 → 空列表；
 * (e) 参数越界 fail-fast。
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestTracePathQuery extends JunitAutoTestCase {

    private static final String INDEX_ID = "test-trace-path";

    @Inject
    IResourceDependencyIndexService resourceDependencyIndexService;

    @Inject
    NopCodeResourceGraphBizModel resourceGraphBizModel;

    @Inject
    IDaoProvider daoProvider;

    private String fixtureDir() {
        return Path.of("src/test/resources/resdep-models").toAbsolutePath().normalize().toString();
    }

    @Test
    public void testFindTracePath() {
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

        String pagePath = "file:" + fixtureDir() + "/demo.page.yaml";
        String targetPath = "file:" + fixtureDir() + "/meta.xmeta#data";

        // (a) 端到端全链
        List<TracePathDto> paths = resourceGraphBizModel.findTracePath(
                INDEX_ID, pagePath, targetPath, 3, 8);
        assertFalse(paths.isEmpty(), "page→…→meta.xmeta#data 全链应可发现");
        TracePathDto first = paths.get(0);
        assertTrue(first.getNodeIds().get(0).equals(pagePath), "起点应为 page");
        assertTrue(first.getNodeIds().get(first.getNodeIds().size() - 1).equals(targetPath),
                "终点应为 meta.xmeta#data，实际: " + first.getNodeIds());

        // (b) 每跳 provenance
        Map<String, Object> lastHop = first.getHops().get(first.getHops().size() - 1);
        assertEquals("ORM_REF", lastHop.get("edgeType"), "末跳应为 ORM_REF");
        assertEquals("base", lastHop.get("deltaLayer"));
        assertEquals(Boolean.TRUE, lastHop.get("resolved"));
        Map<String, Object> includeHop = first.getHops().get(0);
        assertEquals("INCLUDE", includeHop.get("edgeType"));

        // (c) k 排序（只有一条链时 k=1 仍工作）
        List<TracePathDto> single = resourceGraphBizModel.findTracePath(
                INDEX_ID, pagePath, targetPath, 1, 8);
        assertEquals(1, single.size());

        // (d) 不可达 → 空列表
        List<TracePathDto> unreachable = resourceGraphBizModel.findTracePath(
                INDEX_ID, targetPath, pagePath, 3, 8);
        assertTrue(unreachable.isEmpty(), "反向不可达应返回空列表");

        // (e) 参数越界 fail-fast
        try {
            resourceGraphBizModel.findTracePath(INDEX_ID, pagePath, targetPath, 999, 8);
            fail("k 越界应抛错");
        } catch (io.nop.api.core.exceptions.NopException e) {
            assertEquals("nop.err.code.query-limit-exceeded", e.getErrorCode());
        }
    }
}
