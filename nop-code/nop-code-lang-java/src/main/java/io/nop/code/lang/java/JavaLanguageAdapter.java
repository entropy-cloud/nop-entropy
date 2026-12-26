package io.nop.code.lang.java;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import io.nop.code.core.analyzer.ICodeFileAnalyzer;
import io.nop.code.core.analyzer.ILanguageAdapter;
import io.nop.code.core.model.CodeLanguage;
import io.nop.code.lang.java.analyzer.JavaFileAnalyzer;
public class JavaLanguageAdapter implements ILanguageAdapter {

    /**
     * 项目源码根（绝对路径字符串；见 ILanguageAdapter#setSourceRoots）。
     * 求解器构建成本高（每根一个 JavaParserTypeSolver + 有界缓存），且跨文件共享缓存
     * 才能避免“每个文件的 analyzer 重新解析全项目声明”的 O(N²) 退化——
     * 因此按根集合缓存一个共享 JavaFileAnalyzer 实例。
     *
     * <p>共享实例的并发安全契约：JavaFileAnalyzer 的 analyze() 无共享可变解析状态
     * （IndexVisitor 每次调用新建；求解链经 SerializedTypeSolver 串行），
     * TestJavaFileAnalyzerConcurrent 以“单实例多线程 analyze”背书。
     */
    private volatile List<Path> sourceRoots = List.of();
    private volatile JavaFileAnalyzer shared;

    @Override
    public CodeLanguage getLanguage() {
        return CodeLanguage.JAVA;
    }

    @Override
    public ICodeFileAnalyzer getFileAnalyzer() {
        JavaFileAnalyzer s = shared;
        if (s == null) {
            JavaFileAnalyzer created = new JavaFileAnalyzer();
            for (Path root : sourceRoots) {
                created.addSourceRoot(root);
            }
            shared = created;
            s = created;
        }
        return s;
    }

    @Override
    public void setSourceRoots(List<String> roots) {
        this.sourceRoots = roots == null ? List.of()
                : roots.stream().map(Path::of).toList();
        this.shared = null; // 下次 getFileAnalyzer 按新根集合重建
    }

    @Override
    public List<String> getSourceRoots() {
        return sourceRoots.stream().map(Path::toString).toList();
    }

    /** 测试与接线检查用：共享 analyzer 是否已带源码根。 */
    public int sourceRootCount() {
        JavaFileAnalyzer s = shared;
        return s == null ? sourceRoots.size() : s.sourceRootCount();
    }

    @Override
    public List<String> getFileExtensions() {
        return Arrays.asList(".java");
    }

    @Override
    public List<String> getExcludePatterns() {
        return Arrays.asList(
                "**/target/**",
                "**/build/**",
                "**/.git/**",
                "**/node_modules/**",
                "**/.idea/**"
        );
    }
}
