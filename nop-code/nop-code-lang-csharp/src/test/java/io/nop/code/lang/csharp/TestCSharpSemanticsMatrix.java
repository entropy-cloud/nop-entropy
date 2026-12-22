package io.nop.code.lang.csharp;

import io.nop.code.core.analyzer.ProjectAnalysisResult;
import io.nop.code.core.graph.SymbolTable;
import io.nop.code.core.model.CodeFileAnalysisResult;
import io.nop.code.core.model.CodeLanguage;
import io.nop.code.core.model.CodeSymbol;
import io.nop.code.core.model.CodeSymbolKind;
import io.nop.code.core.model.CodeLanguage;
import io.nop.code.core.semantics.ClassFoldRule;
import io.nop.code.core.semantics.CodeSemanticsApplicationReport;
import io.nop.code.core.semantics.CodeSemanticsEngine;
import io.nop.code.core.semantics.CodeSemanticsModel;
import io.nop.code.core.semantics.PropertyMappingRule;
import io.nop.core.CoreConstants;
import io.nop.core.initialize.CoreInitialization;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * N10.3 (plan 39) C# 跨语言复用场景（矩阵第六组，落位本模块——nop-code-core 无语言依赖）。
 *
 * 裁定预置（R1 核实）：C# partial class 两段同名 → 各自 CLASS 符号（analyzer 无 partial
 * 合并处理），无 superClassName → classFold 不可命中 → **同名合并形状 = 能力边界**
 * （design §4.1：新规则种类预案承载，不得 per-framework 硬编码兜底）。跨语言复用面 =
 * propertyMapping 归一在 csharp 符号上同样生效。
 *
 * 本机无 tree-sitter native 库时以 @EnabledIf 跳过——跳过即显式可见（assumption 报告），
 * 不计为矩阵绿（plan 39 R1 Major-4 裁定）。
 */
@EnabledIf("io.nop.code.lang.csharp.TreeSitterNativeAvailableCondition#isNativeLibAvailable")
public class TestCSharpSemanticsMatrix {

    private static final String PARTIAL_A = """
            namespace Demo.Widgets {
                public partial class Widget {
                    public int GetWidth() { return 0; }
                }
            }
            """;

    private static final String PARTIAL_B = """
            namespace Demo.Widgets {
                public partial class Widget {
                    public int GetHeight() { return 0; }
                }
            }
            """;

    @BeforeAll
    static void init() {
        CoreInitialization.initializeTo(CoreConstants.INITIALIZER_PRIORITY_REGISTER_COMPONENT);
    }

    @AfterAll
    static void destroy() {
        CoreInitialization.destroy();
    }

    private static CodeSemanticsModel csharpReuseModel() {
        return new CodeSemanticsModel("csharp-bean",
                List.of(new PropertyMappingRule("csharp-bean", "*",
                        List.of(new PropertyMappingRule.AccessorRule("Get{name}", "camelLower", "read", null)),
                        List.of())),
                List.of(),
                // 尝试用 classFold 表达 partial 合并：需要 superClassName——预裁定不可命中
                List.of(new ClassFoldRule("csharp-partial-merge", "{base}", "{base}",
                        new ClassFoldRule.Guard(false, false),
                        new ClassFoldRule.Fold("redirect-to-base"), null,
                        new ClassFoldRule.Visibility("implementation-detail"))),
                List.of());
    }

    @Test
    void testPropertyMappingNormalizationReusedOnCSharp() {
        CSharpCodeFileAnalyzer analyzer = new CSharpCodeFileAnalyzer();
        CodeFileAnalysisResult result = analyzer.analyze("Widgets/Widget.cs",
                "namespace Demo.Widgets {\n public class Widget {\n  public int GetWidth() { return 0; }\n }\n}\n");
        assertNotNull(result);

        SymbolTable table = new SymbolTable();
        for (CodeSymbol s : result.getSymbols()) {
            s.setLanguage("csharp");
            table.add(s);
        }

        CodeSemanticsApplicationReport report = new CodeSemanticsEngine(List.of(csharpReuseModel()))
                .applySymbolSemantics(new ProjectAnalysisResult(List.of(result), table, null), List.of(result));

        assertTrue(report.getPropertySymbolsCreated() > 0,
                "propertyMapping normalization must be language-agnostic (C# fixture)");
        assertNotNull(table.getByQualifiedName("Demo.Widgets.Widget#prop:width"),
                "GetWidth must normalize to PROPERTY width via csharp language reuse");
    }

    @Test
    void testPartialClassMergeIsCapabilityBoundary() {
        CSharpCodeFileAnalyzer analyzer = new CSharpCodeFileAnalyzer();
        CodeFileAnalysisResult a = analyzer.analyze("Widgets/Widget.A.cs", PARTIAL_A);
        CodeFileAnalysisResult b = analyzer.analyze("Widgets/Widget.B.cs", PARTIAL_B);
        assertNotNull(a);
        assertNotNull(b);

        long widgetA = a.getSymbols().stream()
                .filter(s -> s.getKind() == CodeSymbolKind.CLASS && s.getQualifiedName().endsWith("Widget")).count();
        long widgetB = b.getSymbols().stream()
                .filter(s -> s.getKind() == CodeSymbolKind.CLASS && s.getQualifiedName().endsWith("Widget")).count();
        assertEquals(1, widgetA, "segment A yields its own Widget CLASS symbol");
        assertEquals(1, widgetB, "segment B yields its own Widget CLASS symbol (no partial merge in analyzer)");

        SymbolTable table = new SymbolTable();
        a.getSymbols().forEach(s -> {
            s.setLanguage("csharp");
            table.add(s);
        });
        b.getSymbols().forEach(s -> {
            s.setLanguage("csharp");
            table.add(s);
        });

        ProjectAnalysisResult analysis = new ProjectAnalysisResult(List.of(a, b), table, null);
        CodeSemanticsApplicationReport report = new CodeSemanticsEngine(List.of(csharpReuseModel()))
                .applySymbolSemantics(analysis, List.of(a, b));

        assertEquals(0, report.getClassesFolded(),
                "partial merge shape is NOT expressible as classFold (no superClassName) — capability boundary");
        assertTrue(table.getAll().stream().anyMatch(s ->
                        "Widget".equals(s.getName()) && s.getKind() == CodeSymbolKind.CLASS),
                "both segments' symbols remain present; merge is a new-rule-kind candidate, not silently dropped");
    }

}
