package io.nop.code.lang.java;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.nop.code.core.analyzer.ICodeFileAnalyzer;
import io.nop.code.core.model.CodeFileAnalysisResult;
import io.nop.code.core.model.CodeMethodCall;
import io.nop.code.lang.java.analyzer.JavaFileAnalyzer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 项目源码根注册后的跨类方法调用解析（历史缺陷的回归面）：
 * ReflectionTypeSolver 看不到被索引项目自身的类型，跨类调用的 calleeQualifiedName
 * 整层缺失（只剩同类隐式调用兜底），调用边因此无法链接。源码根（JavaParserTypeSolver）
 * 注册后必须能解析出全限定名。
 */
class TestJavaCrossClassCallResolution {

    private static final String CALLEE = """
            package pkg.b;
            public class Callee {
                public String foo() { return "x"; }
            }
            """;

    private static final String CALLER = """
            package pkg.a;
            import pkg.b.Callee;
            public class Caller {
                public String run() { return new Callee().foo(); }
            }
            """;

    private static void writeProject(Path dir) throws Exception {
        Files.createDirectories(dir.resolve("pkg/a"));
        Files.createDirectories(dir.resolve("pkg/b"));
        Files.writeString(dir.resolve("pkg/b/Callee.java"), CALLEE);
        Files.writeString(dir.resolve("pkg/a/Caller.java"), CALLER);
    }

    private static CodeMethodCall fooCall(CodeFileAnalysisResult result) {
        return result.getCalls().stream()
                .filter(c -> "foo".equals(c.getMethodName()))
                .findFirst().orElseThrow(() -> new AssertionError(
                        "foo 调用未被记录: " + result.getCalls()));
    }

    @Test
    void crossClassCallResolvesQualifiedNameWithSourceRoot(@TempDir Path dir) throws Exception {
        writeProject(dir);

        JavaFileAnalyzer analyzer = new JavaFileAnalyzer();
        assertEquals(0, analyzer.sourceRootCount());
        analyzer.addSourceRoot(dir);
        assertEquals(1, analyzer.sourceRootCount());

        CodeFileAnalysisResult result = analyzer.analyze("pkg/a/Caller.java", CALLER);
        assertNotNull(result);

        CodeMethodCall call = fooCall(result);
        assertEquals("pkg.b.Callee.foo", call.getCalleeQualifiedName(),
                "源码根注册后跨类调用必须解析出全限定名");
    }

    @Test
    void withoutSourceRootCrossClassCallStaysUnresolved(@TempDir Path dir) throws Exception {
        writeProject(dir);

        JavaFileAnalyzer analyzer = new JavaFileAnalyzer();
        CodeFileAnalysisResult result = analyzer.analyze("pkg/a/Caller.java", CALLER);
        assertNotNull(result);

        // 无源码根时的现状：记录调用但解析不出全限定名（该断言钉住旧行为，
        // 若未来 ReflectionTypeSolver 意外可见测试类型导致其失败，按新事实修订）
        CodeMethodCall call = fooCall(result);
        assertTrue(call.getCalleeQualifiedName() == null || !call.getCalleeQualifiedName().startsWith("pkg.b"),
                call.getCalleeQualifiedName());
    }

    @Test
    void adapterSharesOneConfiguredAnalyzerPerRootSet(@TempDir Path dir) throws Exception {
        writeProject(dir);

        JavaLanguageAdapter adapter = new JavaLanguageAdapter();
        adapter.setSourceRoots(List.of(dir.toString()));

        ICodeFileAnalyzer first = adapter.getFileAnalyzer();
        ICodeFileAnalyzer second = adapter.getFileAnalyzer();
        assertSame(first, second, "同一根集合必须复用共享 analyzer（缓存与构造成本）");
        assertEquals(1, ((JavaFileAnalyzer) first).sourceRootCount());

        CodeFileAnalysisResult result = first.analyze("pkg/a/Caller.java", CALLER);
        assertEquals("pkg.b.Callee.foo", fooCall(result).getCalleeQualifiedName());

        // 清空根集合 → 共享实例重建、计数归零
        adapter.setSourceRoots(List.of());
        assertEquals(0, ((JavaFileAnalyzer) adapter.getFileAnalyzer()).sourceRootCount());
    }
}
