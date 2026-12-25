package io.nop.code.service;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.code.dao.entity.NopCodeIndex;
import io.nop.code.dao.entity.NopResourceDependency;
import io.nop.code.service.api.IResourceDependencyIndexService;
import io.nop.dao.api.IDaoProvider;
import io.nop.dao.api.IEntityDao;
import io.nop.autotest.junit.JunitAutoTestCase;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

@io.nop.api.core.annotations.autotest.NopTestConfig(localDb = true, initDatabaseSchema = io.nop.api.core.annotations.core.OptionalBoolean.TRUE,
        enableActionAuth = io.nop.api.core.annotations.core.OptionalBoolean.FALSE)
public class TestFingerprintDiag extends JunitAutoTestCase {
    private static final String INDEX_ID = "diag-fp";
    @Inject IResourceDependencyIndexService svc;
    @Inject IDaoProvider daoProvider;

    @Test
    public void testDiag() throws Exception {
        String dir = Path.of("src/test/resources/resdep-models").toAbsolutePath().normalize().toString();
        IEntityDao<NopCodeIndex> idao = daoProvider.daoFor(NopCodeIndex.class);
        if (idao.getEntityById(INDEX_ID) == null) {
            NopCodeIndex ix = new NopCodeIndex();
            ix.setId(INDEX_ID); ix.setName(INDEX_ID); ix.setRootPath(dir);
            ix.setLanguage("MIXED"); ix.setStatus("COMPLETED"); idao.saveEntity(ix);
        }
        svc.indexResourceDependencies(INDEX_ID, dir);
        IEntityDao<NopResourceDependency> dao = daoProvider.daoFor(NopResourceDependency.class);
        List<String> before = dump(dao);
        io.nop.api.core.beans.query.QueryBean del = new io.nop.api.core.beans.query.QueryBean();
        del.addFilter(io.nop.api.core.beans.FilterBeans.eq("indexId", INDEX_ID));
        del.addFilter(io.nop.api.core.beans.FilterBeans.eq("edgeType", "ORM_REF"));
        dao.deleteByQuery(del);
        svc.rebuildEdgesForChangedPaths(INDEX_ID, List.of("file:" + dir + "/demo.xbiz"));
        List<String> after = dump(dao);
        java.util.Collections.sort(before);
        java.util.Collections.sort(after);
        StringBuilder sb = new StringBuilder();
        for (String e : before) if (!after.contains(e)) sb.append("[GONE] ").append(e).append('\n');
        for (String e : after) if (!before.contains(e)) sb.append("[NEW ] ").append(e).append('\n');
        sb.append("[COUNT] before=").append(before.size()).append(" after=").append(after.size()).append('\n');
        java.nio.file.Files.write(java.nio.file.Path.of("target/diag-diff.txt"),
                sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private List<String> dump(IEntityDao<NopResourceDependency> dao) {
        io.nop.api.core.beans.query.QueryBean q = new io.nop.api.core.beans.query.QueryBean();
        q.addFilter(io.nop.api.core.beans.FilterBeans.eq("indexId", INDEX_ID));
        List<String> out = new ArrayList<>();
        for (NopResourceDependency e : dao.findAllByQuery(q))
            out.add(e.getEdgeType() + "|" + e.getFromPath() + "->" + e.getToPath() + "|L=" + e.getDeltaLayer());
        return out;
    }
}
