package io.nop.code.service;

import io.nop.api.core.beans.FilterBeans;
import io.nop.api.core.beans.query.QueryBean;
import io.nop.code.core.model.CodeSymbolKind;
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
 * WI6 view/page 语义边测试（plan 2615）：
 * (a) biz-ref 完整形式 → demo.xbiz#method resolved=true；(b) 斜杠形式经根 bizObjName 补全；
 * (c) flow 父子链边；(d) page→view include 边；(e) XDSL_VIEW/FLUX_PAGE 符号落库；
 * (f) xbiz 尚未落库的对象（bizObjName="demo" 命中 demo.xbiz）零回退。
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestFluxViewEdges extends JunitAutoTestCase {

    private static final String INDEX_ID = "test-flux-view-edges";

    @Inject
    IResourceDependencyIndexService resourceDependencyIndexService;

    @Inject
    IDaoProvider daoProvider;

    private String fixtureDir() {
        return Path.of("src/test/resources/resdep-models").toAbsolutePath().normalize().toString();
    }

    private List<NopResourceDependency> edgesOfType(String type) {
        QueryBean query = new QueryBean();
        query.addFilter(FilterBeans.eq("indexId", INDEX_ID));
        query.addFilter(FilterBeans.eq("edgeType", type));
        return daoProvider.daoFor(NopResourceDependency.class).findAllByQuery(query);
    }

    @Test
    public void testFluxViewEdges() {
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
        String xbizPath = "file:" + fixtureDir() + "/demo.xbiz";
        String viewPath = "file:" + fixtureDir() + "/demo.view.xml";
        String pagePath = "file:" + fixtureDir() + "/demo.page.yaml";

        // (a) biz-ref 完整形式
        List<NopResourceDependency> bizRefs = edgesOfType("BIZ_REF");
        String dump = bizRefs.stream()
                .map(e -> e.getFromPath() + " -> " + e.getToPath() + " [resolved=" + e.getResolved() + "]")
                .toList().toString();
        assertTrue(bizRefs.stream().anyMatch(e ->
                        e.getFromPath().equals(viewPath)
                                && e.getToPath().equals(xbizPath + "#demoQuery")
                                && Boolean.TRUE.equals(e.getResolved())),
                "应存在 demo.view.xml→demo.xbiz#demoQuery biz-ref 边，实际: " + dump);
        assertTrue(bizRefs.stream().anyMatch(e ->
                e.getFromPath().equals(viewPath)
                        && e.getToPath().equals(xbizPath + "#demoAction")
                        && Boolean.TRUE.equals(e.getResolved())), dump);

        // (b) 斜杠形式经根 bizObjName 补全（save→demo__save）
        assertTrue(bizRefs.stream().anyMatch(e ->
                e.getFromPath().equals(viewPath)
                        && e.getToPath().equals(xbizPath + "#save")
                        && Boolean.TRUE.equals(e.getResolved())), dump);

        // (c) flow 父子链
        List<NopResourceDependency> flows = edgesOfType("FLOW");
        assertTrue(flows.stream().anyMatch(e ->
                e.getFromPath().equals(viewPath)
                        && e.getToPath().equals("confirmDelete#then#doDelete")),
                "应存在 confirmDelete→doDelete flow 边（id 命名优先），实际: "
                        + flows.stream().map(e -> e.getToPath()).toList());

        // (d) page→view include 边
        List<NopResourceDependency> includes = edgesOfType("INCLUDE");
        assertTrue(includes.stream().anyMatch(e ->
                e.getFromPath().equals(pagePath)
                        && e.getToPath().equals(viewPath)
                        && Boolean.TRUE.equals(e.getResolved())),
                "应存在 page→view include 边，实际: "
                        + includes.stream().map(e -> e.getToPath()).toList());

        // (e) 不可解析引用 → resolved=false 信封（toPath=bizObjName，extractorId 标记 unresolved）
        assertTrue(bizRefs.stream().anyMatch(e ->
                e.getFromPath().equals(viewPath)
                        && e.getToPath().equals("noSuchObj")
                        && Boolean.FALSE.equals(e.getResolved())
                        && e.getExtractorId().endsWith("-unresolved")),
                "无 xbiz 的 bizObj 应记 resolved=false 信封边，实际: " + dump);

        // (e2) 符号落库：XDSL_VIEW + FLUX_PAGE
        QueryBean sq = new QueryBean();
        sq.addFilter(FilterBeans.eq("indexId", INDEX_ID));
        sq.addFilter(FilterBeans.eq("language", "MODEL"));
        List<io.nop.code.dao.entity.NopCodeSymbol> symbols =
                daoProvider.daoFor(io.nop.code.dao.entity.NopCodeSymbol.class).findAllByQuery(sq);
        assertTrue(symbols.stream().anyMatch(s ->
                CodeSymbolKind.XDSL_VIEW.name().equals(s.getKind())
                        && s.getFilePath().endsWith("demo.view.xml")), "应存在 XDSL_VIEW 符号");
        assertTrue(symbols.stream().anyMatch(s ->
                CodeSymbolKind.FLUX_PAGE.name().equals(s.getKind())
                        && s.getFilePath().endsWith("demo.page.yaml")), "应存在 FLUX_PAGE 符号");
    }
}
