package io.nop.code.service;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.exceptions.NopException;
import io.nop.code.api.dto.ExportOptions;
import io.nop.code.api.dto.ExportResultDTO;
import io.nop.code.dao.entity.NopCodeInheritance;
import io.nop.code.dao.entity.NopCodeIndex;
import io.nop.code.dao.entity.NopCodeSymbol;
import io.nop.code.service.graph.ICodeIndexExporter;
import io.nop.code.service.impl.graph.CodeIndexExporter;
import io.nop.autotest.junit.JunitAutoTestCase;
import io.nop.dao.api.IDaoProvider;
import io.nop.dao.api.IEntityDao;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2649 Phase 2 导出面：
 * (a) CodeIndexExporter 单例可变实例字段消除——并发导出结果与串行基线一致（F-08）；
 * (b) 单 JSON 大小上限按 UTF-8 字节而非 UTF-16 字符数（F-09）。
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestCodeIndexExportConcurrencyAndSize extends JunitAutoTestCase {

    private static final String IDX_A = "test-export-conc-a";
    private static final String IDX_B = "test-export-conc-b";
    private static final String IDX_BYTES = "test-export-bytes";

    @Inject
    ICodeIndexExporter exporter;

    @Inject
    IDaoProvider daoProvider;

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

    private void insertSymbol(String indexId, String id, String qn, String doc) {
        IEntityDao<NopCodeSymbol> dao = daoProvider.daoFor(NopCodeSymbol.class);
        NopCodeSymbol sym = dao.newEntity();
        sym.setId(id);
        sym.setIndexId(indexId);
        sym.setName("N-" + id);
        sym.setQualifiedName(qn);
        sym.setKind("CLASS");
        sym.setLanguage("java");
        sym.setFilePath("/" + id + ".java");
        sym.setFileId("/" + id + ".java");
        if (doc != null)
            sym.setDocumentation(doc);
        dao.saveEntity(sym);
    }

    private void insertInheritance(String indexId, String id, String subTypeId, String superTypeId) {
        IEntityDao<NopCodeInheritance> dao = daoProvider.daoFor(NopCodeInheritance.class);
        NopCodeInheritance row = dao.newEntity();
        row.setId(id);
        row.setIndexId(indexId);
        row.setSubTypeId(subTypeId);
        row.setSuperTypeId(superTypeId);
        row.setRelationType("EXTENDS");
        row.setProvenance("test");
        dao.saveEntity(row);
    }

    private ExportOptions collections(String... names) {
        ExportOptions options = new ExportOptions();
        options.setSplit(false);
        options.setDebug(false);
        options.setCollections(List.of(names));
        return options;
    }

    /** (a) F-08：并发导出必须与串行基线逐字节一致（单例 Bean 的可变实例字段已消除） */
    @Test
    public void testConcurrentExportMatchesSerialBaseline() throws Exception {
        ensureIndex(IDX_A);
        ensureIndex(IDX_B);
        // 两个 indexId 的 symbolQn 不同：并发错乱会产出 null / 串号 qualifiedName
        insertSymbol(IDX_A, "a-sub", "a.Sub", null);
        insertSymbol(IDX_A, "a-sup", "a.Sup", null);
        insertInheritance(IDX_A, "a-ih", "a-sub", "a-sup");
        insertSymbol(IDX_B, "b-sub", "b.Sub", null);
        insertSymbol(IDX_B, "b-sup", "b.Sup", null);
        insertInheritance(IDX_B, "b-ih", "b-sub", "b-sup");

        Map<String, String> baseline = new ConcurrentHashMap<>();
        for (String idx : new String[]{IDX_A, IDX_B}) {
            ExportResultDTO r = exporter.exportIndex(idx, collections("inheritances"));
            baseline.put(idx, r.getSingleJson());
        }
        assertTrue(baseline.get(IDX_A).contains("a.Sup"), "serial baseline must join superType qn");
        assertTrue(baseline.get(IDX_B).contains("b.Sup"), "serial baseline must join superType qn");

        int threads = 8;
        int rounds = 20;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicBoolean mismatch = new AtomicBoolean(false);
        for (int t = 0; t < threads; t++) {
            final int ti = t;
            pool.submit(() -> {
                try {
                    start.await();
                    for (int i = 0; i < rounds; i++) {
                        // 偶数轮导出 inheritances（需 qn map），奇数轮导出 calls（旧实现会把 map 重置为空）
                        String idx = ((ti + i) % 2 == 0) ? IDX_A : IDX_B;
                        boolean inheritances = (i % 2 == 0);
                        ExportResultDTO r = exporter.exportIndex(idx,
                                collections(inheritances ? "inheritances" : "calls"));
                        if (inheritances) {
                            String expected = baseline.get(idx);
                            if (!expected.equals(r.getSingleJson())) {
                                mismatch.set(true);
                                return;
                            }
                        }
                    }
                } catch (Exception e) {
                    mismatch.set(true);
                }
            });
        }
        start.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(120, TimeUnit.SECONDS), "concurrent export timed out");
        assertTrue(!mismatch.get(),
                "concurrent export must be isolated per call: result diverged from serial baseline");
    }

    /** (b) F-09：大小上限按 UTF-8 字节计——多字节内容字符数未超限但字节数超限必须拒绝 */
    @Test
    public void testSingleJsonSizeLimitIsByteBased() {
        ensureIndex(IDX_BYTES);
        // 100 个 CJK 字符 = 100 UTF-16 chars = 300 UTF-8 bytes（JsonTool 不转义非 ASCII）
        insertSymbol(IDX_BYTES, "bytes-sym", "p.Bytes", "中".repeat(100));

        // 先以无限制阈值导出，测得本次载荷的精确 chars/bytes，再把上限钉在 chars 上：
        // 旧实现（按 chars 计）chars==limit 不抛（红）；字节实现 bytes>chars 必抛（绿）
        CodeIndexExporter impl = (CodeIndexExporter) exporter;
        long saved;
        try {
            java.lang.reflect.Field f = CodeIndexExporter.class.getDeclaredField("singleJsonMaxBytes");
            f.setAccessible(true);
            saved = f.getLong(impl);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        try {
            impl.setSingleJsonMaxBytes(Long.MAX_VALUE);
            String json = exporter.exportIndex(IDX_BYTES, collections("symbols")).getSingleJson();
            int chars = json.length();
            int bytes = json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            assertTrue(bytes > chars,
                    "fixture must contain multibyte content: chars=" + chars + " bytes=" + bytes);
            impl.setSingleJsonMaxBytes(chars);
            assertThrows(NopException.class,
                    () -> exporter.exportIndex(IDX_BYTES, collections("symbols")),
                    "byte length " + bytes + " must exceed a limit of " + chars + " (char-count check is wrong)");
        } finally {
            impl.setSingleJsonMaxBytes(saved);
        }
    }
}
