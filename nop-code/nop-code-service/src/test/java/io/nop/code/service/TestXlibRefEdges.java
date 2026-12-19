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

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI7 xlib 引用边测试（plan 2616）：
 * (a) view→demo.xlib INCLUDE（xpl:lib 属性引用，XNode 路径）；
 * (b) demo.xlib→impl_demo.xpl 链边（c:include 文本路径，.xpl 目标镜像真实形态）；
 * (c) 不存在目标 → resolved=false。
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestXlibRefEdges extends JunitAutoTestCase {

    private static final String INDEX_ID = "test-xlib-ref-edges";

    @Inject
    IResourceDependencyIndexService resourceDependencyIndexService;

    @Inject
    IDaoProvider daoProvider;

    private String fixtureDir() {
        return Path.of("src/test/resources/resdep-models").toAbsolutePath().normalize().toString();
    }

    @Test
    public void testXlibRefEdges() {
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
        QueryBean query = new QueryBean();
        query.addFilter(FilterBeans.eq("indexId", INDEX_ID));
        query.addFilter(FilterBeans.eq("edgeType", "INCLUDE"));
        List<NopResourceDependency> includes = daoProvider.daoFor(NopResourceDependency.class)
                .findAllByQuery(query);
        String dump = includes.stream()
                .map(e -> e.getFromPath() + " -> " + e.getToPath() + " [resolved=" + e.getResolved() + "]")
                .toList().toString();
        String xlibPath = "file:" + fixtureDir() + "/demo.xlib";
        String incPath = "file:" + fixtureDir() + "/impl_demo.xpl";
        String viewPath = "file:" + fixtureDir() + "/demo.view.xml";

        // (a) view→demo.xlib（xpl:lib 属性引用；目标指向平台 web.xlib 不在夹具集 → 另有平台 xlib 被索引时才 resolved）
        assertTrue(includes.stream().anyMatch(e ->
                e.getFromPath().equals(viewPath)
                        && e.getToPath().equals("file:" + fixtureDir() + "/demo.xlib")
                        && Boolean.TRUE.equals(e.getResolved())
                        && "xlib-ref-v1".equals(e.getExtractorId())),
                "应存在 view→本地 demo.xlib INCLUDE 边（相对 xpl:lib），实际: " + dump);

        // (b) demo.xlib→impl_demo.xpl（c:include 文本路径，.xpl 目标）
        assertTrue(includes.stream().anyMatch(e ->
                e.getFromPath().equals(xlibPath)
                        && e.getToPath().equals(incPath)
                        && Boolean.TRUE.equals(e.getResolved())
                        && "xlib-ref-v1".equals(e.getExtractorId())),
                "应存在 demo.xlib→impl_demo.xpl 链边，实际: " + dump);

        // (c) 不存在目标 → resolved=false（诚实信封）
        assertTrue(includes.stream().anyMatch(e ->
                e.getFromPath().equals(viewPath)
                        && e.getToPath().equals("/nop/web/xlib/noSuchLib.xlib")
                        && Boolean.FALSE.equals(e.getResolved())),
                "不存在的平台路径 → resolved=false 信封，实际: " + dump);
    }
}
