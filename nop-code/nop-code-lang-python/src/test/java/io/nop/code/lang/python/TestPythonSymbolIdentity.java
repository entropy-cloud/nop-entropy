package io.nop.code.lang.python;

import io.nop.code.core.analyzer.CodeAnalysisContext;
import io.nop.code.core.model.CodeFileAnalysisResult;
import io.nop.code.core.model.CodeSymbol;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Deterministic symbol identity for the Python analyzer: ids are derived from the index scope
 * plus the symbol's natural key, never from a random UUID.
 */
@EnabledIf("io.nop.code.lang.python.TreeSitterNativeAvailableCondition#isNativeLibAvailable")
class TestPythonSymbolIdentity {

    private static final String INDEX_A = "code-aaaaaaaaaaaaaaaa";
    private static final String INDEX_B = "code-bbbbbbbbbbbbbbbb";

    private static final String SOURCE =
            "class Service:\n" +
            "    def run(self, value: List[str]):\n" +
            "        local = 1\n" +
            "        def helper(x):\n" +
            "            return x\n" +
            "        return helper(value)\n" +
            "\n" +
            "class Other:\n" +
            "    def run(self, value: List[int]):\n" +
            "        return value\n" +
            "\n" +
            "def run(value: Dict[str, int] = {}):\n" +
            "    return value\n";

    private PythonCodeFileAnalyzer analyzer;

    @BeforeEach
    void setUp() {
        analyzer = new PythonCodeFileAnalyzer();
    }

    @Test
    void testSameSourceSameIndexYieldsSameIds() {
        assertEquals(ids(analyze(INDEX_A, SOURCE)), ids(analyze(INDEX_A, SOURCE)));
    }

    @Test
    void testDifferentIndexYieldsDifferentIds() {
        Set<String> first = ids(analyze(INDEX_A, SOURCE));
        Set<String> second = ids(analyze(INDEX_B, SOURCE));

        assertEquals(first.size(), second.size());
        for (String id : first) {
            assertFalse(second.contains(id), "symbol id must be scoped by indexId: " + id);
        }
    }

    @Test
    void testSameSimpleNameInDifferentScopesGetsDifferentIds() {
        List<CodeSymbol> symbols = analyze(INDEX_A, SOURCE);

        CodeSymbol serviceRun = findSymbol(symbols, "Service.run");
        CodeSymbol otherRun = findSymbol(symbols, "Other.run");
        assertNotNull(serviceRun, "Should find Service.run");
        assertNotNull(otherRun, "Should find Other.run");
        assertNotEquals(serviceRun.getId(), otherRun.getId());

        // The id of a symbol must not depend on the other symbols analyzed before it.
        CodeSymbol otherRunAlone = findSymbol(analyze(INDEX_A,
                "class Other:\n" +
                "    def run(self, value: List[int]):\n" +
                "        return value\n"), "Other.run");
        assertNotNull(otherRunAlone);
        assertEquals(otherRun.getId(), otherRunAlone.getId());
    }

    @Test
    void testEverySymbolIdIs36CharsAndUnique() {
        List<CodeSymbol> symbols = analyze(INDEX_A, SOURCE);
        assertFalse(symbols.isEmpty());

        Set<String> seen = new HashSet<>();
        for (CodeSymbol symbol : symbols) {
            assertNotNull(symbol.getId(), symbol.getQualifiedName());
            assertEquals(36, symbol.getId().length(), symbol.getQualifiedName());
            assertNotNull(symbol.getSymbolKey(), symbol.getQualifiedName());
            assertEquals(1, symbol.getSymbolKeyVersion().intValue(), symbol.getQualifiedName());
            assertTrue(seen.add(symbol.getId()), "duplicate symbol id for " + symbol.getQualifiedName());
        }
    }

    private List<CodeSymbol> analyze(String indexId, String source) {
        CodeFileAnalysisResult result = analyzer.analyze(
                new CodeAnalysisContext(indexId, "pkg/mod.py", source));
        assertNotNull(result);
        return result.getSymbols();
    }

    private Set<String> ids(List<CodeSymbol> symbols) {
        Set<String> ids = new HashSet<>();
        for (CodeSymbol symbol : symbols) {
            ids.add(symbol.getId());
        }
        return ids;
    }

    private CodeSymbol findSymbol(List<CodeSymbol> symbols, String qualifiedNameSuffix) {
        return symbols.stream()
                .filter(s -> s.getQualifiedName() != null
                        && (s.getQualifiedName().equals(qualifiedNameSuffix)
                        || s.getQualifiedName().endsWith("." + qualifiedNameSuffix)))
                .findFirst()
                .orElse(null);
    }
}
