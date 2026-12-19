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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * WI9 跨层影响分析测试（plan 2618）：
 * (a) down（字段→页面）：meta.xmeta#data 变更传播到 xbiz/view/page；
 * (b) up（页面→字段）：从 page 找依赖源；(c) 包络 fail-fast；(d) 零回退。
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestTraceImpact extends JunitAutoTestCase {

    private static final String INDEX_ID = "test-trace-impact";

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
    public void testTraceImpact() {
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

        String dataField = "file:" + fixtureDir() + "/meta.xmeta#data";
        String pagePath = "file:" + fixtureDir() + "/demo.page.yaml";

        // (a) down：字段变更 → 被影响者链（xbiz/view/page）
        Map<String, Object> down = resourceGraphBizModel.getTraceImpact(
                INDEX_ID, dataField, "down", 8);
        List<Map<String, Object>> impacted = (List<Map<String, Object>>) down.get("impactedNodes");
        assertTrue(impacted != null && !impacted.isEmpty(), "down 应有被影响节点");
        String joined = impacted.stream()
                .map(n -> String.valueOf(n.get("nodeId"))).toList().toString();
        assertTrue(joined.contains("demo.xbiz"), "应传播到 demo.xbiz，实际: " + joined);
        assertTrue(joined.contains("demo.view.xml"), "应传播到 demo.view.xml");
        assertTrue(joined.contains("demo.page.yaml"), "应传播到 demo.page.yaml");

        // (b) up：从 page 反向找依赖源
        Map<String, Object> up = resourceGraphBizModel.getTraceImpact(
                INDEX_ID, pagePath, "up", 8);
        List<Map<String, Object>> sources = (List<Map<String, Object>>) up.get("impactedNodes");
        String srcJoined = sources.stream()
                .map(n -> String.valueOf(n.get("nodeId"))).toList().toString();
        assertTrue(srcJoined.contains("demo.view.xml"), "up 应找到 view 依赖源，实际: " + srcJoined);

        // (c) direction 非法值 fail-fast
        try {
            resourceGraphBizModel.getTraceImpact(INDEX_ID, dataField, "sideways", 8);
            fail("direction 非法值应抛错");
        } catch (io.nop.api.core.exceptions.NopException e) {
            // 预期路径
        }
    }
}
