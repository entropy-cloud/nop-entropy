package io.nop.code.service.impl;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.autotest.junit.JunitAutoTestCase;
import io.nop.code.api.dto.UnresolvedRefListDTO;
import io.nop.code.dao.entity.NopCodeUnresolvedRef;
import io.nop.code.dao.entity.NopCodeUsage;
import io.nop.code.service.api.ICodeIndexService;
import io.nop.dao.api.IEntityDao;
import io.nop.dao.api.IDaoProvider;
import io.nop.orm.IOrmTemplate;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.nio.file.Paths;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 未解析引用生命周期：RESOLVED 补边 / 超限 DROPPED / 查询与回填标注。
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestUnresolvedRefLifecycle extends JunitAutoTestCase {

    @Inject
    ICodeIndexService codeIndexService;

    @Inject
    IOrmTemplate ormTemplate;

    @Inject
    IDaoProvider daoProvider;

    private static final String TEST_PROJECT_PATH =
            Paths.get("src/test/resources/test-project/src/main/java").toString();

    private void index(String indexId) {
        codeIndexService.indexDirectory(indexId, TEST_PROJECT_PATH, "**/*.java");
    }

    private void setMaxRetry(CodeIndexService impl, int retry) {
        try {
            Field f = CodeIndexService.class.getDeclaredField("unresolvedMaxRetry");
            f.setAccessible(true);
            f.setInt(impl, retry);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private CodeIndexService impl() {
        return (CodeIndexService) codeIndexService;
    }

    private NopCodeUnresolvedRef insertRef(String indexId, String fileId, String fromSymbolId,
                                           String name, String kind, String candidatesJson, int attemptCount) {
        IEntityDao<NopCodeUnresolvedRef> dao = daoProvider.daoFor(NopCodeUnresolvedRef.class);
        NopCodeUnresolvedRef ref = (NopCodeUnresolvedRef) ormTemplate.newEntity(NopCodeUnresolvedRef.class.getName());
        ref.setId("test-ref-" + name + "-" + System.nanoTime());
        ref.setIndexId(indexId);
        ref.setFileId(fileId);
        ref.setFromSymbolId(fromSymbolId);
        ref.setReferenceName(name);
        ref.setReferenceKind(kind);
        ref.setLine(1);
        ref.setColumn(1);
        ref.setCandidates(candidatesJson);
        ref.setStatus("PENDING");
        ref.setAttemptCount(attemptCount);
        dao.saveOrUpdateEntity(ref);
        return ref;
    }

    private String anyFileId(String indexId) {
        IEntityDao<io.nop.code.dao.entity.NopCodeFile> dao = daoProvider.daoFor(io.nop.code.dao.entity.NopCodeFile.class);
        io.nop.code.dao.entity.NopCodeFile file = dao.findAllByQuery(
                        new io.nop.api.core.beans.query.QueryBean().addFilter(
                                io.nop.api.core.beans.FilterBeans.eq("indexId", indexId)).limit(1))
                .get(0);
        return file.getId();
    }

    private String anySymbolId(String indexId) {
        IEntityDao<io.nop.code.dao.entity.NopCodeSymbol> dao = daoProvider.daoFor(io.nop.code.dao.entity.NopCodeSymbol.class);
        io.nop.code.dao.entity.NopCodeSymbol sym = dao.findAllByQuery(
                        new io.nop.api.core.beans.query.QueryBean().addFilter(
                                io.nop.api.core.beans.FilterBeans.eq("indexId", indexId)).limit(1))
                .get(0);
        return sym.getId();
    }

    /**
     * A qualified name owned by exactly one symbol. qualifiedName is explicitly not unique
     * (overloaded constructors share Type.Type), so picking any symbol made this test depend
     * on row order; with deterministic symbol ids that latent flake became visible.
     */
    private String anySymbolQn(String indexId) {
        IEntityDao<io.nop.code.dao.entity.NopCodeSymbol> dao = daoProvider.daoFor(io.nop.code.dao.entity.NopCodeSymbol.class);
        java.util.Map<String, Integer> counts = new java.util.LinkedHashMap<>();
        for (io.nop.code.dao.entity.NopCodeSymbol sym : dao.findAllByQuery(
                new io.nop.api.core.beans.query.QueryBean().addFilter(
                        io.nop.api.core.beans.FilterBeans.eq("indexId", indexId)).limit(10000))) {
            counts.merge(String.valueOf(sym.getQualifiedName()), 1, Integer::sum);
        }
        return counts.entrySet().stream().filter((entry) -> entry.getValue() == 1).map(java.util.Map.Entry::getKey)
                .findFirst().orElseThrow(() -> new IllegalStateException("no unique qualified name in " + indexId));
    }

    @Test
    void uniqueCandidateResolvesAndBackfillsUsageEdge() {
        String indexId = "u-ref-1";
        index(indexId);
        CodeIndexService impl = impl();
        String fileId = anyFileId(indexId);
        String fromSymbolId = anySymbolId(indexId);
        String targetQn = anySymbolQn(indexId);

        NopCodeUnresolvedRef ref = insertRef(indexId, fileId, fromSymbolId, "TestName", "REFERENCES",
                "[\"" + targetQn.replace("\"", "\\\"") + "\"]", 0);

        ormTemplate.runInSession(session -> {
            impl.resolveUnresolvedRefs(indexId, session);
            return null;
        });

        IEntityDao<NopCodeUnresolvedRef> dao = daoProvider.daoFor(NopCodeUnresolvedRef.class);
        NopCodeUnresolvedRef after = dao.getEntityById(ref.getId());
        assertNotNull(after);
        assertEquals("RESOLVED", after.getStatus());
        assertNotNull(after.getResolvedTargetId());

        // 补建的 usage 边存在（kind=REFERENCES，source=fromSymbolId）
        IEntityDao<NopCodeUsage> usageDao = daoProvider.daoFor(NopCodeUsage.class);
        long usageRows = usageDao.findAllByQuery(
                        new io.nop.api.core.beans.query.QueryBean().addFilter(
                                io.nop.api.core.beans.FilterBeans.and(
                                        io.nop.api.core.beans.FilterBeans.eq("indexId", indexId),
                                        io.nop.api.core.beans.FilterBeans.eq("kind", "REFERENCES"))))
                .size();
        org.junit.jupiter.api.Assertions.assertTrue(usageRows >= 1, "resolved ref must backfill a usage edge");
    }

    @Test
    void ambiguousCandidateRetriesThenDrops() {
        String indexId = "u-ref-2";
        index(indexId);
        CodeIndexService impl = impl();
        setMaxRetry(impl, 2);
        String fileId = anyFileId(indexId);
        String fromSymbolId = anySymbolId(indexId);

        NopCodeUnresolvedRef ref = insertRef(indexId, fileId, fromSymbolId, "Ghost", "REFERENCES",
                "[\"no.such.A\", \"no.such.B\"]", 0);

        // 第 1 轮：候选全 miss → attemptCount=1，仍 PENDING
        ormTemplate.runInSession(session -> {
            impl.resolveUnresolvedRefs(indexId, session);
            return null;
        });
        IEntityDao<NopCodeUnresolvedRef> dao = daoProvider.daoFor(NopCodeUnresolvedRef.class);
        assertEquals(1, dao.getEntityById(ref.getId()).getAttemptCount());
        assertEquals("PENDING", dao.getEntityById(ref.getId()).getStatus());

        // 第 2 轮：超限 → DROPPED
        ormTemplate.runInSession(session -> {
            impl.resolveUnresolvedRefs(indexId, session);
            return null;
        });
        assertEquals("DROPPED", dao.getEntityById(ref.getId()).getStatus());
    }

    @Test
    void queryReportsPopulatedFlag() {
        String indexId = "u-ref-3";
        index(indexId);
        UnresolvedRefListDTO out = codeIndexService.getUnresolvedRefs(indexId, null, 50);
        assertNotNull(out);
        assertEquals(indexId, out.getIndexId());
        org.junit.jupiter.api.Assertions.assertTrue(out.isRefTablePopulated() || out.getRefs().isEmpty());
    }
}
