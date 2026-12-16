package io.nop.code.core.analyzer;

import io.nop.code.core.adapter.LanguageAdapterRegistry;
import io.nop.code.core.model.CodeFileAnalysisResult;
import io.nop.code.core.model.CodeLanguage;
import io.nop.code.core.model.CodeSymbol;
import io.nop.code.core.model.CodeSymbolKind;
import io.nop.code.core.analyzer.ProjectAnalysisResult;
import io.nop.commons.util.FileHelper;
import io.nop.core.initialize.CoreInitialization;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Opt-in parallel per-file analysis: determinism, identical results to the sequential path,
 * per-task analyzer isolation, and input-envelope parity.
 */
class TestProjectAnalyzerParallel {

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

    /** Counting adapter: verifies each task obtains a fresh analyzer instance and no state is shared. */
    private static class CountingAdapter implements ILanguageAdapter {
        final AtomicInteger newAnalyzerCount = new AtomicInteger();
        final AtomicInteger concurrentInAnalyze = new AtomicInteger();
        final AtomicInteger maxConcurrentInAnalyze = new AtomicInteger();
                /** deterministic overlap gate: first 2 analyze() entrants wait for each other instead of sleeping */
        final CountDownLatch overlapGate = new CountDownLatch(2);
        volatile boolean gateEnabled = false;

        @Override
        public CodeLanguage getLanguage() {
            return CodeLanguage.JAVA;
        }

        @Override
        public ICodeFileAnalyzer getFileAnalyzer() {
            newAnalyzerCount.incrementAndGet();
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
                    int now = concurrentInAnalyze.incrementAndGet();
                    maxConcurrentInAnalyze.accumulateAndGet(now, Math::max);
                    try {
                        if (gateEnabled) {
                            overlapGate.countDown();
                            overlapGate.await(5, TimeUnit.SECONDS);
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        concurrentInAnalyze.decrementAndGet();
                    }
                    CodeFileAnalysisResult result = new CodeFileAnalysisResult();
                    result.setFilePath(filePath);
                    result.setLanguage(CodeLanguage.JAVA);
                    result.setLineCount(1);
                    // same-name class in every file: exercises the last-wins symbol-table merge order
                    CodeSymbol symbol = new CodeSymbol();
                    symbol.setId(filePath);
                    symbol.setName("SameName");
                    symbol.setQualifiedName("SameName");
                    symbol.setKind(CodeSymbolKind.CLASS);
                    result.setSymbols(Collections.singletonList(symbol));
                    result.setCalls(Collections.emptyList());
                    return result;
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
    }

    /** Result signature: file order + per-file symbol ordering is what determinism must preserve. */
    private static String signature(ProjectAnalysisResult result) {
        StringBuilder sb = new StringBuilder();
        for (CodeFileAnalysisResult fr : result.getFileResults()) {
            sb.append(fr.getFilePath()).append('|');
            for (CodeSymbol s : fr.getSymbols()) {
                sb.append(s.getQualifiedName()).append(',');
            }
            sb.append(';');
        }
        sb.append("sym=").append(result.getGlobalSymbolTable().size());
        sb.append(";stats=").append(result.getStats().getTotalFiles())
                .append('/').append(result.getStats().getTotalSymbols())
                .append('/').append(result.getStats().getTotalCalls())
                .append('/').append(result.getStats().getResolvedCalls())
                .append('/').append(result.getStats().getUnresolvedCalls());
        return sb.toString();
    }

    @Test
    void parallelMatchesSequentialExactly() throws IOException {
        for (int i = 0; i < 12; i++) {
            Files.writeString(tempDir.resolve("File" + i + ".java"), "public class SameName {}");
        }
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            LanguageAdapterRegistry registry = new LanguageAdapterRegistry();
            registry.registerAdapter(new CountingAdapter());

            ProjectAnalyzer sequential = new ProjectAnalyzer(registry);
            ProjectAnalysisResult seqResult = sequential.analyzeProject(vfsPath());

            ProjectAnalyzer parallel = new ProjectAnalyzer(registry, pool);
            parallel.setAnalysisParallelism(4);
            ProjectAnalysisResult parResult = parallel.analyzeProject(vfsPath());

            assertEquals(signature(seqResult), signature(parResult),
                    "parallel output must be byte-identical to sequential (order + symbols + stats)");
            assertEquals(seqResult.isTruncated(), parResult.isTruncated());
        } finally {
            pool.shutdown();
        }
    }

    @Test
    void parallelUsesExecutorAndFreshAnalyzerPerTask() throws IOException {
        for (int i = 0; i < 8; i++) {
            Files.writeString(tempDir.resolve("F" + i + ".java"), "public class SameName {}");
        }
        CountingAdapter adapter = new CountingAdapter();
        adapter.gateEnabled = true;
        LanguageAdapterRegistry registry = new LanguageAdapterRegistry();
        registry.registerAdapter(adapter);

        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            ProjectAnalyzer parallel = new ProjectAnalyzer(registry, pool);
            parallel.setAnalysisParallelism(4);
            ProjectAnalysisResult result = parallel.analyzeProject(vfsPath());

            assertEquals(8, result.getFileResults().size());
            assertTrue(adapter.newAnalyzerCount.get() >= 8,
                    "each per-file task must obtain its own analyzer instance");
            assertTrue(adapter.maxConcurrentInAnalyze.get() > 1,
                    "analysis must actually run concurrently on the injected executor");
        } finally {
            pool.shutdown();
        }
    }

    @Test
    void parallelFailureIsolationMatchesSequential() throws IOException {
        Files.writeString(tempDir.resolve("Ok.java"), "public class Ok {}");
        Files.writeString(tempDir.resolve("Boom.java"), "BOOM");
        Files.writeString(tempDir.resolve("Ok2.java"), "public class Ok2 {}");

        ILanguageAdapter flaky = new ILanguageAdapter() {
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
                        if (filePath.contains("Boom")) {
                            throw new IllegalStateException("boom");
                        }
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
        };
        LanguageAdapterRegistry registry = new LanguageAdapterRegistry();
        registry.registerAdapter(flaky);

        ProjectAnalyzer sequential = new ProjectAnalyzer(registry);
        ProjectAnalysisResult seqResult = sequential.analyzeProject(vfsPath());

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            ProjectAnalyzer parallel = new ProjectAnalyzer(registry, pool);
            parallel.setAnalysisParallelism(2);
            ProjectAnalysisResult parResult = parallel.analyzeProject(vfsPath());

            assertEquals(signature(seqResult), signature(parResult),
                    "a failing file must be skipped identically on both paths");
            assertEquals(2, parResult.getFileResults().size());
        } finally {
            pool.shutdown();
        }
    }

    @Test
    void parallelismIgnoredWithoutExecutor() throws IOException {
        for (int i = 0; i < 4; i++) {
            Files.writeString(tempDir.resolve("N" + i + ".java"), "public class N" + i + " {}");
        }
        LanguageAdapterRegistry registry = new LanguageAdapterRegistry();
        registry.registerAdapter(new CountingAdapter());

        ProjectAnalyzer anti = new ProjectAnalyzer(registry);
        anti.setAnalysisParallelism(4);
        assertEquals(1, anti.effectiveParallelism(),
                "no executor injected -> parallelism stays 1 (no silent thread creation)");
        ProjectAnalysisResult result = anti.analyzeProject(vfsPath());
        assertEquals(4, result.getFileResults().size());
    }
}
