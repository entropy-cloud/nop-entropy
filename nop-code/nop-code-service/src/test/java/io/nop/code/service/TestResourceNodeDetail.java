package io.nop.code.service;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.exceptions.NopException;
import io.nop.code.dao.entity.NopCodeIndex;
import io.nop.code.service.api.IResourceDependencyIndexService;
import io.nop.code.service.graph.NopCodeResourceGraphBizModel;
import io.nop.code.service.graph.ResourceNodeDetailDto;
import io.nop.autotest.junit.JunitAutoTestCase;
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
 * WI13 节点全息卡数据面测试（plan 2637 Phase 1）：
 * (a) 相邻边正/反正确 + limit 越界 fail-fast；(b) path 缺失 fail-fast；
 * (c) xmeta 节点返回 FIELD 符号子树；(d) 无符号资源返回空 symbols 非异常。
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestResourceNodeDetail extends JunitAutoTestCase {

    private static final String INDEX_ID = "test-node-detail";

    @Inject
    IResourceDependencyIndexService resourceDependencyIndexService;

    @Inject
    NopCodeResourceGraphBizModel resourceGraphBizModel;

    @Inject
    io.nop.dao.api.IDaoProvider daoProvider;

    private String fixtureDir() {
        return Path.of("src/test/resources/resdep-models").toAbsolutePath().normalize().toString();
    }

    private static void metaAssertFalse(boolean cond, String msg) {
        org.junit.jupiter.api.Assertions.assertFalse(cond, msg);
    }

    private String path(String file) {
        return "file:" + fixtureDir() + "/" + file;
    }

    @Test
    public void testResourceNodeDetail() {
        io.nop.dao.api.IEntityDao<NopCodeIndex> indexDao =
                daoProvider.daoFor(NopCodeIndex.class);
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

        String viewPath = path("demo.view.xml");

        // (a) 相邻边：view 有来自 page 的 INCLUDE 入边（WI6 include 边）与指向 xbiz 的出边
        ResourceNodeDetailDto detail = resourceGraphBizModel.getResourceNodeDetail(
                INDEX_ID, viewPath, 100);
        assertEquals(viewPath, detail.getPath());
        assertFalse(detail.getInEdges().isEmpty(), "view 应有入边");
        assertFalse(detail.getOutEdges().isEmpty(), "view 应有出边（biz-ref）");
        assertTrue(detail.getInEdges().stream().anyMatch(e -> e.getFromPath().equals(path("demo.page.yaml"))));

        // (a2) limit 越界 fail-fast
        try {
            resourceGraphBizModel.getResourceNodeDetail(INDEX_ID, viewPath, 99_999);
            fail("limit 越界应抛错");
        } catch (NopException e) {
            assertEquals("nop.err.code.query-limit-exceeded", e.getErrorCode());
        }

        // (b) path 缺失 fail-fast
        try {
            resourceGraphBizModel.getResourceNodeDetail(INDEX_ID, null, 100);
            fail("path 缺失应抛错");
        } catch (NopException e) {
            assertEquals("nop.err.code.invalid-path", e.getErrorCode());
        }

        // (c) xmeta 节点返回 FIELD 符号子树（WI4 适配器落库）
        ResourceNodeDetailDto metaDetail = resourceGraphBizModel.getResourceNodeDetail(
                INDEX_ID, path("meta.xmeta"), 100);
        assertFalse(metaDetail.getSymbols().isEmpty(), "meta.xmeta 应有模型符号");
        assertTrue(metaDetail.getSymbols().stream()
                        .anyMatch(s -> String.valueOf(s.get("kind")).contains("XDSL_META")),
                "应含 XDSL_META 根符号");
        assertTrue(metaDetail.getSymbols().stream()
                        .anyMatch(s -> String.valueOf(s.get("kind")).equals("FIELD")),
                "应含 FIELD 子符号: " + metaDetail.getSymbols());

        // (d) 非 xmeta 资源：page.yaml 有 WI6 FLUX_PAGE 页面级符号（无 FIELD 子符号，全息卡字段区为空态）
        ResourceNodeDetailDto pageDetail = resourceGraphBizModel.getResourceNodeDetail(
                INDEX_ID, path("demo.page.yaml"), 100);
        List<Map<String, Object>> syms = pageDetail.getSymbols();
        assertTrue(syms != null, "symbols 列表不应为 null");
        assertTrue(syms.stream().noneMatch(s -> String.valueOf(s.get("kind")).contains("FIELD")),
                "page.yaml 不应产 FIELD 符号: " + syms);
        metaAssertFalse(syms.isEmpty(), "page.yaml 应有 FLUX_PAGE 页面级符号: " + syms);
    }
}
