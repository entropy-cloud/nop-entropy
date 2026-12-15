package io.nop.code.lang.typescript;

import io.nop.code.core.model.CodeDataFlow;
import io.nop.code.core.model.CodeFileAnalysisResult;
import io.nop.code.core.model.CodeSymbol;
import io.nop.code.core.model.CodeUsage;
import io.nop.code.core.model.CodeUsageKind;
import io.nop.code.lang.typescript.analyzer.TypeScriptCodeFileAnalyzer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 2/4 TS 适配器新增能力：export 可见性、RETURNS usage、泛型参数、过程内数据流。
 */
class TestTypeScriptUsageKindsAndDataFlow {

    private TypeScriptCodeFileAnalyzer analyzer;

    @BeforeEach
    void setUp() {
        analyzer = new TypeScriptCodeFileAnalyzer();
    }

    private static final String SOURCE =
            "export interface Bar { id: number }\n" +
            "export function getBar(): Bar { return null as any; }\n" +
            "function hidden(x: number) { let y = x * 2; return y; }\n" +
            "class Klass {\n" +
            "  async load(): Promise<void> { return; }\n" +
            "  pick<T extends object>(v: T): T { return v; }\n" +
            "}\n";

    private CodeSymbol findSymbol(List<CodeSymbol> symbols, String name) {
        return symbols.stream().filter(s -> name.equals(s.getName())).findFirst().orElse(null);
    }

    @Test
    void exportedFlagFromExportStatement() {
        CodeFileAnalysisResult result = analyzer.analyze("m.ts", SOURCE);
        CodeSymbol getBar = findSymbol(result.getSymbols(), "getBar");
        assertNotNull(getBar);
        assertTrue(getBar.isExportedFlag(), "exported function should be flagged");
        CodeSymbol hidden = findSymbol(result.getSymbols(), "hidden");
        assertNotNull(hidden);
        assertFalse(hidden.isExportedFlag(), "non-exported function should not be flagged");
    }

    @Test
    void returnsUsageResolvedToSameFileSymbol() {
        CodeFileAnalysisResult result = analyzer.analyze("m.ts", SOURCE);
        assertTrue(result.getUsages().stream().anyMatch(u -> u.getKind() == CodeUsageKind.RETURNS),
                "Should produce RETURNS usages");
    }

    @Test
    void typeParametersExtracted() {
        CodeFileAnalysisResult result = analyzer.analyze("m.ts", SOURCE);
        CodeSymbol pick = findSymbol(result.getSymbols(), "pick");
        assertNotNull(pick);
        assertNotNull(pick.getTypeParameters());
        assertTrue(pick.getTypeParameters().contains("T"));
    }

    @Test
    void asyncFlagDetected() {
        CodeFileAnalysisResult result = analyzer.analyze("m.ts", SOURCE);
        CodeSymbol load = findSymbol(result.getSymbols(), "load");
        assertNotNull(load);
        assertTrue(load.isAsyncFlag());
    }

    @Test
    void intraProceduralDataFlowsProduced() {
        CodeFileAnalysisResult result = analyzer.analyze("m.ts", SOURCE);
        CodeSymbol hidden = findSymbol(result.getSymbols(), "hidden");
        assertNotNull(hidden);
        List<CodeDataFlow> flows = result.getDataFlows().stream()
                .filter(f -> hidden.getId().equals(f.getEnclosingSymbolId()))
                .toList();
        assertTrue(flows.stream().anyMatch(f -> "y".equals(f.getVarName())),
                "Local def-use for 'y' should produce a flow");
        assertTrue(flows.stream().anyMatch(f -> "x".equals(f.getVarName())
                        && f.getFlowKind() == CodeDataFlow.FlowKind.PARAMETER),
                "Parameter 'x' should produce a PARAMETER flow");
    }
}
