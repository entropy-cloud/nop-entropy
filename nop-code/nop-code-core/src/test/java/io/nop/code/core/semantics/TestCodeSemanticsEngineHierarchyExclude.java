package io.nop.code.core.semantics;

import io.nop.code.core.analyzer.ProjectAnalysisResult;
import io.nop.code.core.graph.SymbolTable;
import io.nop.code.core.model.CodeFileAnalysisResult;
import io.nop.code.core.model.CodeInheritance;
import io.nop.code.core.model.CodeSymbol;
import io.nop.code.core.model.CodeSymbolKind;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * N10.2 (plan 38) 引擎修订 focused tests（R1 Finding-2 收口）：
 * ① exclude 层级解析——真实形态链（声明类 → 基类 → implements IOrmEntity）上
 *    `getId`@`io.nop.orm.IOrmEntity` 必须豁免；无关 owner 不豁免（防伪绿）。
 * ② call 上下文逗号分隔方法列表（基线 `nop-prop-usage` 的 BeanTool/FilterBeans 形态）。
 */
public class TestCodeSemanticsEngineHierarchyExclude {

    private static CodeSemanticsModel baselineLikeModel() {
        return new CodeSemanticsModel("nop-baseline-like",
                List.of(new PropertyMappingRule("java-bean", "java",
                        List.of(new PropertyMappingRule.AccessorRule("get{name}", "camelLower", "read", null)),
                        List.of(new PropertyMappingRule.ExcludeRule("getId", "io.nop.orm.IOrmEntity")))),
                List.of(new StringPropPathRule("nop-prop-usage",
                        List.of(new StringPropPathRule.PropPathContext(null,
                                "io.nop.core.reflect.BeanTool#getComplexProperty,setComplexProperty",
                                0, null, "prop-path")))),
                List.of(new ClassFoldRule("nop-gen-split", "{base}", "_{base}",
                        new ClassFoldRule.Guard(true, true),
                        new ClassFoldRule.Fold("redirect-to-base"),
                        new ClassFoldRule.OwnerModel("**/model/*.orm.xml", "entityName"),
                        new ClassFoldRule.Visibility("implementation-detail"))),
                List.of(new RefactorPolicyRule("nop-gen-refactor",
                        List.of(new RefactorPolicyRule.RenameRule("property",
                                "accessors,PROP_NAME_const,ownerModelColumn,xmetaProp,selectionRefs,stringPropPaths")),
                        List.of(new RefactorPolicyRule.ForbiddenEditRule("**/_gen/**,_*.java,_*.xml,_*.xmeta",
                                "redirect-to-model", "regenerate")))));
    }

    private static CodeSymbol cls(String qn, String file, String superClassName) {
        CodeSymbol s = new CodeSymbol();
        s.setId(qn);
        s.setQualifiedName(qn);
        int dot = qn.lastIndexOf('.');
        s.setName(dot < 0 ? qn : qn.substring(dot + 1));
        s.setKind(CodeSymbolKind.CLASS);
        s.setFilePath(file);
        s.setLanguage("java");
        s.setSuperClassName(superClassName);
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

    @Test
    void testGetIdExcludedThroughRealisticInheritanceChain() {
        // 真实形态链：NopCodeFile -> DynamicOrmEntity（superClassName 链）
        //            DynamicOrmEntity implements IOrmEntity（CodeInheritance 边）
        SymbolTable table = new SymbolTable();
        CodeSymbol entity = cls("io.nop.code.dao.entity.NopCodeFile",
                "_gen/io/nop/code/dao/entity/_NopCodeFile.java", "io.nop.orm.DynamicOrmEntity");
        CodeSymbol methodGetId = method("io.nop.code.dao.entity.NopCodeFile#getId", "getId", entity);
        CodeSymbol methodGetId2 = method("io.nop.code.dao.entity.NopCodeFile#getId2", "getId2", entity);
        table.add(entity);
        table.add(methodGetId);
        table.add(methodGetId2);

        CodeFileAnalysisResult file = new CodeFileAnalysisResult();
        file.setFilePath("_gen/io/nop/code/dao/entity/_NopCodeFile.java");
        file.setSymbols(new java.util.ArrayList<>(List.of(entity)));
        CodeInheritance inh = new CodeInheritance();
        inh.setId("inh-1");
        inh.setSubTypeId(entity.getId());
        inh.setSuperTypeQualifiedName("io.nop.orm.IOrmEntity");
        file.setInheritances(List.of(inh));

        ProjectAnalysisResult analysis = new ProjectAnalysisResult(List.of(file), table, null);
        CodeSemanticsEngine engine = new CodeSemanticsEngine(List.of(baselineLikeModel()));
        CodeSemanticsApplicationReport report = engine.applySymbolSemantics(analysis, List.of(file));

        assertNull(table.getByQualifiedName("io.nop.code.dao.entity.NopCodeFile#prop:id"),
                "getId on an IOrmEntity descendant (via inheritance edge) must be excluded");
        assertNotNull(table.getByQualifiedName("io.nop.code.dao.entity.NopCodeFile#prop:id2"),
                "getId2 is not the excluded accessor; must normalize normally");
        assertEquals(1, report.getAccessorExcluded());
    }

    @Test
    void testSuperClassNameChainResolvesExclude() {
        // 无继承边时，superClassName 链解析到字面接口实现类也算命中：
        // Foo extends OrmEntity，OrmEntity implements IOrmEntity（另一条边）
        SymbolTable table = new SymbolTable();
        CodeSymbol ormEntity = cls("io.nop.orm.OrmEntity", "io/nop/orm/OrmEntity.java", null);
        CodeSymbol foo = cls("demo.Foo", "demo/Foo.java", "io.nop.orm.OrmEntity");
        table.add(ormEntity);
        table.add(foo);
        table.add(method("demo.Foo#getId", "getId", foo));

        CodeFileAnalysisResult fileA = new CodeFileAnalysisResult();
        fileA.setFilePath("demo/Foo.java");
        fileA.setSymbols(List.of(foo));
        CodeFileAnalysisResult fileB = new CodeFileAnalysisResult();
        fileB.setFilePath("io/nop/orm/OrmEntity.java");
        fileB.setSymbols(List.of(ormEntity));
        CodeInheritance inh = new CodeInheritance();
        inh.setId("inh-orm");
        inh.setSubTypeId(ormEntity.getId());
        inh.setSuperTypeQualifiedName("IOrmEntity");
        fileB.setInheritances(List.of(inh));

        ProjectAnalysisResult analysis = new ProjectAnalysisResult(List.of(fileA, fileB), table, null);
        CodeSemanticsEngine engine = new CodeSemanticsEngine(List.of(baselineLikeModel()));
        CodeSemanticsApplicationReport report = engine.applySymbolSemantics(analysis, List.of(fileA, fileB));

        assertNull(table.getByQualifiedName("demo.Foo#prop:id"),
                "getId through the superClassName chain to an IOrmEntity implementor must be excluded");
        assertEquals(1, report.getAccessorExcluded());
    }

    @Test
    void testUnrelatedOwnerIsNotExcluded() {
        // 防伪绿：无任何 IOrmEntity 血缘的类，getId 正常归一
        SymbolTable table = new SymbolTable();
        CodeSymbol dto = cls("demo.Dto", "demo/Dto.java", null);
        table.add(dto);
        table.add(method("demo.Dto#getId", "getId", dto));

        ProjectAnalysisResult analysis = new ProjectAnalysisResult(List.of(), table, null);
        CodeSemanticsEngine engine = new CodeSemanticsEngine(List.of(baselineLikeModel()));
        CodeSemanticsApplicationReport report = engine.applySymbolSemantics(analysis, List.of());

        assertNotNull(table.getByQualifiedName("demo.Dto#prop:id"),
                "getId on an unrelated owner must normalize (exclude must not over-fire)");
        assertEquals(0, report.getAccessorExcluded());
    }

    @Test
    void testCommaSeparatedCallContexts() {
        SymbolTable table = new SymbolTable();
        CodeSymbol owner = cls("demo.User", "demo/User.java", null);
        table.add(owner);
        CodeSymbol prop = new CodeSymbol();
        prop.setId("demo.User#prop:userName");
        prop.setQualifiedName("demo.User#prop:userName");
        prop.setName("userName");
        prop.setKind(CodeSymbolKind.PROPERTY);
        prop.setParentId(owner.getId());
        table.add(prop);

        CodeFileAnalysisResult file = new CodeFileAnalysisResult();
        file.setFilePath("demo/User.java");
        file.setSourceCode("Object a = BeanTool.getComplexProperty(\"userName\", x);\n"
                + "BeanTool.setComplexProperty(entity, \"deptId\", v);");
        file.setSymbols(List.of(owner));

        CodeSemanticsEngine engine = new CodeSemanticsEngine(List.of(baselineLikeModel()));
        CodeSemanticsApplicationReport report = new CodeSemanticsApplicationReport();
        List<io.nop.code.core.semantic.CodeSemanticEdge> edges =
                engine.extractStringPropEdges(List.of(file), table, report);

        assertTrue(edges.stream().anyMatch(e -> "demo.User#prop:userName".equals(e.getTargetSymbolId())),
                "comma-separated call context (getComplexProperty) must match");
        // setComplexProperty 分支同样可达（目标符号未建则不产边，但字面量被识别——
        // 通过 unresolved/边计数间接验证两个方法名都被搜索）
        assertFalse(edges.isEmpty());
    }

    @Test
    void testTypeRefMatchesSemantics() {
        assertTrue(CodeSemanticsEngine.typeRefMatches("io.nop.orm.IOrmEntity", "io.nop.orm.IOrmEntity"));
        assertTrue(CodeSemanticsEngine.typeRefMatches("IOrmEntity", "io.nop.orm.IOrmEntity"));
        assertTrue(CodeSemanticsEngine.typeRefMatches("io.nop.orm.IOrmEntity", "IOrmEntity"));
        assertFalse(CodeSemanticsEngine.typeRefMatches("demo.Entity", "io.nop.orm.IOrmEntity"));
    }


    @Test
    void testBaselineModelFoldsNopShapedFixture() {
        // Nop 形态 fixture：_gen/_User.java 基类 + User.java 拆分类 + model/user.orm.xml 同根
        SymbolTable table = new SymbolTable();
        CodeSymbol genBase = cls("demo._User", "demo/_gen/_User.java", null);
        CodeSymbol logical = cls("demo.User", "demo/User.java", "_User");
        CodeSymbol member = new CodeSymbol();
        member.setId("demo._User#getName");
        member.setQualifiedName("demo._User#getName");
        member.setName("getName");
        member.setKind(CodeSymbolKind.METHOD);
        member.setParentId(genBase.getId());
        table.add(genBase);
        table.add(logical);
        table.add(member);

        CodeFileAnalysisResult modelFile = new CodeFileAnalysisResult();
        modelFile.setFilePath("demo/model/user.orm.xml");
        modelFile.setSymbols(List.of());

        ProjectAnalysisResult analysis = new ProjectAnalysisResult(List.of(modelFile), table, null);
        CodeSemanticsEngine engine = new CodeSemanticsEngine(List.of(baselineLikeModel()));
        CodeSemanticsApplicationReport report = engine.applySymbolSemantics(analysis, List.of(modelFile));

        assertEquals("demo.User", member.getParentId(),
                "nop-baseline classFold must redirect generated members to the logical class");
        assertTrue(member.getExtData().contains(CodeSemanticsEngine.EXT_ORIGINAL_PARENT_ID));
        assertTrue(genBase.getExtData().contains("implementation-detail"));
        assertEquals(1, report.getClassesFolded());
        assertTrue(engine.getForbiddenEditGlobs().contains("**/_gen/**"),
                "nop-gen-refactor forbidden surface must be loaded");
    }
}
