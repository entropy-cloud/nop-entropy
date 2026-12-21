package io.nop.code.lang.java;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import io.nop.code.core.analyzer.CodeAnalysisContext;
import io.nop.code.core.model.CodeFileAnalysisResult;
import io.nop.code.core.model.CodeSymbol;
import io.nop.code.core.model.CodeSymbolKind;
import io.nop.code.lang.java.analyzer.JavaFileAnalyzer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Deterministic symbol identity for Java: same source and index scope produce the same ids,
 * a different scope produces different ids, and overloads/inner types stay distinct.
 */
class TestJavaSymbolIdentity {

    private static final String SOURCE =
            "package io.nop.test;\n" +
            "import java.util.List;\n" +
            "public class Outer {\n" +
            "    private String name;\n" +
            "    public Outer(String name) { this.name = name; }\n" +
            "    public void run() {}\n" +
            "    public void run(int value) {}\n" +
            "    public void run(List<String> values) {}\n" +
            "    public static class Inner {\n" +
            "        public void run() {}\n" +
            "    }\n" +
            "}\n";

    private static Set<String> symbolIds(CodeFileAnalysisResult result) {
        Set<String> ids = new HashSet<>();
        for (CodeSymbol symbol : result.getSymbols()) {
            assertNotNull(symbol.getId());
            assertTrue(ids.add(symbol.getId()), "duplicate symbol id: " + symbol.getId());
        }
        return ids;
    }

    private static CodeSymbol find(CodeFileAnalysisResult result, CodeSymbolKind kind, String name,
                                   String declaringQualifiedName) {
        for (CodeSymbol symbol : result.getSymbols()) {
            if (symbol.getKind() == kind && name.equals(symbol.getName())
                    && (declaringQualifiedName == null || declaringQualifiedName.equals(symbol.getQualifiedName()))) {
                return symbol;
            }
        }
        return null;
    }

    @Test
    void testSameSourceAndScopeProducesSameIds() {
        JavaFileAnalyzer analyzer = new JavaFileAnalyzer();
        Set<String> first = symbolIds(analyzer.analyze(new CodeAnalysisContext("code-0123456789abcdef", "Outer.java", SOURCE)));
        Set<String> second = symbolIds(analyzer.analyze(new CodeAnalysisContext("code-0123456789abcdef", "Outer.java", SOURCE)));
        assertEquals(first, second);
    }

    @Test
    void testDifferentScopeProducesDifferentIds() {
        JavaFileAnalyzer analyzer = new JavaFileAnalyzer();
        Set<String> a = symbolIds(analyzer.analyze(new CodeAnalysisContext("code-aaaaaaaaaaaaaaaa", "Outer.java", SOURCE)));
        Set<String> b = symbolIds(analyzer.analyze(new CodeAnalysisContext("code-bbbbbbbbbbbbbbbb", "Outer.java", SOURCE)));
        assertEquals(a.size(), b.size());
        assertTrue(a.stream().noneMatch(b::contains), "index scope must separate id spaces");
    }

    @Test
    void testOverloadsGetDistinctIds() {
        JavaFileAnalyzer analyzer = new JavaFileAnalyzer();
        Set<String> ids = symbolIds(analyzer.analyze(new CodeAnalysisContext("code-0123456789abcdef", "Outer.java", SOURCE)));
        CodeFileAnalysisResult result = analyzer.analyze(
                new CodeAnalysisContext("code-0123456789abcdef", "Outer.java", SOURCE));
        List<CodeSymbol> runs = result.getSymbols().stream()
                .filter(s -> s.getKind() == CodeSymbolKind.METHOD && "run".equals(s.getName())
                        && s.getQualifiedName() != null && "io.nop.test.Outer.run".equals(s.getQualifiedName()))
                .toList();
        assertEquals(3, runs.size(), "three run overloads");
        Set<String> runIds = new HashSet<>();
        for (CodeSymbol run : runs) assertTrue(runIds.add(run.getId()), "overload ids must be distinct");
        assertEquals(ids.size(), result.getSymbols().size());
    }

    @Test
    void testInnerTypeIsDistinctFromOuter() {
        JavaFileAnalyzer analyzer = new JavaFileAnalyzer();
        CodeFileAnalysisResult result = analyzer.analyze(
                new CodeAnalysisContext("code-0123456789abcdef", "Outer.java", SOURCE));
        CodeSymbol outer = find(result, CodeSymbolKind.CLASS, "Outer", null);
        CodeSymbol inner = find(result, CodeSymbolKind.CLASS, "Inner", null);
        assertNotNull(outer);
        assertNotNull(inner);
        assertNotEquals(outer.getId(), inner.getId());
        assertEquals("io.nop.test.Outer.Inner", inner.getQualifiedName());
    }
}
