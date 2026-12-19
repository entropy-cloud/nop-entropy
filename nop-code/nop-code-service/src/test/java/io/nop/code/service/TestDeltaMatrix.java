package io.nop.code.service;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.exceptions.NopException;
import io.nop.code.dao.entity.NopCodeIndex;
import io.nop.code.service.api.IResourceDependencyIndexService;
import io.nop.code.service.graph.NopCodeResourceGraphBizModel;
import io.nop.dao.api.IDaoProvider;
import io.nop.dao.api.IEntityDao;
import io.nop.autotest.junit.JunitAutoTestCase;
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
 * WI14 Delta 覆盖矩阵测试（plan 2638 Phase 1）：
 * (a) 聚合与排序正确（_delta L001/L002 夹具：child.xmeta 跨两层、orphan unresolved）；
 * (b) limit 越界 fail-fast；(c) 无 Delta 边的 index 返回空 rows 非异常；(d) total 语义。
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestDeltaMatrix extends JunitAutoTestCase {

    private static final String INDEX_ID = "test-delta-matrix";
    private static final String EMPTY_INDEX_ID = "test-delta-matrix-empty";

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
    private List<Map<String, Object>> overrides(Map<String, Object> row) {
        return (List<Map<String, Object>>) row.get("overrides");
    }

    @Test
    public void testDeltaMatrix() {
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

        Map<String, Object> matrix = resourceGraphBizModel.getDeltaMatrix(INDEX_ID, 100);
        List<Map<String, Object>> rows = (List<Map<String, Object>>) matrix.get("rows");
        assertNotNull(rows);

        // (a) 聚合：child.xmeta 行应含 L001+L002 两层覆盖，layerPriority 升序
        Map<String, Object> childRow = rows.stream()
                .filter(r -> String.valueOf(r.get("basePath")).endsWith("child.xmeta"))
                .findFirst().orElse(null);
        assertTrue(childRow != null, "child.xmeta 应为矩阵行: " + rows);
        List<Map<String, Object>> ovs = overrides(childRow);
        assertEquals(2, ovs.size(), "child.xmeta 应有 L001+L002 两条覆盖");
        assertTrue(((Number) ovs.get(0).get("layerPriority")).intValue()
                <= ((Number) ovs.get(1).get("layerPriority")).intValue(), "层按 layerPriority 升序");

        // (a2) orphan.xmeta 行含 resolved=false 覆盖（诚实信封）
        Map<String, Object> orphanRow = rows.stream()
                .filter(r -> String.valueOf(r.get("basePath")).endsWith("orphan.xmeta"))
                .findFirst().orElse(null);
        assertTrue(orphanRow != null, "orphan.xmeta 应为矩阵行");
        assertTrue(overrides(orphanRow).stream().anyMatch(o -> !Boolean.TRUE.equals(o.get("resolved"))),
                "orphan 覆盖应含 resolved=false");

        // (d) total 与行数：total=覆盖边总数 ≥ 行数
        long total = ((Number) matrix.get("total")).longValue();
        assertTrue(total >= rows.size(), "total 应 ≥ 行数");
        assertTrue(total >= 3, "应至少 3 条 DELTA_OVERRIDE 边（child×2 + orphan）: " + total);

        // 行按 basePath 升序
        String prev = null;
        for (Map<String, Object> r : rows) {
            String p = String.valueOf(r.get("basePath"));
            if (prev != null)
                assertTrue(prev.compareTo(p) <= 0, "行应按 basePath 升序");
            prev = p;
        }

        // (b) limit 越界 fail-fast
        try {
            resourceGraphBizModel.getDeltaMatrix(INDEX_ID, 99_999);
            fail("limit 越界应抛错");
        } catch (NopException e) {
            assertEquals("nop.err.code.query-limit-exceeded", e.getErrorCode());
        }

        // (c) 无 Delta 边的 index → 空 rows 非异常
        if (indexDao.getEntityById(EMPTY_INDEX_ID) == null) {
            NopCodeIndex empty = new NopCodeIndex();
            empty.setId(EMPTY_INDEX_ID);
            empty.setName(EMPTY_INDEX_ID);
            empty.setRootPath(fixtureDir());
            empty.setLanguage("MIXED");
            empty.setStatus("COMPLETED");
            indexDao.saveEntity(empty);
        }
        Map<String, Object> emptyMatrix = resourceGraphBizModel.getDeltaMatrix(EMPTY_INDEX_ID, 100);
        assertTrue(((List<?>) emptyMatrix.get("rows")).isEmpty(), "无索引边应空矩阵");
        assertEquals(0L, ((Number) emptyMatrix.get("total")).longValue());
        assertFalse(resourceGraphBizModel.getDeltaMatrix(INDEX_ID, 100) == null);
    }
}
