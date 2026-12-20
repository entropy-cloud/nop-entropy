package io.nop.code.core.analyzer;

import io.nop.code.core.adapter.LanguageAdapterRegistry;
import io.nop.code.core.model.CodeFileAnalysisResult;
import io.nop.code.core.model.CodeLanguage;
import io.nop.commons.util.FileHelper;
import io.nop.core.initialize.CoreInitialization;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2649 Phase 3 / F-nop-code-dao-api-core-01：并行扫描的 file-count 信封守卫。
 * 发现循环必须实时自增 fileCount，maxFileCount 才能在并行路径生效（truncated 置位 + 结果数=上限）。
 */
class TestProjectAnalyzerParallelFileCountCap {

    @TempDir
    Path tempDir;

    @BeforeAll
    static void init() {
        CoreInitialization.initialize();
    }

    @AfterAll
    static void destroy() {
        CoreInitialization.destroy();
    }

    private String vfsPath() {
        return FileHelper.getFileUrl(tempDir.toFile());
    }

    private void writeFiles(int n) throws IOException {
        for (int i = 0; i < n; i++) {
            Files.writeString(tempDir.resolve("File" + i + ".java"), "public class C" + i + " {}");
        }
    }

    private LanguageAdapterRegistry registry() {
        LanguageAdapterRegistry registry = new LanguageAdapterRegistry();
        registry.registerAdapter(new ILanguageAdapter() {
            @Override
            public CodeLanguage getLanguage() {
                return CodeLanguage.JAVA;
            }

            @Override
            public ICodeFileAnalyzer getFileAnalyzer() {
                return new ICodeFileAnalyzer() {
                    @Override
                    public CodeLanguage getLanguage() {
                        return CodeLanguage.JAVA;
                    }

                    @Override
                    public List<String> getFileExtensions() {
                        return Collections.singletonList(".java");
                    }

                    @Override
                    public CodeFileAnalysisResult analyze(String filePath, String sourceCode) {
                        CodeFileAnalysisResult r = new CodeFileAnalysisResult();
                        r.setFilePath(filePath);
                        r.setLanguage(CodeLanguage.JAVA);
                        r.setSymbols(Collections.emptyList());
                        r.setCalls(Collections.emptyList());
                        return r;
                    }
                };
            }

            @Override
            public List<String> getFileExtensions() {
                return Collections.singletonList(".java");
            }

            @Override
            public List<String> getExcludePatterns() {
                return Collections.emptyList();
            }
        });
        return registry;
    }

    @Test
    void parallelScanHonorsMaxFileCountAndMarksTruncated() throws IOException {
        writeFiles(12);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            ProjectAnalyzer analyzer = new ProjectAnalyzer(registry(), pool);
            analyzer.setAnalysisParallelism(4);
            analyzer.setMaxFileCount(5);
            ProjectAnalysisResult result = analyzer.analyzeProject(vfsPath());

            assertTrue(result.isTruncated(),
                    "parallel scan hitting maxFileCount must mark the result truncated");
            assertEquals(5, result.getFileResults().size(),
                    "parallel scan must stop at maxFileCount analyzed files");
        } finally {
            pool.shutdown();
        }
    }

    @Test
    void sequentialScanStillHonorsMaxFileCount() throws IOException {
        writeFiles(12);
        ProjectAnalyzer analyzer = new ProjectAnalyzer(registry());
        analyzer.setMaxFileCount(5);
        ProjectAnalysisResult result = analyzer.analyzeProject(vfsPath());
        assertTrue(result.isTruncated());
        assertEquals(5, result.getFileResults().size());
    }
}
