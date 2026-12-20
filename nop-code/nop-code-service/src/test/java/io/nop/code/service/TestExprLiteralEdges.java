package io.nop.code.service;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.code.dao.entity.NopCodeIndex;
import io.nop.code.dao.entity.NopResourceDependency;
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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * WI18 表达式字面量启发式边测试（plan 2640 Phase 1）：
 * (a) heuristic=true 落库（EXPR_REF，heuristic 列如实记录）；
 * (b) 目标存在性语义（夹具引用 demo.xbiz/demo.orm.xml 均存在 → resolved）；
 * (c) 无引用文件零 EXPR_REF 边；(d) getGraphGaps heuristicCount 联动；
 * (e) 既有提取器 heuristic=false 不变。
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestExprLiteralEdges extends JunitAutoTestCase {

    private static final String INDEX_ID = "test-expr-literal";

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

    @Test
    public void testExprLiteralEdges() {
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

        IEntityDao<NopResourceDependency> dao = daoProvider.daoFor(NopResourceDependency.class);
        io.nop.api.core.beans.query.QueryBean q = new io.nop.api.core.beans.query.QueryBean();
        q.addFilter(io.nop.api.core.beans.FilterBeans.eq("indexId", INDEX_ID));
        q.addFilter(io.nop.api.core.beans.FilterBeans.eq("edgeType", "EXPR_REF"));
        List<NopResourceDependency> exprEdges = dao.findAllByQuery(q);

        // (a) heuristic=true 落库 + (b) 目标存在性 → resolved
        assertTrue(exprEdges.size() >= 2, "expr-demo.view.xml 应产 >=2 条 EXPR_REF 边: " + exprEdges.size());
        for (NopResourceDependency e : exprEdges) {
            assertTrue(e.getHeuristic(), "EXPR_REF 边必须 heuristic=true（诚实信封近似标记）: " + e.getToPath());
            assertEquals("expr-ref-v1", e.getExtractorId());
            assertEquals(Boolean.TRUE, e.getResolved(), "夹具引用目标均存在应 resolved");
            assertTrue(e.getToPath().equals(path("demo.xbiz")) || e.getToPath().equals(path("demo.orm.xml")),
                    "目标应解析到夹具路径: " + e.getToPath());
        }

        // (c) 无引用文件（demo.xbiz 自身无 @:/biz:/__ 字面量）零 EXPR_REF 出边
        io.nop.api.core.beans.query.QueryBean q2 = new io.nop.api.core.beans.query.QueryBean();
        q2.addFilter(io.nop.api.core.beans.FilterBeans.eq("indexId", INDEX_ID));
        q2.addFilter(io.nop.api.core.beans.FilterBeans.eq("edgeType", "EXPR_REF"));
        q2.addFilter(io.nop.api.core.beans.FilterBeans.eq("fromPath", path("demo.xbiz")));
        assertTrue(dao.findAllByQuery(q2).isEmpty(), "无引用文件不应产 EXPR_REF 边");

        // (d) getGraphGaps heuristicCount 联动
        Map<String, Object> gaps = resourceGraphBizModel.getGraphGaps(INDEX_ID);
        @SuppressWarnings("unchecked")
        Map<String, Object> summary = (Map<String, Object>) gaps.get("summary");
        assertTrue(((Number) summary.get("heuristicCount")).intValue() >= exprEdges.size(),
                "heuristicCount 应含 EXPR_REF 边: " + summary);

        // (e) 既有提取器 heuristic=false 不变（INCLUDE 边全部 heuristic=false）
        io.nop.api.core.beans.query.QueryBean q3 = new io.nop.api.core.beans.query.QueryBean();
        q3.addFilter(io.nop.api.core.beans.FilterBeans.eq("indexId", INDEX_ID));
        q3.addFilter(io.nop.api.core.beans.FilterBeans.eq("edgeType", "INCLUDE"));
        for (NopResourceDependency e : dao.findAllByQuery(q3)) {
            assertTrue(!e.getHeuristic(), "INCLUDE 边不应被标记 heuristic");
        }

        // 参数越界守卫沿用既有错误码（fail-fast 惯例抽测：limit 越界）
        try {
            resourceGraphBizModel.getDeltaMatrix(INDEX_ID, 99_999);
            fail("limit 越界应抛错");
        } catch (io.nop.api.core.exceptions.NopException ex) {
            assertEquals("nop.err.code.query-limit-exceeded", ex.getErrorCode());
        }
    }
}
