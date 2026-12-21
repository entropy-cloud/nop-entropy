package io.nop.code.service;

import java.io.File;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.autotest.junit.JunitBaseTestCase;
import io.nop.code.core.adapter.LanguageAdapterRegistry;
import io.nop.code.core.analyzer.ProjectAnalysisResult;
import io.nop.code.core.analyzer.ProjectAnalyzer;
import io.nop.code.core.model.CodeSymbol;
import io.nop.code.lang.java.JavaLanguageAdapter;
import io.nop.core.resource.VirtualFileSystem;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase-1 end-to-end identity proof at the project-analyzer entry point: the same source tree
 * indexed twice in one scope yields the same symbol ids, a different scope yields a disjoint id
 * space, and every symbol carries the natural key that the unique constraint will use.
 */
@NopTestConfig(enableIoc = OptionalBoolean.FALSE)
class TestSymbolIdentityDeterminism extends JunitBaseTestCase {

    private ProjectAnalyzer analyzer;
    private String projectPath;

    @BeforeEach
    void setUp() {
        LanguageAdapterRegistry registry = new LanguageAdapterRegistry();
        registry.registerAdapter(new JavaLanguageAdapter());
        analyzer = new ProjectAnalyzer(registry);
        Path projectRoot = new File("src/test/resources/test-project/src/main/java").toPath();
        String absPath = projectRoot.toAbsolutePath().toString().replace('\\', '/');
        projectPath = "file:" + absPath;
    }

    private ProjectAnalysisResult analyze(String indexId) {
        return analyzer.analyzeProject(VirtualFileSystem.instance(), projectPath, null, indexId);
    }

    private static Set<String> symbolIds(ProjectAnalysisResult result) {
        Set<String> ids = new HashSet<>();
        for (var file : result.getFileResults()) {
            for (CodeSymbol symbol : file.getSymbols()) {
                assertNotNull(symbol.getId());
                assertTrue(ids.add(symbol.getId()), "duplicate symbol id " + symbol.getId());
            }
        }
        return ids;
    }

    @Test
    void testTwoRunsInOneScopeProduceIdenticalIds() {
        Set<String> first = symbolIds(analyze("code-0123456789abcdef"));
        Set<String> second = symbolIds(analyze("code-0123456789abcdef"));
        assertFalse(first.isEmpty());
        assertEquals(first, second);
    }

    @Test
    void testDifferentScopesProduceDisjointIds() {
        Set<String> a = symbolIds(analyze("code-aaaaaaaaaaaaaaaa"));
        Set<String> b = symbolIds(analyze("code-bbbbbbbbbbbbbbbb"));
        assertEquals(a.size(), b.size());
        assertTrue(a.stream().noneMatch(b::contains), "index scope must separate id spaces");
    }

    @Test
    void testEveryJavaSymbolCarriesItsNaturalKey() {
        ProjectAnalysisResult result = analyze("code-0123456789abcdef");
        int symbols = 0;
        for (var file : result.getFileResults()) {
            for (CodeSymbol symbol : file.getSymbols()) {
                symbols++;
                assertNotNull(symbol.getSymbolKey(), "missing symbolKey for " + symbol.getQualifiedName());
                assertEquals(1, symbol.getSymbolKeyVersion());
                assertTrue(symbol.getSymbolKey().startsWith("v1|"));
                assertEquals(36, symbol.getId().length());
            }
        }
        assertTrue(symbols > 0);
    }
}
