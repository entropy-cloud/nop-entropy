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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * WI17 内容寻址证据清单测试（plan 2642 Phase 1）：
 * (a) manifestSha256 幂等；(b) 图边变更 → manifestSha256 变化；
 * (c) sources 按 extractorId 分组（含 expr-ref-v1）；(d) 缺 index fail-fast。
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestEvidenceManifest extends JunitAutoTestCase {

    private static final String INDEX_ID = "test-evidence-manifest";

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
    public void testEvidenceManifest() {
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

        // (a) 幂等
        Map<String, Object> m1 = resourceGraphBizModel.getEvidenceManifest(INDEX_ID);
        Map<String, Object> m2 = resourceGraphBizModel.getEvidenceManifest(INDEX_ID);
        assertEquals(m1.get("manifestSha256"), m2.get("manifestSha256"), "同图 manifest 幂等");
        assertNotNull(m1.get("graphFingerprint"));

        // (c) sources 按 extractorId 分组（夹具含 resource-dep-index-v1/orm-ref-v1/expr-ref-v1 等）
        List<Map<String, Object>> sources = (List<Map<String, Object>>) m1.get("sources");
        assertTrue(sources.size() >= 2, "应含多个提取器源: " + sources);
        boolean hasExpr = sources.stream().anyMatch(x -> "expr-ref-v1".equals(x.get("extractorId")));
        assertTrue(hasExpr, "expr-ref-v1 源应在列（WI18 heuristic 边 resolved=true）: " + sources);

        // (b) 边变更 → manifestSha256 变化（删 ORM_REF 边不重建）
        IEntityDao<io.nop.code.dao.entity.NopResourceDependency> dao =
                daoProvider.daoFor(io.nop.code.dao.entity.NopResourceDependency.class);
        io.nop.api.core.beans.query.QueryBean del = new io.nop.api.core.beans.query.QueryBean();
        del.addFilter(io.nop.api.core.beans.FilterBeans.eq("indexId", INDEX_ID));
        del.addFilter(io.nop.api.core.beans.FilterBeans.eq("edgeType", "ORM_REF"));
        dao.deleteByQuery(del);
        Map<String, Object> m3 = resourceGraphBizModel.getEvidenceManifest(INDEX_ID);
        assertNotEquals(m1.get("manifestSha256"), m3.get("manifestSha256"), "边集变更锚应变化");

        // (d) 缺 index fail-fast
        try {
            resourceGraphBizModel.getEvidenceManifest("no-such-index");
            fail("缺 index 应抛错");
        } catch (NopException e) {
            assertEquals("nop.err.code.index-not-found", e.getErrorCode());
        }
    }
}
