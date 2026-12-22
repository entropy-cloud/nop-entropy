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

    @Test
    void nestedFunctionDoesNotLeakIntoOuterFlows() {
        // F-nop-code-dao-api-core-05：嵌套箭头函数的局部变量/形参不得并入外层函数的流
        String src = "export function outer(a: number) {\n" +
                "  const f = (b: number) => { let inner = b * 2; return inner; };\n" +
                "  return a + 1;\n" +
                "}\n";
        CodeFileAnalysisResult result = analyzer.analyze("nested.ts", src);
        CodeSymbol outer = findSymbol(result.getSymbols(), "outer");
        assertNotNull(outer);
        List<CodeDataFlow> flows = result.getDataFlows().stream()
                .filter(f -> outer.getId().equals(f.getEnclosingSymbolId()))
                .toList();
        assertFalse(flows.stream().anyMatch(f -> "b".equals(f.getVarName())),
                "nested function's parameter must not leak into outer function flows");
        assertFalse(flows.stream().anyMatch(f -> "inner".equals(f.getVarName())),
                "nested function's local def must not leak into outer function flows");
        assertTrue(flows.stream().anyMatch(f -> "a".equals(f.getVarName())
                        && f.getFlowKind() == CodeDataFlow.FlowKind.PARAMETER),
                "outer parameter flow should still be produced");
    }

    @Test
    void returnsUsageOnlyTargetsTypeSymbols() {
        // F-nop-code-dao-api-core-10：同名方法/变量不得被当作返回类型目标
        String src = "interface SomeType { v: number }\n" +
                "function SomeType() { return 2; }\n" +
                "function makeIt(): SomeType { return null as any; }\n";
        CodeFileAnalysisResult result = analyzer.analyze("shortname.ts", src);
        // SomeType 既是接口又是同名函数：RETURNS 必须解析到类型符号（接口），不能命中函数
        List<CodeUsage> returns = result.getUsages().stream()
                .filter(u -> u.getKind() == CodeUsageKind.RETURNS
                        && "SomeType".equals(u.getTargetQualifiedName()))
                .toList();
        assertFalse(returns.isEmpty(), "RETURNS usage toward SomeType should resolve");
        for (CodeUsage u : returns) {
            CodeSymbol target = result.getSymbols().stream()
                    .filter(s -> s.getId().equals(u.getResolvedTargetId()))
                    .findFirst().orElse(null);
            assertNotNull(target, "resolved target id should point at a known symbol");
            assertTrue(io.nop.code.core.model.CodeSymbolKind.isTypeKind(target.getKind()),
                    "RETURNS target must be a type-kind symbol, got kind=" + target.getKind());
        }
    }
}
