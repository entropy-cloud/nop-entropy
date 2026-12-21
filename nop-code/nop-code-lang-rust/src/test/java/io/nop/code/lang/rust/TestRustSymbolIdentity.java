package io.nop.code.lang.rust;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import io.nop.code.core.analyzer.CodeAnalysisContext;
import io.nop.code.core.model.CodeFileAnalysisResult;
import io.nop.code.core.model.CodeSymbol;
import io.nop.code.core.model.CodeSymbolKind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIf("io.nop.code.lang.rust.TreeSitterNativeAvailableCondition#isNativeLibAvailable")
class TestRustSymbolIdentity {

    private static final String SOURCE = """
            mod utils;

            use std::fmt;

            pub struct Animal {
                pub name: String,
            }

            pub struct Plant {
                pub name: String,
            }

            impl Animal {
                pub fn speak(&self, volume: i32) {}
            }

            impl Plant {
                pub fn speak(&self, volume: i32) {}
            }
            """;

    private static CodeFileAnalysisResult analyze(String indexId, String source) {
        return new RustCodeFileAnalyzer().analyze(
                new CodeAnalysisContext(indexId, "src/identity.rs", source));
    }

    private static Set<String> ids(String indexId, String source) {
        CodeFileAnalysisResult result = analyze(indexId, source);
        assertNotNull(result);
        return result.getSymbols().stream()
                .map(CodeSymbol::getId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    @Test
    void sameSourceAndIndexIdProduceSameIdSet() {
        assertEquals(ids("index-a", SOURCE), ids("index-a", SOURCE));
    }

    @Test
    void differentIndexIdProducesDifferentIds() {
        Set<String> first = ids("index-a", SOURCE);
        Set<String> second = ids("index-b", SOURCE);

        assertEquals(first.size(), second.size());
        assertTrue(Collections.disjoint(first, second), "ids must be scoped by indexId");
    }

    @Test
    void sameSimpleNameInDifferentScopesGetsDifferentIds() {
        CodeFileAnalysisResult result = analyze("index-a", SOURCE);

        List<String> fieldIds = result.getSymbols().stream()
                .filter(s -> s.getKind() == CodeSymbolKind.FIELD && "name".equals(s.getName()))
                .map(CodeSymbol::getId)
                .collect(Collectors.toList());
        assertEquals(2, fieldIds.size());
        assertNotEquals(fieldIds.get(0), fieldIds.get(1));

        List<String> methodIds = result.getSymbols().stream()
                .filter(s -> s.getKind() == CodeSymbolKind.METHOD && "speak".equals(s.getName()))
                .map(CodeSymbol::getId)
                .collect(Collectors.toList());
        assertEquals(2, methodIds.size());
        assertNotEquals(methodIds.get(0), methodIds.get(1));
    }

    @Test
    void parameterTypesDistinguishSameNameMembersOfOneOwner() {
        String source = """
                struct Counter { value: i32 }

                impl Counter {
                    fn apply(&self, delta: i32) {}
                }

                impl Counter {
                    fn apply(&self, delta: String) {}
                }
                """;
        List<String> ids = analyze("index-a", source).getSymbols().stream()
                .filter(s -> s.getKind() == CodeSymbolKind.METHOD)
                .map(CodeSymbol::getId)
                .collect(Collectors.toList());

        assertEquals(2, ids.size());
        assertNotEquals(ids.get(0), ids.get(1));
    }

    @Test
    void everySymbolIdIs36CharsAndUnique() {
        CodeFileAnalysisResult result = analyze("index-a", SOURCE);
        for (CodeSymbol symbol : result.getSymbols()) {
            assertNotNull(symbol.getId(), symbol.getQualifiedName());
            assertEquals(36, symbol.getId().length(), symbol.getQualifiedName());
            assertNotNull(symbol.getSymbolKey(), symbol.getQualifiedName());
            assertEquals(Integer.valueOf(1), symbol.getSymbolKeyVersion(), symbol.getQualifiedName());
        }
        assertEquals(result.getSymbols().size(), ids("index-a", SOURCE).size(),
                "distinct symbols must not share an id");
        assertEquals(result.getSymbols().size(), result.getSymbols().stream()
                        .map(CodeSymbol::getSymbolKey).distinct().count(),
                "distinct symbols must not share a natural key");
    }
}
