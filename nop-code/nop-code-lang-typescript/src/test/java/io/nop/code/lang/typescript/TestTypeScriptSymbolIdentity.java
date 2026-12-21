package io.nop.code.lang.typescript;

import io.nop.code.core.analyzer.CodeAnalysisContext;
import io.nop.code.core.identity.SymbolIds;
import io.nop.code.core.model.CodeFileAnalysisResult;
import io.nop.code.core.model.CodeSymbol;
import io.nop.code.lang.typescript.analyzer.TypeScriptCodeFileAnalyzer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Deterministic symbol identity: the same source analyzed in the same index scope yields the
 * same ids, another scope yields different ids, and the scope of a symbol (its declaring type)
 * separates same-named members.
 */
@EnabledIf("io.nop.code.lang.typescript.TreeSitterNativeAvailableCondition#isNativeLibAvailable")
class TestTypeScriptSymbolIdentity {

    private static final String INDEX_ID = "code-0123456789abcdef";

    private static final String SOURCE =
            "export class Outer {\n" +
            "  private value: string;\n" +
            "  run(input: Map<string, number>): void {}\n" +
            "}\n" +
            "export class Other {\n" +
            "  run(input: Map<string, number>): void {}\n" +
            "}\n";

    private static final String REPEATED_KEY_SOURCE =
            "export interface Handler {\n" +
            "  handle(x: string): void;\n" +
            "  handle(x: string): void;\n" +
            "}\n";

    private TypeScriptCodeFileAnalyzer analyzer;

    @BeforeEach
    void setUp() {
        analyzer = new TypeScriptCodeFileAnalyzer();
    }

    private CodeFileAnalysisResult analyze(String indexId, String filePath, String source) {
        return analyzer.analyze(new CodeAnalysisContext(indexId, filePath, source));
    }

    private static Set<String> symbolIds(CodeFileAnalysisResult result) {
        assertNotNull(result);
        Set<String> ids = new TreeSet<>();
        for (CodeSymbol symbol : result.getSymbols()) {
            assertNotNull(symbol.getId(), "symbol " + symbol.getName() + " has no id");
            ids.add(symbol.getId());
        }
        return ids;
    }

    private static Set<String> symbolKeys(CodeFileAnalysisResult result) {
        assertNotNull(result);
        Set<String> keys = new TreeSet<>();
        for (CodeSymbol symbol : result.getSymbols()) {
            assertNotNull(symbol.getSymbolKey(), "symbol " + symbol.getName() + " has no symbol key");
            keys.add(symbol.getSymbolKey());
        }
        return keys;
    }

    private static List<CodeSymbol> symbolsNamed(CodeFileAnalysisResult result, String name) {
        List<CodeSymbol> matches = new ArrayList<>();
        for (CodeSymbol symbol : result.getSymbols()) {
            if (name.equals(symbol.getName())) {
                matches.add(symbol);
            }
        }
        return matches;
    }

    @Test
    void testSameSourceAndIndexIdProduceSameIds() {
        CodeFileAnalysisResult first = analyze(INDEX_ID, "src/app/service.ts", SOURCE);
        CodeFileAnalysisResult second = analyze(INDEX_ID, "src/app/service.ts", SOURCE);
        assertFalse(symbolIds(first).isEmpty(), "the source should yield symbols");
        assertEquals(symbolIds(first), symbolIds(second));
        assertEquals(symbolKeys(first), symbolKeys(second));
    }

    @Test
    void testDifferentIndexIdChangesIds() {
        CodeFileAnalysisResult firstResult = analyze(INDEX_ID, "src/app/service.ts", SOURCE);
        CodeFileAnalysisResult secondResult = analyze("code-fedcba9876543210", "src/app/service.ts", SOURCE);
        Set<String> first = symbolIds(firstResult);
        Set<String> second = symbolIds(secondResult);
        assertEquals(first.size(), second.size());
        for (String id : first) {
            assertFalse(second.contains(id), "id must differ across index scopes: " + id);
        }
        assertEquals(symbolKeys(firstResult), symbolKeys(secondResult),
                "the natural key itself is index-scope independent");
    }

    @Test
    void testSameSimpleNameInDifferentScopesHasDifferentIds() {
        CodeFileAnalysisResult result = analyze(INDEX_ID, "src/app/service.ts", SOURCE);
        List<CodeSymbol> runMethods = symbolsNamed(result, "run");
        assertEquals(2, runMethods.size(), "both classes declare run");
        assertNotEquals(runMethods.get(0).getId(), runMethods.get(1).getId(),
                "same member name in different declaring types must not collide");
    }

    @Test
    void testRepeatedNaturalKeyGetsDistinctOccurrenceOrdinals() {
        CodeFileAnalysisResult result = analyze(INDEX_ID, "src/app/handler.ts", REPEATED_KEY_SOURCE);
        List<CodeSymbol> signatures = symbolsNamed(result, "handle");
        assertEquals(2, signatures.size());
        assertNotEquals(signatures.get(0).getId(), signatures.get(1).getId(),
                "repeated natural key must be disambiguated by occurrence ordinal");
        assertNotEquals(signatures.get(0).getSymbolKey(), signatures.get(1).getSymbolKey());
        assertEquals(3, result.getSymbols().size());
        assertEquals(3, symbolIds(result).size(), "every symbol keeps a unique id");
    }

    @Test
    void testIdLengthIs36() {
        CodeFileAnalysisResult result = analyze(INDEX_ID, "src/app/service.ts", SOURCE);
        assertFalse(result.getSymbols().isEmpty());
        for (CodeSymbol symbol : result.getSymbols()) {
            String id = symbol.getId();
            assertEquals(36, id.length(), "unexpected id length for " + symbol.getName());
            assertTrue(id.matches("[0-9a-f]{36}"), "unexpected id format: " + id);
            assertEquals(Integer.valueOf(1), symbol.getSymbolKeyVersion());
            assertEquals(SymbolIds.hashId(INDEX_ID, symbol.getSymbolKey()), id,
                    "id must be the hash of the stored symbol key");
        }
    }

    @Test
    void testIdsDoNotDependOnLinePosition() {
        Set<String> original = symbolIds(analyze(INDEX_ID, "src/app/service.ts", SOURCE));
        Set<String> shifted = symbolIds(analyze(INDEX_ID, "src/app/service.ts", "\n\n" + SOURCE));
        assertEquals(original, shifted, "moving declarations inside the file must keep the ids");
    }
}
