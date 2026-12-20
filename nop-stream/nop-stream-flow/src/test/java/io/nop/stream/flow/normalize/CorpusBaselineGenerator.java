package io.nop.stream.flow.normalize;

import io.nop.core.lang.xml.XNode;
import io.nop.core.lang.xml.parse.XNodeParser;
import io.nop.stream.core.model.graph.GraphIR;
import io.nop.stream.flow.normalize.StreamModelNormalizer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;

/**
 * WI3 corpus baseline 再生成器（plan 2591；类 javadoc 见
 * {@link TestStreamCorpusNormalizeBaseline}）。独立 main()——不依赖 nop 平台初始化，
 * 经 javac/java 直跑（classpath = 本模块与 nop-stream-core 的 target/classes +
 * nop 基础 jar），输出覆写
 * {@code stream-corpus-normalize-baseline.properties}；提交前必须人工复核 diff。
 */
public class CorpusBaselineGenerator {
    /**
     * WI9 landed: SQL declaration surfaces no longer normalize directly — they
     * expand via SqlIrExpander first, and their IR is pinned by the sql module's
     * own test (TestSqlIrNormalize, which has the nop-stream-sql compiler on its
     * classpath). The corpus pins them as sql-surface markers instead of digests.
     */
    static final List<String> SQL_SURFACE = List.of(
        "nop-stream/nop-stream-sql/src/test/resources/_vfs/nop/stream/sql/test/sql-entry.stream.xml");
    static final List<String> EXPECTED_INVALID = List.of(
        "nop-stream/nop-stream-flow/src/test/resources/_vfs/nop/stream/test/test-loc-bad-edge.stream.xml",
        "nop-stream/nop-stream-fraud-example/src/test/resources/_vfs/nop/stream/test/fraud-conf-validate-bad-edge.stream.xml");

    public static void main(String[] a) throws Exception {
        Path root = Path.of(".").toAbsolutePath();
        List<Path> files = new ArrayList<>();
        try (var w = Files.walk(root)) {
            w.filter(Files::isRegularFile)
             .filter(p -> p.toString().endsWith(".stream.xml"))
             .filter(p -> p.toString().contains("_vfs"))
             .filter(p -> !p.toString().contains("/target/"))
             .filter(p -> !p.toString().contains("nop-lint"))
             .forEach(files::add);
        }
        files.sort(Path::compareTo);
        TreeMap<String,String> out = new TreeMap<>();
        for (Path f : files) {
            String rel = root.relativize(f).toString();
            String content = Files.readString(f, StandardCharsets.UTF_8);
            if (EXPECTED_INVALID.contains(rel)) { out.put(rel, "invalid-fixture"); continue; }
            if (SQL_SURFACE.contains(rel) || content.contains("<sql") || content.contains("sqlTransform")) {
                out.put(rel, "sql-surface"); continue;
            }
            try {
                XNode node = XNodeParser.instance().parseFromText(null, content);
                GraphIR ir = StreamModelNormalizer.normalize(node);
                String c1 = ir.toCanonicalJson();
                XNode node2 = XNodeParser.instance().parseFromText(null, content);
                GraphIR ir2 = StreamModelNormalizer.normalize(node2);
                if (!c1.equals(ir2.toCanonicalJson()))
                    throw new IllegalStateException("non-deterministic: " + rel);
                byte[] dg = MessageDigest.getInstance("SHA-256").digest(c1.getBytes(StandardCharsets.UTF_8));
                StringBuilder sb = new StringBuilder();
                for (byte b : dg) sb.append(String.format("%02x", b));
                out.put(rel, sb.toString());
            } catch (io.nop.stream.core.exceptions.StreamException e) {
                // plan 2648 (F-flow-04): boundary rejects are typed StreamException now
                if (String.valueOf(e.getMessage()).contains("normalize:"))
                    out.put(rel, "invalid-fixture");
                else throw e;
            }
        }
        Path target = root.resolve("nop-stream/nop-stream-flow/src/test/resources/io/nop/stream/flow/normalize/stream-corpus-normalize-baseline.properties");
        StringBuilder sb = new StringBuilder();
        sb.append("# nop-stream corpus normalize baseline (WI3 / plan 2591)\n");
        sb.append("# digest = SHA-256 of canonical normalize JSON; sql-surface = SQL declaration surfaces pinned by nop-stream-sql TestSqlIrNormalize (expanded via SqlIrExpander); invalid-fixture = deliberate negative DSL fixtures\n");
        out.forEach((k,v) -> sb.append(k).append('=').append(v).append('\n'));
        Files.createDirectories(target.getParent());
        Files.writeString(target, sb.toString(), StandardCharsets.UTF_8);
        System.out.println("entries=" + out.size());
    }
}
