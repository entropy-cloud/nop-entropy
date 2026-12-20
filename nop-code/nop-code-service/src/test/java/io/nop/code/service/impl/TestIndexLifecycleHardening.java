package io.nop.code.service.impl;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.beans.query.QueryBean;
import io.nop.api.core.beans.FilterBeans;
import io.nop.code.dao.entity.NopCodeDataFlow;
import io.nop.code.dao.entity.NopCodeIndex;
import io.nop.code.dao.entity.NopCodeSymbol;
import io.nop.code.dao.entity.NopCodeUnresolvedRef;
import io.nop.code.dao.entity.NopResourceDependency;
import io.nop.code.service.api.ICodeIndexService;
import io.nop.code.service.api.IResourceDependencyIndexService;
import io.nop.autotest.junit.JunitAutoTestCase;
import io.nop.dao.api.IDaoProvider;
import io.nop.dao.api.IEntityDao;
import io.nop.dao.txn.ITransactionTemplate;
import io.nop.orm.IOrmTemplate;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2649 Phase 2 索引生命周期与并发：
 * (a) deleteIndex 补清 NopCodeUnresolvedRef / NopCodeDataFlow（F-07，跨代残留）；
 * (b) resolveUnresolvedRefs 批量候选解析（F-06 N+1 消除，查询次数断言）；
 * (c) indexResourceDependencies 单事务原子性：构建失败旧边保留（F-10）；
 * (d) 增量重建 layerPriority 与全量一致（F-11）。
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestIndexLifecycleHardening extends JunitAutoTestCase {

    @Inject
    ICodeIndexService codeIndexService;

    @Inject
    IResourceDependencyIndexService resourceDependencyIndexService;

    @Inject
    IDaoProvider daoProvider;

    @Inject
    IOrmTemplate ormTemplate;

    @Inject
    ITransactionTemplate transactionTemplate;

    private String fixtureDir() {
        return Path.of("src/test/resources/resdep-models").toAbsolutePath().normalize().toString();
    }

    private void ensureIndex(String indexId) {
        IEntityDao<NopCodeIndex> indexDao = daoProvider.daoFor(NopCodeIndex.class);
        if (indexDao.getEntityById(indexId) == null) {
            NopCodeIndex index = indexDao.newEntity();
            index.setId(indexId);
            index.setName(indexId);
            index.setRootPath("/test");
            index.setLanguage("MIXED");
            index.setStatus("COMPLETED");
            indexDao.saveEntity(index);
        }
    }

    private <T extends io.nop.dao.api.IDaoEntity> long count(Class<T> entityClass, String indexId) {
        QueryBean q = new QueryBean();
        q.addFilter(FilterBeans.eq("indexId", indexId));
        return daoProvider.daoFor(entityClass).countByQuery(q);
    }

    // ===== (a) F-07 =====

    @Test
    public void testDeleteIndexCleansUnresolvedRefsAndDataFlows() {
        String indexId = "test-del-cleanup";
        ensureIndex(indexId);
        IEntityDao<NopCodeUnresolvedRef> refDao = daoProvider.daoFor(NopCodeUnresolvedRef.class);
        NopCodeUnresolvedRef ref = refDao.newEntity();
        ref.setId("del-cleanup-ref-1");
        ref.setIndexId(indexId);
        ref.setFileId("file-1");
        ref.setReferenceName("Foo");
        ref.setReferenceKind("REFERENCES");
        ref.setLine(1);
        ref.setColumn(1);
        ref.setStatus("PENDING");
        ref.setAttemptCount(0);
        refDao.saveEntity(ref);

        IEntityDao<NopCodeDataFlow> flowDao = daoProvider.daoFor(NopCodeDataFlow.class);
        NopCodeDataFlow flow = flowDao.newEntity();
        flow.setId("del-cleanup-flow-1");
        flow.setIndexId(indexId);
        flow.setFileId("file-1");
        flow.setEnclosingSymbolId("sym-1");
        flow.setVarName("x");
        flow.setDefSiteKind("LOCAL");
        flow.setDefSymbolId("sym-1");
        flow.setDefLine(1);
        flow.setDefColumn(1);
        flow.setUseSymbolId("sym-2");
        flow.setUseLine(2);
        flow.setUseColumn(1);
        flow.setFlowKind("DEF_USE");
        flowDao.saveEntity(flow);

        assertEquals(1L, count(NopCodeUnresolvedRef.class, indexId));
        assertEquals(1L, count(NopCodeDataFlow.class, indexId));

        codeIndexService.deleteIndex(indexId);

        assertEquals(0L, count(NopCodeUnresolvedRef.class, indexId),
                "deleteIndex must clean NopCodeUnresolvedRef rows (no cross-generation residue)");
        assertEquals(0L, count(NopCodeDataFlow.class, indexId),
                "deleteIndex must clean NopCodeDataFlow rows (no cross-generation residue)");
    }

    // ===== (b) F-06 =====

    /** IDaoProvider 计数包装：统计 resolveUnresolvedRefs 期间发出的 DAO 查询次数 */
    static class CountingDaoProvider implements IDaoProvider {
        final IDaoProvider delegate;
        final AtomicInteger queries = new AtomicInteger();

        CountingDaoProvider(IDaoProvider delegate) {
            this.delegate = delegate;
        }

        @Override
        public <T extends io.nop.dao.api.IDaoEntity> IEntityDao<T> dao(String entityName) {
            IEntityDao<T> real = delegate.dao(entityName);
            Class<?> iface = IEntityDao.class;
            return (IEntityDao<T>) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{iface},
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                            if (method.getDeclaringClass() != Object.class)
                                queries.incrementAndGet();
                            return method.invoke(real, args);
                        }
                    });
        }

        @Override
        public java.util.Set<String> getEntityNames() {
            return delegate.getEntityNames();
        }

        @Override
        public String normalizeEntityName(String entityName) {
            return delegate.normalizeEntityName(entityName);
        }

        @Override
        public boolean hasDao(String entityName) {
            return delegate.hasDao(entityName);
        }

        @Override
        public <T extends io.nop.dao.api.IDaoEntity> IEntityDao<T> daoForTable(String tableName) {
            return delegate.daoForTable(tableName);
        }
    }

    @Test
    public void testResolveUnresolvedRefsIsBatched() {
        String indexId = "test-resolve-batch";
        ensureIndex(indexId);

        IEntityDao<NopCodeSymbol> symDao = daoProvider.daoFor(NopCodeSymbol.class);
        for (int i = 1; i <= 3; i++) {
            NopCodeSymbol sym = symDao.newEntity();
            sym.setId("sym-" + i);
            sym.setIndexId(indexId);
            sym.setName("C" + i);
            sym.setQualifiedName("p.C" + i);
            sym.setKind("CLASS");
            sym.setLanguage("java");
            sym.setFilePath("/C" + i + ".java");
            sym.setFileId("/C" + i + ".java");
            symDao.saveEntity(sym);
        }

        IEntityDao<NopCodeUnresolvedRef> refDao = daoProvider.daoFor(NopCodeUnresolvedRef.class);
        for (int i = 1; i <= 4; i++) {
            NopCodeUnresolvedRef ref = refDao.newEntity();
            ref.setId("ref-" + i);
            ref.setIndexId(indexId);
            ref.setFileId("file-" + i);
            ref.setFromSymbolId("sym-1");
            ref.setReferenceName("C" + i);
            ref.setReferenceKind("REFERENCES");
            ref.setLine(i);
            ref.setColumn(1);
            ref.setCandidates("[\"p.C1\",\"p.C2\",\"p.C3\"]");
            ref.setStatus("PENDING");
            ref.setAttemptCount(0);
            refDao.saveEntity(ref);
        }

        // 4 refs × 3 candidates：旧实现逐条逐候选 SELECT（>10 次查询）；批量实现 O(分块数)
        CodeIndexService svc = newBatchingService();
        CountingDaoProvider counting = new CountingDaoProvider(daoProvider);
        svc.daoProvider = counting;

        ormTemplate.runInSession(session -> {
            svc.resolveUnresolvedRefs(indexId, session);
            return null;
        });

        int totalQueries = counting.queries.get();
        assertTrue(totalQueries <= 6,
                "candidate resolution must be batched: expected <=6 dao calls for 4 refs x 3 candidates, got "
                        + totalQueries);

        // 语义保持：唯一命中的 ref 解析为 RESOLVED（每 ref 候选 3 个全部存在 → 多命中不解析）
        List<NopCodeUnresolvedRef> after = daoProvider.daoFor(NopCodeUnresolvedRef.class)
                .findAllByQuery(new QueryBean().addFilter(FilterBeans.eq("indexId", indexId)));
        for (NopCodeUnresolvedRef r : after) {
            assertTrue(r.getAttemptCount() != null && r.getAttemptCount() >= 1,
                    "attempt count must be bumped");
        }
    }

    private CodeIndexService newBatchingService() {
        LanguageAdapterRegistryForTest registry = new LanguageAdapterRegistryForTest();
        CodeIndexService svc = new CodeIndexService(registry.registry, registry.analyzer);
        svc.daoProvider = daoProvider;
        svc.ormTemplate = ormTemplate;
        svc.transactionTemplate = transactionTemplate;
        return svc;
    }

    /** 仅借用 CodeIndexService 构造所需的 registry/analyzer 组合 */
    static class LanguageAdapterRegistryForTest {
        final io.nop.code.core.adapter.LanguageAdapterRegistry registry =
                new io.nop.code.core.adapter.LanguageAdapterRegistry();
        final io.nop.code.core.analyzer.ProjectAnalyzer analyzer =
                new io.nop.code.core.analyzer.ProjectAnalyzer(registry);
    }

    // ===== (c) F-10 =====

    @Test
    public void testIndexResourceDependenciesAtomicRollback() {
        String indexId = "test-atomic-rebuild";
        ensureIndex(indexId);

        // 既有完整边集（模拟上一代索引产物）
        IEntityDao<NopResourceDependency> dao = daoProvider.daoFor(NopResourceDependency.class);
        for (int i = 1; i <= 2; i++) {
            NopResourceDependency edge = dao.newEntity();
            edge.setIndexId(indexId);
            edge.setFromPath("/old/a" + i);
            edge.setToPath("/old/b" + i);
            edge.setEdgeType("LOADER_REF");
            edge.setDeltaLayer("base");
            edge.setModuleId("old");
            edge.setResolved(true);
            edge.setHeuristic(false);
            edge.setExtractorId("test");
            edge.setVersion(1);
            edge.setCreateTime(new Timestamp(0));
            edge.setUpdateTime(new Timestamp(0));
            dao.saveEntity(edge);
        }

        // 令边数超限 fail-fast（fixture 产生多条边），全量索引必须失败且旧边保留
        ResourceDependencyIndexService depSvc = (ResourceDependencyIndexService) resourceDependencyIndexService;
        int savedMaxEdges = depSvc.maxEdges;
        depSvc.maxEdges = 1;
        try {
            assertThrows(Exception.class,
                    () -> resourceDependencyIndexService.indexResourceDependencies(indexId, "file:" + fixtureDir()),
                    "edge-count overflow must fail fast");
        } finally {
            depSvc.maxEdges = savedMaxEdges;
        }

        assertEquals(2L, count(NopResourceDependency.class, indexId),
                "failed rebuild must roll back the pre-delete: old edge set must be preserved");
    }

    // ===== (d) F-11 =====

    @Test
    public void testLayerPriorityConsistentBetweenFullAndIncremental() {
        String indexId = "test-layer-priority";
        ensureIndex(indexId);

        resourceDependencyIndexService.indexResourceDependencies(indexId, "file:" + fixtureDir());
        int fullBasePriority = distinctPriorities("base");
        int fullL1Priority = distinctPriorities("L001");
        assertTrue(fullBasePriority > fullL1Priority,
                "base priority must be greater than any delta layer after full build: base="
                        + fullBasePriority + " L001=" + fullL1Priority);

        // 增量只触碰一个 base 文件：重收集行的 layerPriority 必须与全量一致
        resourceDependencyIndexService.rebuildEdgesForChangedPaths(indexId,
                Arrays.asList("file:" + fixtureDir() + "/base.xmeta"));

        int incrementalBasePriority = distinctPriorities("base");
        assertEquals(fullBasePriority, incrementalBasePriority,
                "incremental rebuild must not derive layerPriority from the changed subset");
        int incrementalL1Priority = distinctPriorities("L001");
        assertEquals(fullL1Priority, incrementalL1Priority,
                "untouched delta rows must keep their full-build priority");
    }

    private int distinctPriorities(String layer) {
        QueryBean q = new QueryBean();
        q.addFilter(FilterBeans.and(
                FilterBeans.eq("indexId", "test-layer-priority"),
                FilterBeans.eq("deltaLayer", layer)));
        List<NopResourceDependency> rows = daoProvider.daoFor(NopResourceDependency.class).findAllByQuery(q);
        assertTrue(!rows.isEmpty(), "no rows for layer " + layer);
        int p = rows.get(0).getLayerPriority();
        for (NopResourceDependency r : rows)
            assertEquals(p, r.getLayerPriority(), "priority must be uniform within layer " + layer);
        return p;
    }
}
