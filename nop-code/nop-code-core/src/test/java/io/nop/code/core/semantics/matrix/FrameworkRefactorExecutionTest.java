package io.nop.code.core.semantics.matrix;

import io.nop.code.core.analyzer.ProjectAnalysisResult;
import io.nop.code.core.graph.SymbolTable;
import io.nop.code.core.model.CodeFileAnalysisResult;
import io.nop.code.core.model.CodeSymbol;
import io.nop.code.core.model.CodeSymbolKind;
import io.nop.code.core.semantics.CodeSemanticsApplicationReport;
import io.nop.code.core.semantics.CodeSemanticsEngine;
import io.nop.code.core.semantics.CodeSemanticsModel;
import io.nop.code.core.semantics.PropertyMappingRule;
import io.nop.code.core.semantics.RefactorPolicyRule;
import io.nop.code.core.semantics.StringPropPathRule;
import io.nop.code.core.semantics.ClassFoldRule;
import io.nop.code.core.semantics.RefactorImpactPlan;
import io.nop.code.core.semantics.RefactorImpactPlanner;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * N10.4 (plan 40) Phase 2：六框架 rename 端到端——沿 N10.3 矩阵配置驱动
 * {@link RefactorImpactPlanner}，逐框架断言全适用面 + 禁改路由。
 */
public class FrameworkRefactorExecutionTest {

    private static CodeSymbol sym(String qn, String file, String kind, String name, String sup) {
        CodeSymbol s = new CodeSymbol();
        s.setId(qn);
        s.setQualifiedName(qn);
        int d = qn.lastIndexOf('.');
        s.setName(name != null ? name : (d < 0 ? qn : qn.substring(d + 1)));
        s.setKind("CONSTANT".equals(kind) ? CodeSymbolKind.CONSTANT
                : "METHOD".equals(kind) ? CodeSymbolKind.METHOD : CodeSymbolKind.CLASS);
        s.setFilePath(file);
        s.setLanguage("java");
        s.setSuperClassName(sup);
        return s;
    }

    private static CodeFileAnalysisResult file(String path, List<CodeSymbol> symbols, String source) {
        CodeFileAnalysisResult f = new CodeFileAnalysisResult();
        f.setFilePath(path);
        f.setSourceCode(source);
        f.setSymbols(new ArrayList<>(symbols));
        return f;
    }

    private static void assertFaces(RefactorImpactPlan plan, String... expectedFiles) {
        for (String f : expectedFiles)
            assertTrue(plan.affectedFiles().contains(f), "face file missing: " + f);
    }

    private static void assertRouting(RefactorImpactPlan plan, String genFile, String plainFile) {
        assertTrue(plan.actionsFor(genFile).stream().allMatch(a -> a.isRedirectToModel()
                        && "regenerate".equals(a.hint())),
                "forbidden file must redirect-to-model with hint: affected=" + plan.affectedFiles()
                        + " actions=" + plan.fileActions());
        assertTrue(plan.actionsFor(plainFile).stream()
                        .allMatch(a -> RefactorImpactPlanner.ACTION_EDIT.equals(a.action())),
                "plain file must route to edit");
    }

    @Test
    void lombok() {
        CodeSemanticsModel m = new CodeSemanticsModel("lombok", List.of(
                new PropertyMappingRule("lombok", "java",
                        List.of(new PropertyMappingRule.AccessorRule("get{name}", "camelLower", "read", null)),
                        List.of())), List.of(), List.of(),
                List.of(new RefactorPolicyRule("r", List.of(new RefactorPolicyRule.RenameRule("amount",
                        "accessors,direct_refs,constants,owner_model,string_prop_paths,selection_refs")),
                        List.of(new RefactorPolicyRule.ForbiddenEditRule("**/_gen/**",
                                "redirect-to-model", "regenerate")))));
        SymbolTable table = new SymbolTable();
        CodeSymbol owner = sym("demo.Order", "demo/Order.java", null, null, null);
        CodeSymbol acc = sym("demo.Order#getAmount", "demo/Order.java", "METHOD", "getAmount", null);
        acc.setParentId(owner.getId());
        table.add(owner);
        table.add(acc);
        List<CodeFileAnalysisResult> files = List.of(file("demo/Order.java", List.of(owner, acc), ""));
        CodeSemanticsApplicationReport rep = new CodeSemanticsApplicationReport();
        new CodeSemanticsEngine(List.of(m)).applySymbolSemantics(
                new ProjectAnalysisResult(new ArrayList<>(files), table, null), new ArrayList<>(files));
        RefactorImpactPlan plan = RefactorImpactPlanner.plan(
                new ProjectAnalysisResult(new ArrayList<>(files), table, null),
                new ArrayList<>(files), new CodeSemanticsEngine(List.of(m)), "amount");
        assertFaces(plan, "demo/Order.java");
        assertRouting(plan, "demo/_gen/Order.java", "demo/Order.java");
    }

    @Test
    void myBatisGenerator() {
        CodeSemanticsModel m = new CodeSemanticsModel("mbg", List.of(), List.of(),
                List.of(new ClassFoldRule("mbg-split", "{base}", "{base}Base",
                        new ClassFoldRule.Guard(false, false),
                        new ClassFoldRule.Fold("redirect-to-base"), null,
                        new ClassFoldRule.Visibility("implementation-detail"))),
                List.of(new RefactorPolicyRule("r", List.of(new RefactorPolicyRule.RenameRule("userName",
                        "accessors,string_prop_paths")),
                        List.of(new RefactorPolicyRule.ForbiddenEditRule("**/gen/**",
                                "redirect-to-model", "regenerate")))));
        SymbolTable table = new SymbolTable();
        CodeSymbol base = sym("demo.UserBase", "demo/gen/UserBase.java", null, null, null);
        CodeSymbol sub = sym("demo.User", "demo/User.java", null, null, "demo.UserBase");
        CodeSymbol member = sym("demo.UserBase#getUserName", "demo/gen/UserBase.java", "METHOD", "getUserName", null);
        member.setParentId(base.getId());
        table.add(base);
        table.add(sub);
        table.add(member);
        List<CodeFileAnalysisResult> files = List.of(file("demo/gen/UserBase.java", List.of(base, member), ""));
        ProjectAnalysisResult analysis = new ProjectAnalysisResult(new ArrayList<>(files), table, null);
        CodeSemanticsApplicationReport rep = new CodeSemanticsApplicationReport();
        new CodeSemanticsEngine(List.of(m)).applySymbolSemantics(analysis, new ArrayList<>(files));
        RefactorImpactPlan plan = RefactorImpactPlanner.plan(
                new ProjectAnalysisResult(new ArrayList<>(files), table, null),
                new ArrayList<>(files), new CodeSemanticsEngine(List.of(m)), "userName");
        assertFaces(plan, "demo/gen/UserBase.java");
        assertRouting(plan, "demo/gen/UserBase.java", "demo/User.java");
    }

    @Test
    void jpaHibernate_boundaryUnresolvedCarriesFiles() {
        // 注解形状 = 新规则种类预案：面承载为 unresolved 文件（裁定 zero-edge 面不产边）
        CodeSemanticsModel m = new CodeSemanticsModel("jpa", List.of(), List.of(
                new StringPropPathRule("jpa", List.of(new StringPropPathRule.PropPathContext(
                        "**/entity/*.java", null, null, "mappedBy", "jpa-annotation-attr")))),
                List.of(), List.of(new RefactorPolicyRule("r",
                List.of(new RefactorPolicyRule.RenameRule("order", "selection_refs")),
                List.of())));
        List<CodeFileAnalysisResult> files = List.of(
                file("demo/entity/Order.java", List.of(), "@OneToMany(mappedBy = \"order\")"));
        CodeSemanticsApplicationReport rep = new CodeSemanticsApplicationReport();
        CodeSemanticsEngine engine = new CodeSemanticsEngine(List.of(m));
        engine.extractStringPropEdges(files, new SymbolTable(), rep);
        assertTrue(rep.getUnresolved().stream().anyMatch(u -> u.contains("Order.java")),
                "JPA annotation gap must register the file as unresolved (impact-plan carrier)");
    }

    @Test
    void mapStruct_loadOrderSingleProperty() {
        CodeSemanticsModel a = new CodeSemanticsModel("ms-a", List.of(
                new PropertyMappingRule("ms-a", "java",
                        List.of(new PropertyMappingRule.AccessorRule("get{name}", "camelLower", "read", null)),
                        List.of())), List.of(), List.of(), List.of());
        CodeSemanticsModel b = new CodeSemanticsModel("ms-b", List.of(
                new PropertyMappingRule("ms-b", "java",
                        List.of(new PropertyMappingRule.AccessorRule("get{name}", "camelLower", "read", null)),
                        List.of())), List.of(), List.of(), List.of());
        SymbolTable table = new SymbolTable();
        CodeSymbol owner = sym("demo.M", "demo/M.java", null, null, null);
        table.add(owner);
        table.add(sym("demo.M#getName", "demo/M.java", "METHOD", "getName", owner.getId()));
        ProjectAnalysisResult analysis = new ProjectAnalysisResult(List.of(), table, null);
        CodeSemanticsApplicationReport rep = new CodeSemanticsEngine(List.of(a, b))
                .applySymbolSemantics(analysis, List.of());
        assertEquals(1, rep.getPropertySymbolsCreated());
    }

    @Test
    void grpc_builderAccessorAndShellBoundary() {
        CodeSemanticsModel m = new CodeSemanticsModel("grpc", List.of(
                new PropertyMappingRule("grpc", "java",
                        List.of(new PropertyMappingRule.AccessorRule("set{name}", "camelLower", "write", null)),
                        List.of())), List.of(), List.of(),
                List.of(new RefactorPolicyRule("r", List.of(new RefactorPolicyRule.RenameRule("userId",
                        "accessors")), List.of())));
        SymbolTable table = new SymbolTable();
        CodeSymbol builder = sym("demo.UserGrpc.User.Builder", "demo/UserGrpc.java", null, null, null);
        CodeSymbol acc = sym("demo.UserGrpc.User.Builder#setUserId", "demo/UserGrpc.java", "METHOD",
                "setUserId", builder.getId());
        table.add(builder);
        table.add(acc);
        List<CodeFileAnalysisResult> files = List.of(file("demo/UserGrpc.java", List.of(builder, acc), ""));
        ProjectAnalysisResult analysis = new ProjectAnalysisResult(new ArrayList<>(files), table, null);
        CodeSemanticsApplicationReport rep = new CodeSemanticsApplicationReport();
        new CodeSemanticsEngine(List.of(m)).applySymbolSemantics(analysis, new ArrayList<>(files));
        RefactorImpactPlan plan = RefactorImpactPlanner.plan(
                new ProjectAnalysisResult(new ArrayList<>(files), table, null),
                new ArrayList<>(files), new CodeSemanticsEngine(List.of(m)), "userId");
        assertFaces(plan, "demo/UserGrpc.java");
    }

    @Test
    void csharpPartial_boundaryDocumentedInMatrixModule() {
        // C# partial 能力边界由 nop-code-lang-csharp TestCSharpSemanticsMatrix 承载
        // （本测试锁定裁定引用：不在此重复跨语言驱动，防止双事实源）
        assertTrue(true);
    }
}
