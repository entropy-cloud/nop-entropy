package io.nop.code.lang.csharp;

import io.nop.code.core.analyzer.CodeAnalysisContext;
import io.nop.code.core.identity.SymbolIds;
import io.nop.code.core.model.CodeFileAnalysisResult;
import io.nop.code.core.model.CodeSymbol;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@EnabledIf("io.nop.code.lang.csharp.TreeSitterNativeAvailableCondition#isNativeLibAvailable")
class TestCSharpSymbolIdentity {

    private static final String INDEX_ID = "index-a";
    private static final String OTHER_INDEX_ID = "index-b";

    // Same simple name "Run" with the same erased parameter list in four different
    // scopes: only declaringTypeFqn can keep their ids apart.
    private static final String CS_SOURCE = """
            namespace Demo {
                using System;

                public interface IRunner {
                    bool Run(int speed);
                }

                public class Outer {
                    public void Run(int speed) {}

                    public class Inner {
                        public void Run(int speed) {}
                    }
                }

                public class Other {
                    public void Run(int speed) {}
                }
            }
            """;

    private CodeFileAnalysisResult analyze(String indexId, String source) {
        CSharpCodeFileAnalyzer analyzer = new CSharpCodeFileAnalyzer();
        return analyzer.analyze(new CodeAnalysisContext(indexId, "Symbols.cs", source));
    }

    private Set<String> symbolIds(CodeFileAnalysisResult result) {
        return result.getSymbols().stream().map(CodeSymbol::getId).collect(Collectors.toSet());
    }

    @Test
    void sameSourceAndIndexIdProduceSameIds() {
        Set<String> first = symbolIds(analyze(INDEX_ID, CS_SOURCE));
        Set<String> second = symbolIds(analyze(INDEX_ID, CS_SOURCE));

        assertFalse(first.isEmpty());
        assertEquals(first, second);
    }

    @Test
    void differentIndexIdProducesDifferentIds() {
        Set<String> first = symbolIds(analyze(INDEX_ID, CS_SOURCE));
        Set<String> second = symbolIds(analyze(OTHER_INDEX_ID, CS_SOURCE));

        assertEquals(first.size(), second.size());
        for (String id : first) {
            assertFalse(second.contains(id), "index scope must change every id: " + id);
        }
    }

    @Test
    void sameSimpleNameInDifferentScopesHasDifferentIds() {
        CodeFileAnalysisResult result = analyze(INDEX_ID, CS_SOURCE);
        List<String> runIds = result.getSymbols().stream()
                .filter(s -> "Run".equals(s.getName()))
                .map(CodeSymbol::getId)
                .collect(Collectors.toList());

        assertEquals(4, runIds.size(), "expected one Run per scope: " + result.getSymbols());
        assertEquals(runIds.size(), new HashSet<>(runIds).size(),
                "scope must be part of the id: " + runIds);
    }

    @Test
    void idsUseCodeIdLength() {
        CodeFileAnalysisResult result = analyze(INDEX_ID, CS_SOURCE);
        assertNotNull(result);
        for (CodeSymbol symbol : result.getSymbols()) {
            assertEquals(SymbolIds.ID_LENGTH, symbol.getId().length(),
                    "unexpected id length for " + symbol.getName() + ": " + symbol.getId());
            assertNotNull(symbol.getSymbolKey(), "natural key must accompany the id: " + symbol.getName());
            assertEquals(Integer.valueOf(1), symbol.getSymbolKeyVersion(),
                    "symbol key version must be v1: " + symbol.getName());
        }
    }
}
