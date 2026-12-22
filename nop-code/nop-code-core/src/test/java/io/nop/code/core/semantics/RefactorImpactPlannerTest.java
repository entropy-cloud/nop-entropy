package io.nop.code.core.semantics;

import io.nop.code.core.analyzer.ProjectAnalysisResult;
import io.nop.code.core.graph.SymbolTable;
import io.nop.code.core.model.CodeFileAnalysisResult;
import io.nop.code.core.model.CodeSymbol;
import io.nop.code.core.model.CodeSymbolKind;
import io.nop.code.core.model.CodeUsage;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * N10.4 (plan 40)：rename 影响面端到端——面完整性（accessor/直引/常量/owner 模型/
 * 字符串路径边/selection）+ 禁改面重定向（redirect-to-model + hint）。配置驱动，
 * 文件集不得硬编码。
 */
public class RefactorImpactPlannerTest {

    private static CodeSymbol cls(String qn, String file, String kind) {
        CodeSymbol s = new CodeSymbol();
        s.setId(qn);
        s.setQualifiedName(qn);
        int d = qn.lastIndexOf('.');
        s.setName(d < 0 ? qn : qn.substring(d + 1));
        s.setKind("CONSTANT".equals(kind) ? CodeSymbolKind.CONSTANT
                : "METHOD".equals(kind) ? CodeSymbolKind.METHOD : CodeSymbolKind.CLASS);
        s.setFilePath(file);
        s.setLanguage("java");
        return s;
    }

    private static CodeSemanticsModel refactorModel() {
        return new CodeSemanticsModel("nop-gen-refactor-test",
                List.of(new PropertyMappingRule("java-bean", "java",
                        List.of(new PropertyMappingRule.AccessorRule("get{name}", "camelLower", "read", null)),
                        List.of())),
                List.of(new StringPropPathRule("test-prop-usage",
                        List.of(
                                new StringPropPathRule.PropPathContext(null,
                                        "demo.Mapper#byProp", 0, null, "prop-path"),
                                new StringPropPathRule.PropPathContext("**/entity/*.java", null, null,
                                        null, "column-to-prop"),
                                new StringPropPathRule.PropPathContext("**/*.graphql", null, null,
                                        "@selection", "selection-prop")))),
                List.of(),
                List.of(new RefactorPolicyRule("nop-gen-refactor",
                        List.of(new RefactorPolicyRule.RenameRule("price",
                                "accessors,direct_refs,constants,owner_model,string_prop_paths,selection_refs")),
                        List.of(new RefactorPolicyRule.ForbiddenEditRule("**/_gen/**",
                                "redirect-to-model", "regenerate")))));
    }

    private record Fixture(ProjectAnalysisResult analysis, List<CodeFileAnalysisResult> files,
                           CodeSemanticsEngine engine) {
    }

    private static Fixture fixture() {
        SymbolTable table = new SymbolTable();
        CodeSymbol owner = cls("demo.Order", "demo/Order.java", null);
        CodeSymbol accessor = cls("demo.Order#getPrice", "demo/Order.java", "METHOD");
        accessor.setParentId(owner.getId());
        accessor.setName("getPrice");
        CodeSymbol constant = cls("demo.OrderConst", "demo/OrderConst.java", "CONSTANT");
        constant.setName("PROP_PRICE");
        table.add(owner);
        table.add(accessor);
        table.add(constant);

        List<CodeFileAnalysisResult> files = new ArrayList<>();
        CodeFileAnalysisResult fOwner = file("demo/Order.java", List.of(owner, accessor),
                "getPrice()");
        files.add(fOwner);
        // 直引面：Usage 指向 owner
        CodeFileAnalysisResult fCaller = file("demo/Caller.java", List.of(), "");
        CodeUsage usage = new CodeUsage();
        usage.setTargetQualifiedName("demo.Order");
        fCaller.setUsages(new ArrayList<>(List.of(usage)));
        files.add(fCaller);
        // owner 模型面：orm.xml 文件（经 glob 上下文 → unresolved 契约锚点）
        CodeFileAnalysisResult fModel = file("demo/model/order.orm.xml", List.of(), "");
        files.add(fModel);
        // 字符串路径边面：mapper call 上下文 + PROPERTY 符号 → INFERRED 边（source=owner）
        CodeSymbol prop = new CodeSymbol();
        prop.setId("demo.Order#prop:price");
        prop.setQualifiedName("demo.Order#prop:price");
        prop.setName("price");
        prop.setKind(CodeSymbolKind.PROPERTY);
        prop.setParentId(owner.getId());
        table.add(prop);
        CodeFileAnalysisResult fMapper = file("demo/Mapper.java", List.of(owner),
                "var x = byProp(\"price\");");
        files.add(fMapper);
        // 禁改面：_gen 下的 mapper 副本
        CodeFileAnalysisResult fGen = file("demo/_gen/Mapper.java", List.of(),
                "var y = byProp(\"price\");");
        files.add(fGen);

        return new Fixture(new ProjectAnalysisResult(files, table, null), files,
                new CodeSemanticsEngine(List.of(refactorModel())));
    }

    private static CodeFileAnalysisResult file(String path, List<CodeSymbol> symbols, String source) {
        CodeFileAnalysisResult f = new CodeFileAnalysisResult();
        f.setFilePath(path);
        f.setSourceCode(source);
        f.setSymbols(new ArrayList<>(symbols));
        return f;
    }

    @Test
    void testPlanCoversFacesAndRoutesForbiddenEdits() {
        Fixture fx = fixture();
        RefactorImpactPlan plan = RefactorImpactPlanner.plan(fx.analysis(), fx.files(), fx.engine(), "price");

        // 面完整性
        assertTrue(plan.affectedFiles().contains("demo/Order.java"), "accessor face");
        assertTrue(plan.affectedFiles().contains("demo/Caller.java"), "direct_refs face");
        assertTrue(plan.affectedFiles().contains("demo/OrderConst.java"), "constants face");
        assertTrue(plan.affectedFiles().contains("demo/model/order.orm.xml"), "owner_model face");
        assertTrue(plan.affectedFiles().contains("demo/Mapper.java"), "string_prop_paths face");

        // 禁改路由：_gen 命中 redirect-to-model + hint；其余 edit
        assertTrue(plan.actionsFor("demo/_gen/Mapper.java").stream()
                        .allMatch(a -> a.isRedirectToModel() && "regenerate".equals(a.hint())),
                "forbidden-glob hit must route to redirect-to-model with hint");
        assertTrue(plan.actionsFor("demo/Order.java").stream()
                        .allMatch(a -> RefactorImpactPlanner.ACTION_EDIT.equals(a.action())),
                "non-forbidden files route to edit");
    }

    @Test
    void testSelectionFaceZeroFaceIsAnnotated() {
        // 无 selection 命中 → 空面带 zero-face 原因（无静默跳过）
        Fixture fx = fixture();
        RefactorImpactPlan plan = RefactorImpactPlanner.plan(fx.analysis(), fx.files(), fx.engine(), "nonexistent");
        assertTrue(plan.zeroFaceReasons().containsKey("accessors"),
                "empty faces must carry explicit zero-face reasons");
    }
}
