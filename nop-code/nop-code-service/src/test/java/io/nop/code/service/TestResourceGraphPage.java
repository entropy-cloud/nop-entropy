package io.nop.code.service;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.exceptions.NopException;
import io.nop.code.dao.entity.NopCodeIndex;
import io.nop.code.dao.entity.NopResourceDependency;
import io.nop.code.service.api.IResourceDependencyIndexService;
import io.nop.code.service.graph.NopCodeResourceGraphBizModel;
import io.nop.code.service.graph.ResourceGraphPageDto;
import io.nop.code.service.graph.ResourceGraphNodeDto;
import io.nop.dao.api.IDaoProvider;
import io.nop.dao.api.IEntityDao;
import io.nop.autotest.junit.JunitAutoTestCase;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.sql.Timestamp;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * WI12 分区有界出口测试（plan 2635 Phase 1）：
 * (a) 分区过滤正确 + `(root)` 伪分区可见 null-moduleId 行 + 跨分区入边；
 * (b) 游标推进 + nextCursor 终止；(c) limit 越界 fail-fast；
 * (d) moduleId 缺失 fail-fast（新错误码）；(e) 空分区空页非异常；
 * (f) getResourceGraphModules 列表正确。
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestResourceGraphPage extends JunitAutoTestCase {

    private static final String INDEX_ID = "test-resource-graph-page";

    @Inject
    IResourceDependencyIndexService resourceDependencyIndexService;

    @Inject
    NopCodeResourceGraphBizModel resourceGraphBizModel;

    @Inject
    IDaoProvider daoProvider;

    private String fixtureDir() {
        return Path.of("src/test/resources/resdep-models").toAbsolutePath().normalize().toString();
    }

    private String path(String file) {
        return "file:" + fixtureDir() + "/" + file;
    }

    /** 插入 null-moduleId 行（模拟根路径资源，resolveModuleId 对其返回 null） */
    private void insertRootRow(String toPath) {
        IEntityDao<NopResourceDependency> dao = daoProvider.daoFor(NopResourceDependency.class);
        NopResourceDependency edge = dao.newEntity();
        edge.setIndexId(INDEX_ID);
        edge.setFromPath("/pom.xml");
        edge.setToPath(toPath);
        edge.setEdgeType("MANUAL_TEST");
        edge.setDeltaLayer("base");
        edge.setModuleId(null);
        edge.setResolved(true);
        edge.setHeuristic(false);
        edge.setExtractorId("test");
        edge.setVersion(1);
        edge.setCreateTime(new Timestamp(0));
        edge.setUpdateTime(new Timestamp(0));
        dao.saveEntity(edge);
    }

    @Test
    public void testResourceGraphPage() {
        IEntityDao<NopCodeIndex> indexDao = daoProvider.daoFor(NopCodeIndex.class);
        if (indexDao.getEntityById(INDEX_ID) == null) {
            NopCodeIndex index = new NopCodeIndex();
            index.setId(INDEX_ID);
            index.setName(INDEX_ID);
            index.setRootPath(fixtureDir());
            index.setLanguage("MIXED");
            index.setStatus("COMPLETED");
            indexDao.saveEntity(index);
        }

        resourceDependencyIndexService.indexResourceDependencies(INDEX_ID, fixtureDir());
        // 清可能残留的合成行，保证幂等重跑
        insertRootRow(path("demo.page.yaml"));

        // (f) 分区枚举：fixture 全部在同一个 moduleId 分区下（路径首段）+ 合成 (root)
        List<String> modules = resourceGraphBizModel.getResourceGraphModules(INDEX_ID);
        assertTrue(modules.contains(NopCodeResourceGraphBizModel.ROOT_PARTITION),
                "root 伪分区应出现, modules=" + modules);
        String fixtureModule = modules.stream()
                .filter(m -> !m.equals(NopCodeResourceGraphBizModel.ROOT_PARTITION))
                .findFirst().orElseThrow();

        // (a) 分区过滤：节点归属该分区，出边 provenance 齐全
        ResourceGraphPageDto page = resourceGraphBizModel.getResourceGraphPage(
                INDEX_ID, fixtureModule, null, 100);
        assertFalse(page.getNodes().isEmpty(), "分区页不应为空");
        String pagePath = path("demo.page.yaml");
        ResourceGraphNodeDto pageNode = page.getNodes().stream()
                .filter(n -> n.getNodeId().equals(pagePath)).findFirst().orElse(null);
        assertTrue(pageNode != null, "demo.page.yaml 节点应在分区内");
        assertEquals(fixtureModule, pageNode.getModuleId());
        assertFalse(pageNode.getOutEdges().isEmpty(), "page 节点应有出边");
        assertEquals("INCLUDE", pageNode.getOutEdges().get(0).getEdgeType());
        // (a2) 跨分区入边：null-moduleId 行 → demo.page.yaml 应出现在 inEdges
        assertTrue(pageNode.getInEdges().stream()
                        .anyMatch(e -> e.getFromPath().equals("/pom.xml")),
                "跨分区入边应可见");

        // (a3) (root) 伪分区可见 null-moduleId 行
        ResourceGraphPageDto rootPage = resourceGraphBizModel.getResourceGraphPage(
                INDEX_ID, NopCodeResourceGraphBizModel.ROOT_PARTITION, null, 100);
        assertTrue(rootPage.getNodes().stream()
                        .anyMatch(n -> n.getNodeId().equals("/pom.xml")),
                "(root) 分区应承载 null-moduleId 行");

        // (b) 游标推进：limit=1 逐页走，最终 nextCursor=null 终止且不重复节点
        java.util.Set<String> seen = new java.util.HashSet<>();
        String cursor = null;
        int rounds = 0;
        while (rounds++ < 50) {
            ResourceGraphPageDto p = resourceGraphBizModel.getResourceGraphPage(
                    INDEX_ID, fixtureModule, cursor, 1);
            for (ResourceGraphNodeDto n : p.getNodes()) {
                assertFalse(seen.contains(n.getNodeId()), "游标分页不应重复节点");
                seen.add(n.getNodeId());
            }
            if (p.getNextCursor() == null)
                break;
            cursor = p.getNextCursor();
        }
        assertFalse(seen.isEmpty());

        // (c) limit 越界 fail-fast
        try {
            resourceGraphBizModel.getResourceGraphPage(INDEX_ID, fixtureModule, null, 99_999);
            fail("limit 越界应抛错");
        } catch (NopException e) {
            assertEquals("nop.err.code.query-limit-exceeded", e.getErrorCode());
        }

        // (d) moduleId 缺失 fail-fast（新错误码）
        try {
            resourceGraphBizModel.getResourceGraphPage(INDEX_ID, null, null, 100);
            fail("moduleId 缺失应抛错");
        } catch (NopException e) {
            assertEquals("nop.err.code.module-required", e.getErrorCode());
        }

        // (e) 空分区 → 空页非异常
        ResourceGraphPageDto empty = resourceGraphBizModel.getResourceGraphPage(
                INDEX_ID, "no-such-module", null, 100);
        assertTrue(empty.getNodes().isEmpty());
        assertNull(empty.getNextCursor());
    }
}
