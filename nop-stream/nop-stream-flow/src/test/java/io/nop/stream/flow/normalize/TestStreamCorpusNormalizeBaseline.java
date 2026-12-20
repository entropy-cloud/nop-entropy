package io.nop.stream.flow.normalize;

import io.nop.core.lang.xml.XNode;
import io.nop.core.lang.xml.parse.XNodeParser;
import io.nop.core.resource.IResource;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.stream.core.model.graph.GraphIR;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.FileVisitResult;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI3 corpus baseline（roadmap WI3 门：既有 .stream.xml 全部可 normalize 并快照入库）。
 *
 * <p>清单 = 计划 2591 定义的 grep 判据（2026-11-25 实测 50 个）：
 * {@code find . -name '*.stream.xml' -path '*_vfs*'}，排除 target 目录与 nop-lint 夹具。
 * 每个文件的 canonical normalize 结果以 SHA-256 摘要钉在
 * {@code stream-corpus-normalize-baseline.properties}（入库基线——这是 WI6 双跑差分的"先钉"半边）。
 *
 * <p>漂移语义：
 * <ul>
 *   <li>清单内文件被删除/改名 → 红（受钉面缩水）。</li>
 *   <li>清单内文件语义变化 → 摘要漂移 → 红（必须显式评估后重新生成基线并留档说明）。</li>
 *   <li>新增文件 → 不红（additive；由后续 WI 评估是否纳钉）。</li>
 * </ul>
 *
 * <p>基线再生成：运行同包 {@code CorpusBaselineGenerator} 的 main()（独立 JVM，
 * 与金样生成同一方法），复核 diff 后提交——本测试永不静默重钉。
 *
 * <p>WI9 已落地：含 {@code <sql>}/{@code <sqlTransform>} 的声明面经 SqlIrExpander
 * 展开后入 IR——其 IR 钉在 sql 模块自己的测试（TestSqlIrNormalize，拥有编译器
 * classpath）；本基线登记 {@code sql-surface} 标记（无摘要，编译器不在本模块）。
 */
class TestStreamCorpusNormalizeBaseline {

    /** SQL 声明面文件：IR 由 sql 模块 TestSqlIrNormalize 钉（本基线仅记标记）。 */
    private static final List<String> SQL_SURFACE = List.of(
            "nop-stream/nop-stream-sql/src/test/resources/_vfs/nop/stream/sql/test/sql-entry.stream.xml");

    /**
     * 负例夹具：故意构造非法图（conf-validate 反例）。normalize 对其 fail-fast 是
     * 正确行为；基线登记 expected-invalid，将来若某文件转为合法图则摘要漂移自然暴露。
     */
    private static final List<String> EXPECTED_INVALID = List.of(
            "nop-stream/nop-stream-flow/src/test/resources/_vfs/nop/stream/test/test-loc-bad-edge.stream.xml",
            "nop-stream/nop-stream-fraud-example/src/test/resources/_vfs/nop/stream/test/fraud-conf-validate-bad-edge.stream.xml");

    @BeforeAll
    static void initCore() {
        io.nop.core.initialize.CoreInitialization.initializeTo(
                io.nop.core.CoreConstants.INITIALIZER_PRIORITY_IOC - 1);
    }

    private Path repoRoot() {
        Path cwd = Path.of("").toAbsolutePath();
        Path p = cwd;
        while (p != null) {
            if (Files.exists(p.resolve("nop-stream").resolve("pom.xml")))
                return p;
            p = p.getParent();
        }
        throw new IllegalStateException("repo root not found from " + cwd);
    }

    private List<Path> listCorpus(Path root) throws Exception {
        List<Path> out = new ArrayList<>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                String name = dir.getFileName().toString();
                return name.equals("target") || name.equals("node_modules") || name.equals(".git")
                        || name.contains("nop-lint") ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (attrs.isRegularFile() && file.getFileName().toString().endsWith(".stream.xml")
                        && file.toString().contains("_vfs"))
                    out.add(file);
                return FileVisitResult.CONTINUE;
            }
        });
        out.sort(Path::compareTo);
        return out;
    }

    private String rel(Path root, Path p) {
        return root.relativize(p).toString().replace('\\', '/');
    }

    /** normalize 一个文件 → canonical JSON 的 SHA-256 摘要；sql 面返回 "pending-wi9"。 */
    private String normalizeDigest(Path file) throws Exception {
        String xml = Files.readString(file, StandardCharsets.UTF_8);
        XNode node = XNodeParser.instance().parseFromText(null, xml);
        try {
            GraphIR ir = StreamModelNormalizer.normalize(node);
            String canonical = ir.toCanonicalJson();
            // determinism: normalize twice — identical
            GraphIR again = StreamModelNormalizer.normalize(
                    XNodeParser.instance().parseFromText(null, xml));
            assertEquals(canonical, again.toCanonicalJson(),
                    "normalize must be deterministic for " + file);
            return sha256(canonical);
        } catch (io.nop.stream.core.exceptions.StreamException e) {
            // plan 2648 (F-flow-04): boundary rejects are typed StreamException now
            if (e.getMessage() != null && e.getMessage().contains("WI9"))
                return "pending-wi9";
            if (e.getMessage() != null && e.getMessage().contains("normalize:"))
                return "invalid-fixture";
            throw e;
        }
    }

    private static String sha256(String s) throws Exception {
        byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(s.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (byte b : digest)
            sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private Path baselineFile(Path root) {
        return root.resolve("nop-stream/nop-stream-flow/src/test/resources/"
                + "io/nop/stream/flow/normalize/stream-corpus-normalize-baseline.properties");
    }

    @Test
    void corpusNormalizeBaseline() throws Exception {
        Path root = repoRoot();
        Path baselineFile = baselineFile(root);

        List<Path> corpus = listCorpus(root);
        Map<String, String> actual = new TreeMap<>();
        for (Path f : corpus) {
            String rel = rel(root, f);
            boolean declaredSql = false;
            String content = Files.readString(f, StandardCharsets.UTF_8);
            declaredSql = content.contains("<sql") || content.contains("sqlTransform");
            if (EXPECTED_INVALID.contains(rel))
                actual.put(rel, "invalid-fixture");
            else if (SQL_SURFACE.contains(rel) || declaredSql)
                actual.put(rel, "sql-surface");
            else
                actual.put(rel, normalizeDigest(f));
        }

        assertTrue(Files.exists(baselineFile), "baseline file missing: " + baselineFile);
        Properties baseline = new Properties();
        try (var in = Files.newInputStream(baselineFile)) {
            baseline.load(in);
        }

        // 1. 清单内文件不得缺失（受钉面缩水即红）
        for (String declared : baseline.stringPropertyNames())
            assertTrue(actual.containsKey(declared),
                    "pinned corpus file missing from the tree: " + declared);
        // 2. 摘要必须一致（语义漂移即红）
        List<String> drifts = new ArrayList<>();
        for (String declared : baseline.stringPropertyNames()) {
            String now = actual.get(declared);
            if (now == null)
                continue; // already reported missing
            if (!baseline.getProperty(declared).equals(now))
                drifts.add(declared + ":\n  baseline=" + baseline.getProperty(declared)
                        + "\n  current =" + now);
        }
        assertEquals(List.of(), drifts,
                "normalize digests drifted from the committed baseline — if the DSL change "
                        + "is intentional, regenerate the baseline (CorpusBaselineGenerator), "
                        + "review, and record why in the daily log");
        // 3. SQL declaration surfaces stay marked sql-surface (their expanded IR is
        // pinned by the sql module's TestSqlIrNormalize, which owns the compiler)
        for (String surface : SQL_SURFACE) {
            assertEquals("sql-surface", actual.get(surface),
                    "SQL surface must stay marked sql-surface (no digest without the "
                            + "compiler provider): " + surface);
        }
    }


}
