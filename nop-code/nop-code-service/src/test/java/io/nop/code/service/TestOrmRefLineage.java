package io.nop.code.service;

import io.nop.api.core.beans.FilterBeans;
import io.nop.api.core.beans.query.QueryBean;
import io.nop.code.dao.entity.NopCodeIndex;
import io.nop.code.dao.entity.NopResourceDependency;
import io.nop.code.service.api.IResourceDependencyIndexService;
import io.nop.dao.api.IDaoProvider;
import io.nop.dao.api.IEntityDao;
import io.nop.autotest.junit.JunitAutoTestCase;
import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI5 orm-ref 血缘测试（plan 2614）：
 * (a) bizObjName 可解析 → slot 边（toPath=ref.xmeta#propName, resolved=true）；
 * (b) 跨对象 prop schema（meta.xmeta#data）；
 * (c) THIS_OBJ → resolved=false 诚实信封；(d) 纯 source loader 无 ORM_REF 边；
 * (f) F1：变更 ref.xmeta → xbiz slot 边删除并重建。
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestOrmRefLineage extends JunitAutoTestCase {

    private static final String INDEX_ID = "test-orm-ref-lineage";

    @Inject
    IResourceDependencyIndexService resourceDependencyIndexService;

    @Inject
    IDaoProvider daoProvider;

    private String fixtureDir() {
        return Path.of("src/test/resources/resdep-models").toAbsolutePath().normalize().toString();
    }

    private List<NopResourceDependency> ormRefEdges() {
        QueryBean query = new QueryBean();
        query.addFilter(FilterBeans.eq("indexId", INDEX_ID));
        query.addFilter(FilterBeans.eq("edgeType", "ORM_REF"));
        return daoProvider.daoFor(NopResourceDependency.class).findAllByQuery(query);
    }

    @Test
    public void testOrmRefLineage() {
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

        String xbizPath = "file:" + fixtureDir() + "/demo.xbiz";
        resourceDependencyIndexService.indexResourceDependencies(INDEX_ID, fixtureDir());
        List<NopResourceDependency> edges = ormRefEdges();
        String dump = edges.stream()
                .map(e -> e.getFromPath() + " -> " + e.getToPath() + " [resolved=" + e.getResolved()
                        + "/" + e.getExtractorId() + "]")
                .toList().toString();

        // (a) refLoader schema bizObjName="ref" → refObj.xmeta 的 resolved slot 边
        // （slot 的具体 prop 集合受 xdef 解析期 bizObjName 合并行为影响，断言存在性而非具体 prop 名）
        assertTrue(edges.stream().anyMatch(e ->
                e.getFromPath().equals(xbizPath)
                        && e.getToPath().endsWith("/refObj.xmeta#plain")
                        && Boolean.TRUE.equals(e.getResolved())
                        && "orm-ref-v1".equals(e.getExtractorId())),
                "应存在 refObj.xmeta 的 resolved slot 边，实际: " + dump);

        // (b) 跨对象 prop schema（深度 1）：prop data 的 schema bizObjName="meta" → meta.xmeta#data
        assertTrue(edges.stream().anyMatch(e ->
                e.getFromPath().equals(xbizPath)
                        && e.getToPath().endsWith("/meta.xmeta#data")
                        && Boolean.TRUE.equals(e.getResolved())),
                "应存在跨对象 meta.xmeta#data slot 边，实际: " + dump);

        // (c) THIS_OBJ → resolved=false schema 级诚实信封边
        assertTrue(edges.stream().anyMatch(e ->
                e.getFromPath().equals(xbizPath)
                        && Boolean.FALSE.equals(e.getResolved())
                        && "orm-ref-unresolved".equals(e.getExtractorId())),
                "THIS_OBJ 应记 resolved=false 未解析边，实际: " + dump);

        // (d) 纯 source loader（sourceLoader/demoLoader）不产 ORM_REF 边
        assertEquals(0, edges.stream().filter(e ->
                e.getToPath() != null && e.getToPath().contains("sourceLoader")).count(),
                "纯 source loader 无静态字段事实，不产边");

        // (f) F1：变更 ref.xmeta → slot 边删除并重建（fragment 失效匹配）
        String refPath = "file:" + fixtureDir() + "/refObj.xmeta";
        int rebuilt = resourceDependencyIndexService.rebuildEdgesForChangedPaths(INDEX_ID, List.of(refPath));
        assertTrue(rebuilt > 0, "变更 ref.xmeta 应触发 xbiz slot 边重建");
        List<NopResourceDependency> after = ormRefEdges();
        assertTrue(after.stream().anyMatch(e ->
                        e.getFromPath().equals(xbizPath)
                                && e.getToPath().endsWith("/refObj.xmeta#plain")
                                && Boolean.TRUE.equals(e.getResolved())),
                "重建后 slot 边应存在（fragment 失效匹配生效），实际: "
                        + after.stream().map(e -> e.getToPath()).toList());
    }
}
