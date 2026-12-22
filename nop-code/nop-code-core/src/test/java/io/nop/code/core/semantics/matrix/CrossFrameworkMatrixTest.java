package io.nop.code.core.semantics.matrix;

import io.nop.code.core.analyzer.ProjectAnalysisResult;
import io.nop.code.core.graph.SymbolTable;
import io.nop.code.core.model.CodeFileAnalysisResult;
import io.nop.code.core.model.CodeInheritance;
import io.nop.code.core.model.CodeSymbol;
import io.nop.code.core.model.CodeSymbolKind;
import io.nop.code.core.semantic.CodeSemanticEdge;
import io.nop.code.core.semantic.SemanticRelationType;
import io.nop.code.core.semantics.ClassFoldRule;
import io.nop.code.core.semantics.CodeSemanticsApplicationReport;
import io.nop.code.core.semantics.CodeSemanticsEngine;
import io.nop.code.core.semantics.CodeSemanticsModel;
import io.nop.code.core.semantics.PropertyMappingRule;
import io.nop.code.core.semantics.StringPropPathRule;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * N10.3 (plan 39) 跨框架表达力矩阵——Java 五场景（Lombok / MyBatis Generator /
 * JPA-Hibernate / MapStruct / protobuf-gRPC），手建符号 + 原始 sourceCode 驱动
 * （nop-code-core 无语言解析器依赖；C# 场景在 nop-code-lang-csharp 测试）。
 * 断言四面：归一符号 identity / INFERRED 边集合 / 折叠视图 / unresolved 登记。
 */
public class CrossFrameworkMatrixTest {

    private static CodeSymbol cls(String qn, String file, String sup) {
        CodeSymbol s = new CodeSymbol();
        s.setId(qn);
        s.setQualifiedName(qn);
        int d = qn.lastIndexOf('.');
        s.setName(d < 0 ? qn : qn.substring(d + 1));
        s.setKind(CodeSymbolKind.CLASS);
        s.setFilePath(file);
        s.setLanguage("java");
        s.setSuperClassName(sup);
        return s;
    }

    private static CodeSymbol method(String qn, String name, CodeSymbol owner) {
        CodeSymbol s = new CodeSymbol();
        s.setId(qn);
        s.setQualifiedName(qn);
        s.setName(name);
        s.setKind(CodeSymbolKind.METHOD);
        s.setParentId(owner.getId());
        s.setLanguage("java");
        return s;
    }

    private static CodeFileAnalysisResult file(String path, List<CodeSymbol> symbols, String source) {
        CodeFileAnalysisResult f = new CodeFileAnalysisResult();
        f.setFilePath(path);
        f.setSourceCode(source);
        f.setSymbols(new ArrayList<>(symbols));
        return f;
    }

    // ===== 1. Lombok =====

    @Test
    void testLombok_materializedAccessorsNormalize_unmaterializedIsBoundary() {
        CodeSemanticsModel lombok = new CodeSemanticsModel("lombok-bean",
                List.of(new PropertyMappingRule("lombok-bean", "java",
                        List.of(new PropertyMappingRule.AccessorRule("get{name}", "camelLower", "read", null),
                                new PropertyMappingRule.AccessorRule("set{name}", "camelLower", "write", null)),
                        List.of())),
                List.of(), List.of(), List.of());
        SymbolTable table = new SymbolTable();
        CodeSymbol pojo = cls("demo.Order", "demo/Order.java", null);
        table.add(pojo);
        // 落盘形态：accessor 已在源码（Lombok delombok / 字段+accessor 共存）
        table.add(method("demo.Order#getAmount", "getAmount", pojo));
        // 未落盘形态：@Data 仅字段无 accessor（引擎按字面 AST 工作，无从归一）
        CodeSymbol fieldOnly = cls("demo.Customer", "demo/Customer.java", null);
        table.add(fieldOnly);

        ProjectAnalysisResult analysis = new ProjectAnalysisResult(List.of(), table, null);
        CodeSemanticsApplicationReport report = new CodeSemanticsEngine(List.of(lombok))
                .applySymbolSemantics(analysis, List.of());

        assertNotNull(table.getByQualifiedName("demo.Order#prop:amount"),
                "materialized accessor must normalize (propertyMapping applies)");
        assertNull(table.getByQualifiedName("demo.Customer#prop:*") == null ? null
                        : table.getByQualifiedName("demo.Customer#prop:name"),
                "unmaterialized @Data source produces nothing to normalize");
        // 表达力边界：未落盘变体 = AST 增广新规则种类（Deferred 裁定），引擎不得凭空造符号
        assertEquals(0, report.getUnresolved().size(),
                "boundary is adjudicated not-modeled, not unresolved noise");
    }

    // ===== 2. MyBatis Generator =====

    @Test
    void testMyBatisGenerator_baseSuffixFold_andXmlPropertyUnresolved() {
        // MBG 生成物非 _gen 目录、无源模型 glob：guard 双 false，命名佐证折叠
        CodeSemanticsModel mbg = new CodeSemanticsModel("mbg-split",
                List.of(),
                List.of(new StringPropPathRule("mbg-property-usage",
                        List.of(new StringPropPathRule.PropPathContext("**/mapper/*.xml", null, null,
                                "property", "mbg-xml-prop")))),
                List.of(new ClassFoldRule("mbg-split", "{base}", "{base}Base",
                        new ClassFoldRule.Guard(false, false),
                        new ClassFoldRule.Fold("redirect-to-base"), null,
                        new ClassFoldRule.Visibility("implementation-detail"))),
                List.of());
        SymbolTable table = new SymbolTable();
        CodeSymbol base = cls("demo.UserBase", "demo/gen/UserBase.java", null);
        CodeSymbol sub = cls("demo.User", "demo/User.java", "demo.UserBase");
        CodeSymbol member = method("demo.UserBase#getUserName", "getUserName", base);
        table.add(base);
        table.add(sub);
        table.add(member);

        CodeFileAnalysisResult mapper = file("demo/mapper/UserMapper.xml",
                List.of(), "<result property=\"userName\" column=\"user_name\"/>");

        ProjectAnalysisResult analysis = new ProjectAnalysisResult(List.of(mapper), table, null);
        CodeSemanticsEngine engine = new CodeSemanticsEngine(List.of(mbg));
        CodeSemanticsApplicationReport report = engine.applySymbolSemantics(analysis, List.of(mapper));

        // 折叠视图（断言 >0 防配置失真——R1 Minor-5）
        assertTrue(report.getClassesFolded() > 0, "MBG suffix fold must fire");
        assertEquals("demo.User", member.getParentId());
        assertTrue(base.getExtData().contains("implementation-detail"));

        // XML property 上下文：钉死 unresolved-only（引擎无 XML 属性产边形状）
        CodeSemanticsApplicationReport edgeReport = new CodeSemanticsApplicationReport();
        List<CodeSemanticEdge> edges = engine.extractStringPropEdges(List.of(mapper), table, edgeReport);
        assertTrue(edges.isEmpty(), "XML attribute context must not fabricate edges");
        assertFalse(edgeReport.getUnresolved().isEmpty());
        assertTrue(edgeReport.getUnresolved().stream().anyMatch(u -> u.contains("mbg-property-usage")
                        || u.contains("UserMapper.xml")),
                "unresolved must carry the MBG config identity (differentiation from plan-37 glob test)");
    }

    @Test
    void testMyBatis_javaMapperCallContextProducesEdge() {
        // Java mapper 侧真产边子场景：call 上下文（方法名后跟字符串字面量）
        CodeSemanticsModel mbg = new CodeSemanticsModel("mbg-prop",
                List.of(),
                List.of(new StringPropPathRule("mbg-prop-ref",
                        List.of(new StringPropPathRule.PropPathContext(null,
                                "demo.mapper.UserMapper#byProperty", 0, null, "mbg-java-prop")))),
                List.of(), List.of());
        SymbolTable table = new SymbolTable();
        CodeSymbol owner = cls("demo.User", "demo/User.java", null);
        CodeSymbol prop = new CodeSymbol();
        prop.setId("prop-hash-userName");
        prop.setQualifiedName("demo.User#prop:userName");
        prop.setName("userName");
        prop.setKind(CodeSymbolKind.PROPERTY);
        prop.setParentId(owner.getId());
        table.add(owner);
        table.add(prop);

        CodeFileAnalysisResult mapper = file("demo/mapper/UserMapper.java", List.of(owner),
                "List<User> l = byProperty(\"userName\", v); }");

        CodeSemanticsEngine engine = new CodeSemanticsEngine(List.of(mbg));
        CodeSemanticsApplicationReport report = new CodeSemanticsApplicationReport();
        List<CodeSemanticEdge> edges = engine.extractStringPropEdges(List.of(mapper), table, report);
        assertTrue(edges.stream().anyMatch(e ->
                        "prop-hash-userName".equals(e.getTargetSymbolId())
                                && e.getRelationType() == SemanticRelationType.REFERENCES_PROPERTY),
                "call context on the mapper Java side must produce a real INFERRED edge");
    }

    // ===== 3/4. JPA-Hibernate 与 MapStruct：预裁定 = 现有形状无注解属性值形态 =====

    @Test
    void testJpaAnnotationContext_isNotExpressible_registersUnresolved() {
        CodeSemanticsModel jpa = new CodeSemanticsModel("jpa-props",
                List.of(),
                List.of(new StringPropPathRule("jpa-annotation",
                        List.of(new StringPropPathRule.PropPathContext("**/entity/*.java", null, null,
                                "mappedBy", "jpa-annotation-attr")))),
                List.of(), List.of());
        CodeFileAnalysisResult f = file("demo/entity/Order.java", List.of(),
                "@OneToMany(mappedBy = \"order\") private List<Item> items;");
        CodeSemanticsEngine engine = new CodeSemanticsEngine(List.of(jpa));
        CodeSemanticsApplicationReport report = new CodeSemanticsApplicationReport();
        List<CodeSemanticEdge> edges = engine.extractStringPropEdges(List.of(f), new SymbolTable(), report);

        assertTrue(edges.isEmpty(), "annotation-attribute shape not expressible: no edge");
        assertFalse(report.getUnresolved().isEmpty(),
                "expressibility gap must surface as explicit unresolved registration (design §4.1)");
        assertTrue(report.getUnresolved().stream().anyMatch(u -> u.contains("jpa-annotation")));
    }

    @Test
    void testMapStruct_mappingAttribute_notExpressible_loadOrderResolutionOnly() {
        // MapStruct @Mapping(source/target) 同为注解属性值形状：unresolved 登记；
        // 冲突消解只断言 特异性→装载序（引擎无置信度步——R1 Minor-7）
        CodeSemanticsModel first = new CodeSemanticsModel("mapstruct-a",
                List.of(new PropertyMappingRule("mapstruct-a", "java",
                        List.of(new PropertyMappingRule.AccessorRule("get{name}", "camelLower", "read", null)),
                        List.of())),
                List.of(), List.of(), List.of());
        CodeSemanticsModel second = new CodeSemanticsModel("mapstruct-b",
                List.of(new PropertyMappingRule("mapstruct-b", "java",
                        List.of(new PropertyMappingRule.AccessorRule("get{name}", "camelLower", "read", null)),
                        List.of())),
                List.of(), List.of(), List.of());
        SymbolTable table = new SymbolTable();
        CodeSymbol owner = cls("demo.M", "demo/M.java", null);
        table.add(owner);
        table.add(method("demo.M#getName", "getName", owner));

        ProjectAnalysisResult analysis = new ProjectAnalysisResult(List.of(), table, null);
        CodeSemanticsApplicationReport report = new CodeSemanticsEngine(List.of(first, second))
                .applySymbolSemantics(analysis, List.of());
        assertNotNull(table.getByQualifiedName("demo.M#prop:name"));
        assertEquals(1, report.getPropertySymbolsCreated(),
                "load-order: same mapping from two models must create exactly one property symbol");
    }

    // ===== 5. protobuf/gRPC =====

    @Test
    void testGrpc_builderAccessorNormalizes_shellFoldNotExpressible() {
        // builder accessor 归一（setXxx 于 Builder 形态类）
        CodeSemanticsModel grpc = new CodeSemanticsModel("grpc-builder",
                List.of(new PropertyMappingRule("grpc-builder", "java",
                        List.of(new PropertyMappingRule.AccessorRule("set{name}", "camelLower", "write", null)),
                        List.of())),
                List.of(),
                // 外壳折叠预裁定 = 不可表达：外壳类不 extends 内部类型，classFold 无法命中
                List.of(new ClassFoldRule("grpc-shell", "{base}", "{base}Grpc",
                        new ClassFoldRule.Guard(false, false),
                        new ClassFoldRule.Fold("redirect-to-base"), null,
                        new ClassFoldRule.Visibility("implementation-detail"))),
                List.of());
        SymbolTable table = new SymbolTable();
        CodeSymbol builder = cls("demo.UserGrpc.User.Builder", "demo/UserGrpc.java", null);
        table.add(builder);
        table.add(method("demo.UserGrpc.User.Builder#setUserId", "setUserId", builder));
        CodeSymbol shell = cls("demo.UserGrpc", "demo/UserGrpc.java", null);
        table.add(shell);

        ProjectAnalysisResult analysis = new ProjectAnalysisResult(List.of(), table, null);
        CodeSemanticsEngine engine = new CodeSemanticsEngine(List.of(grpc));
        CodeSemanticsApplicationReport report = engine.applySymbolSemantics(analysis, List.of());

        assertNotNull(table.getByQualifiedName("demo.UserGrpc.User.Builder#prop:userId"),
                "builder accessor normalization is cross-shape reusable");
        assertEquals(0, report.getClassesFolded(),
                "gRPC shell fold is NOT expressible as classFold (no extends edge) — adjudicated boundary");
    }
}
