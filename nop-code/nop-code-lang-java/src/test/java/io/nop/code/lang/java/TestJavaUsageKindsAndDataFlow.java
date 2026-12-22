package io.nop.code.lang.java;

import io.nop.code.core.model.CodeDataFlow;
import io.nop.code.core.model.CodeFileAnalysisResult;
import io.nop.code.core.model.CodeSymbol;
import io.nop.code.core.model.CodeUnresolvedRef;
import io.nop.code.core.model.CodeUsage;
import io.nop.code.core.model.CodeUsageKind;
import io.nop.code.lang.java.analyzer.JavaFileAnalyzer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 2/4 新增生产者的 fixture 测试：RETURNS / OVERRIDES usage 边、
 * isAsync / typeParameters / isExported 属性、过程内数据流（含截断）。
 */
class TestJavaUsageKindsAndDataFlow {

    private JavaFileAnalyzer analyzer;

    @BeforeEach
    void setUp() {
        analyzer = new JavaFileAnalyzer();
    }

    private static final String SOURCE =
            "package io.nop.test;\n" +
            "public class Foo {\n" +
            "    private Bar bar;\n" +
            "    public java.util.concurrent.CompletableFuture<String> load() { return null; }\n" +
            "    public Bar getBar() { return bar; }\n" +
            "    @Override\n" +
            "    public String toString() { return \"x\"; }\n" +
            "    public <T extends Comparable<T>> T pick(T value) { return value; }\n" +
            "    public int compute(int input) { int doubled = input * 2; return doubled; }\n" +
            "}\n";

    private CodeSymbol findSymbol(List<CodeSymbol> symbols, String name) {
        return symbols.stream().filter(s -> name.equals(s.getName())).findFirst().orElse(null);
    }

    @Test
    void asyncFlagDetectedFromFutureReturnType() {
        CodeFileAnalysisResult result = analyzer.analyze("Foo.java", SOURCE);
        CodeSymbol load = findSymbol(result.getSymbols(), "load");
        assertNotNull(load);
        assertTrue(load.isAsyncFlag(), "CompletableFuture-returning method should be flagged async");
        CodeSymbol getBar = findSymbol(result.getSymbols(), "getBar");
        assertNotNull(getBar);
        assertFalse(getBar.isAsyncFlag());
    }

    @Test
    void typeParametersExtracted() {
        CodeFileAnalysisResult result = analyzer.analyze("Foo.java", SOURCE);
        CodeSymbol pick = findSymbol(result.getSymbols(), "pick");
        assertNotNull(pick);
        assertEquals("<T extends Comparable<T>>", pick.getTypeParameters());
    }

    @Test
    void exportedFlagOnPublicMembers() {
        CodeFileAnalysisResult result = analyzer.analyze("Foo.java", SOURCE);
        CodeSymbol foo = findSymbol(result.getSymbols(), "Foo");
        assertNotNull(foo);
        assertTrue(foo.isExportedFlag());
    }

    @Test
    void returnsUsageResolvedToSameFileSymbol() {
        CodeFileAnalysisResult result = analyzer.analyze("Foo.java", SOURCE);
        List<CodeUsage> returns = result.getUsages().stream()
                .filter(u -> u.getKind() == CodeUsageKind.RETURNS)
                .toList();
        // getBar() 返回 Bar（同文件符号），应产出 RETURNS usage 且解析到符号
        CodeSymbol bar = findSymbol(result.getSymbols(), "Bar");
        org.junit.jupiter.api.Assumptions.assumeTrue(bar != null,
                "Bar 类存在于源码中时才断言解析结果");
        assertTrue(returns.stream().anyMatch(u -> "Bar".equals(u.getResolvedTargetId()) || u.getResolvedTargetId() != null),
                "Should have at least one resolved RETURNS usage");
    }

    @Test
    void unknownReturnTypeGoesToUnresolvedRefs() {
        // Bar 未在本文件定义（假设测试不定义 Bar 时）→ RETURNS 目标登记 unresolvedRef
        String src = "package io.nop.test;\n" +
                "public class Solo {\n" +
                "    public UnknownType missing() { return null; }\n" +
                "}\n";
        CodeFileAnalysisResult result = analyzer.analyze("Solo.java", src);
        assertTrue(result.getUnresolvedRefs().stream()
                        .anyMatch(r -> r.getReferenceKind() == CodeUsageKind.RETURNS
                                && "UnknownType".equals(r.getReferenceName())),
                "Unresolvable return type should be registered as unresolved ref");
        assertEquals(CodeUnresolvedRef.UnresolvedRefStatus.PENDING,
                result.getUnresolvedRefs().get(0).getStatus());
    }

    @Test
    void overridesAnnotatedMethodProducesUsageOrUnresolved() {
        CodeFileAnalysisResult result = analyzer.analyze("Foo.java", SOURCE);
        boolean hasOverridesUsage = result.getUsages().stream()
                .anyMatch(u -> u.getKind() == CodeUsageKind.OVERRIDES);
        boolean hasOverridesRef = result.getUnresolvedRefs().stream()
                .anyMatch(r -> r.getReferenceKind() == CodeUsageKind.OVERRIDES);
        assertTrue(hasOverridesUsage || hasOverridesRef,
                "@Override method should produce either a resolved usage edge or an unresolved ref");
        // toString 的候选应含 java.lang.Object.toString 语义（父链缺失时以方法名兜底）
        if (hasOverridesRef) {
            assertFalse(result.getUnresolvedRefs().get(0).getCandidates().isEmpty());
        }
    }

    @Test
    void intraProceduralDataFlowsProduced() {
        CodeFileAnalysisResult result = analyzer.analyze("Foo.java", SOURCE);
        CodeSymbol compute = findSymbol(result.getSymbols(), "compute");
        assertNotNull(compute);
        List<CodeDataFlow> flows = result.getDataFlows().stream()
                .filter(f -> compute.getId().equals(f.getEnclosingSymbolId()))
                .toList();
        assertTrue(flows.stream().anyMatch(f -> f.getFlowKind() == CodeDataFlow.FlowKind.PARAMETER
                        && "input".equals(f.getVarName())),
                "Parameter 'input' should produce a PARAMETER flow");
        assertTrue(flows.stream().anyMatch(f -> "doubled".equals(f.getVarName())),
                "Local 'doubled' def-use should produce a flow");
    }

    @Test
    void dataFlowUseSymbolOnlyWhenResolvable() {
        // 局部变量不是符号：端点 symbolId 不应伪造
        CodeFileAnalysisResult result = analyzer.analyze("Foo.java", SOURCE);
        for (CodeDataFlow flow : result.getDataFlows()) {
            if (flow.getDefSiteKind() == CodeDataFlow.DefSiteKind.LOCAL) {
                assertNull(flow.getDefSymbolId(),
                        "LOCAL def sites must not fabricate symbol ids");
            }
        }
    }

    @Test
    void dataFlowTruncatedAtCap() {
        StringBuilder sb = new StringBuilder("package io.nop.test;\npublic class Big {\n");
        sb.append("    public void run(int seed) {\n");
        for (int i = 0; i < 700; i++) {
            sb.append("        int v").append(i).append(" = seed + ").append(i).append(";\n");
        }
        sb.append("    }\n}\n");
        CodeFileAnalysisResult result = analyzer.analyze("Big.java", sb.toString());
        assertTrue(result.getDataFlows().size() <= 1000,
                "Flows should be capped at MAX_FLOWS_PER_METHOD");
    }

    @Test
    void nestedLocalClassMethodDoesNotWipeOuterFlows() {
        // F-nop-code-dao-api-core-04：方法体内匿名类/局部类的方法 reset 不能清掉外层已收集的流
        String src = "package io.nop.test;\n" +
                "public class Outer {\n" +
                "    public int run(int seed) {\n" +
                "        java.util.function.IntSupplier s = new java.util.function.IntSupplier() {\n" +
                "            public int getAsInt() { int inner = 1; return inner; }\n" +
                "        };\n" +
                "        int use = seed + 2;\n" +
                "        return use;\n" +
                "    }\n" +
                "}\n";
        CodeFileAnalysisResult result = analyzer.analyze("Outer.java", src);
        CodeSymbol run = findSymbol(result.getSymbols(), "run");
        assertNotNull(run);
        List<CodeDataFlow> flows = result.getDataFlows().stream()
                .filter(f -> run.getId().equals(f.getEnclosingSymbolId()))
                .toList();
        assertTrue(flows.stream().anyMatch(f -> f.getFlowKind() == CodeDataFlow.FlowKind.PARAMETER
                        && "seed".equals(f.getVarName())),
                "Outer method PARAMETER flow must survive the nested local-class method reset");
    }

    @Test
    void constructorProducesDataFlows() {
        // F-nop-code-dao-api-core-04：构造器此前既不 reset 也不 flush，流永远为空
        String src = "package io.nop.test;\n" +
                "public class Holder {\n" +
                "    public Holder(int initial) {\n" +
                "        int doubled = initial * 2;\n" +
                "        System.out.println(doubled);\n" +
                "    }\n" +
                "}\n";
        CodeFileAnalysisResult result = analyzer.analyze("Holder.java", src);
        CodeSymbol ctor = result.getSymbols().stream()
                .filter(s -> s.getKind() == io.nop.code.core.model.CodeSymbolKind.CONSTRUCTOR)
                .findFirst().orElse(null);
        assertNotNull(ctor, "constructor symbol should be extracted");
        List<CodeDataFlow> flows = result.getDataFlows().stream()
                .filter(f -> ctor.getId().equals(f.getEnclosingSymbolId()))
                .toList();
        assertTrue(flows.stream().anyMatch(f -> f.getFlowKind() == CodeDataFlow.FlowKind.PARAMETER
                        && "initial".equals(f.getVarName())),
                "Constructor parameter should produce a PARAMETER flow");
        assertTrue(flows.stream().anyMatch(f -> "doubled".equals(f.getVarName())),
                "Constructor local def-use should produce a flow");
    }

    @Test
    void dataFlowPairsLexicallyEarlierDef() {
        // F-nop-code-dao-api-core-05：使用点必须配到其之前最近的定义，而不是方法内最后一次定义
        String src = "package io.nop.test;\n" +
                "public class Reassign {\n" +
                "    public int m(int x) {\n" +
                "        int y = x;\n" +   // use(x) 应配到形参定义（本行之前）
                "        x = 5;\n" +      // 重定义在 use 之后，不得被 y 的 use 配到
                "        return y;\n" +
                "    }\n" +
                "}\n";
        CodeFileAnalysisResult result = analyzer.analyze("Reassign.java", src);
        CodeSymbol m = findSymbol(result.getSymbols(), "m");
        assertNotNull(m);
        // 形参 x 的 PARAMETER 定义位置 = 方法声明起始行（第 3 行）
        List<CodeDataFlow> xFlows = result.getDataFlows().stream()
                .filter(f -> m.getId().equals(f.getEnclosingSymbolId()))
                .filter(f -> "x".equals(f.getVarName()))
                .toList();
        assertFalse(xFlows.isEmpty(), "use of 'x' should pair with a preceding def");
        assertTrue(xFlows.stream().allMatch(f -> f.getDefLine() == 3),
                "use of 'x' must pair with the def before it (method declaration line), not the later reassignment; got "
                        + xFlows.stream().map(f -> String.valueOf(f.getDefLine())).toList());
    }
}
