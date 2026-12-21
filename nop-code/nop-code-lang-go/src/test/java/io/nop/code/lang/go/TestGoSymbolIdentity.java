package io.nop.code.lang.go;

import io.nop.code.core.analyzer.CodeAnalysisContext;
import io.nop.code.core.identity.SymbolIds;
import io.nop.code.core.model.CodeFileAnalysisResult;
import io.nop.code.core.model.CodeSymbol;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIf("io.nop.code.lang.go.TreeSitterNativeAvailableCondition#isNativeLibAvailable")
class TestGoSymbolIdentity {

    private static final String GO_SOURCE = """
            package demo

            type Animal struct {
            	Name string
            }

            type Plant struct {
            	Name string
            }

            func NewAnimal(name string) *Animal {
            	return &Animal{Name: name}
            }

            func (a *Animal) Speak(prefix string) string {
            	return prefix
            }

            func (p *Plant) Speak(prefix string) string {
            	return prefix
            }
            """;

    private static CodeFileAnalysisResult analyze(String indexId) {
        return new GoCodeFileAnalyzer()
                .analyze(new CodeAnalysisContext(indexId, "demo/identity.go", GO_SOURCE));
    }

    private static Set<String> symbolIds(CodeFileAnalysisResult result) {
        return result.getSymbols().stream().map(CodeSymbol::getId).collect(Collectors.toSet());
    }

    @Test
    void sameSourceAndIndexIdProduceSameSymbolIds() {
        assertEquals(symbolIds(analyze("index-a")), symbolIds(analyze("index-a")));
    }

    @Test
    void differentIndexIdProducesDifferentSymbolIds() {
        assertNotEquals(symbolIds(analyze("index-a")), symbolIds(analyze("index-b")));
    }

    @Test
    void sameSimpleNameInDifferentScopesProducesDifferentIds() {
        CodeFileAnalysisResult result = analyze("index-a");

        List<CodeSymbol> speakMethods = result.getSymbols().stream()
                .filter(s -> "Speak".equals(s.getName()))
                .toList();
        assertEquals(2, speakMethods.size(), "expected one Speak method per receiver: " + speakMethods);
        assertEquals(2, speakMethods.stream().map(CodeSymbol::getId).distinct().count(),
                "methods on different receivers must not share an id: " + speakMethods);

        List<CodeSymbol> nameFields = result.getSymbols().stream()
                .filter(s -> "Name".equals(s.getName()))
                .toList();
        assertEquals(2, nameFields.size(), "expected one Name field per struct: " + nameFields);
        assertEquals(2, nameFields.stream().map(CodeSymbol::getId).distinct().count(),
                "fields of different structs must not share an id: " + nameFields);
    }

    @Test
    void everySymbolIdHasTheCodeIdLength() {
        CodeFileAnalysisResult result = analyze("index-a");
        assertTrue(!result.getSymbols().isEmpty());
        for (CodeSymbol symbol : result.getSymbols()) {
            assertEquals(SymbolIds.ID_LENGTH, symbol.getId().length(),
                    "unexpected id length for " + symbol.getKind() + " " + symbol.getQualifiedName());
            assertEquals(36, symbol.getId().length());
            assertNotNull(symbol.getSymbolKey(), "symbol key must accompany the id: " + symbol.getQualifiedName());
            assertEquals(1, symbol.getSymbolKeyVersion().intValue());
        }
    }
}
