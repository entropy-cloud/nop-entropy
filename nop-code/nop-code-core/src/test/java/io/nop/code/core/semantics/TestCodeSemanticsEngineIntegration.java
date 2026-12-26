package io.nop.code.core.semantics;

import io.nop.code.core.adapter.LanguageAdapterRegistry;
import io.nop.code.core.analyzer.ICodeFileAnalyzer;
import io.nop.code.core.analyzer.ILanguageAdapter;
import io.nop.code.core.analyzer.ProjectAnalysisResult;
import io.nop.code.core.analyzer.ProjectAnalyzer;
import io.nop.code.core.graph.SymbolTable;
import io.nop.code.core.model.CodeFileAnalysisResult;
import io.nop.code.core.model.CodeLanguage;
import io.nop.code.core.model.CodeSymbol;
import io.nop.code.core.model.CodeSymbolKind;
import io.nop.code.core.model.EdgeProvenance;
import io.nop.code.core.semantic.CodeSemanticEdge;
import io.nop.code.core.semantic.EdgeConfidence;
import io.nop.code.core.semantic.SemanticRelationType;
import io.nop.commons.util.FileHelper;
import io.nop.commons.util.StringHelper;
import io.nop.core.initialize.CoreInitialization;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 2 proofs (plan 37): the four rule families of the code-semantics engine,
 * the triple-corroboration fold guards, and both integration points of
 * {@code ProjectAnalyzer} (extractor edge path + Result post-processing),
 * verified end to end on a fixture project (full VFS path + streaming path).
 */
public class TestCodeSemanticsEngineIntegration {

    @TempDir
    Path tempDir;

    @BeforeAll
    static void init() {
        CoreInitialization.initialize();
    }

    @AfterAll
    static void destroy() {
        CoreInitialization.destroy();
    }

    public static CodeSemanticsModel fixtureModel() {
        return new CodeSemanticsModel("test-fixture",
                List.of(new PropertyMappingRule("fixture-bean", "java",
                        List.of(new PropertyMappingRule.AccessorRule("get{name}", "camelLower", "read", null),
                                new PropertyMappingRule.AccessorRule("set{name}", "camelLower", "write", null),
                                new PropertyMappingRule.AccessorRule("is{name}", "camelLower", "read", "boolean")),
                        List.of(new PropertyMappingRule.ExcludeRule("getId", "io.nop.dao.api.IOrmEntity")))),
                List.of(new StringPropPathRule("fixture-prop-usage",
                        List.of(new StringPropPathRule.PropPathContext("**/*.xmeta", null, null, null, "schema-prop-ref"),
                                new StringPropPathRule.PropPathContext(null,
                                        "io.nop.core.reflect.BeanTool#getComplexProperty", 0, null, "prop-path")))),
                List.of(new ClassFoldRule("fixture-gen-split", "{base}", "_{base}",
                        new ClassFoldRule.Guard(true, true),
                        new ClassFoldRule.Fold("redirect-to-base"),
                        new ClassFoldRule.OwnerModel("**/model/*.orm.xml", "entityName"),
                        new ClassFoldRule.Visibility("implementation-detail"))),
                List.of(new RefactorPolicyRule("fixture-refactor",
                        List.of(new RefactorPolicyRule.RenameRule("property",
                                "accessors,ownerModelColumn,stringPropPaths")),
                        List.of(new RefactorPolicyRule.ForbiddenEditRule("**/_gen/**,_*.java",
                                "redirect-to-model", "regenerate")))));
    }

    // ---- engine-level: propertyMapping + excludes ----

    @Test
    void testPropertyMappingCreatesPropertySymbols() {
        SymbolTable table = new SymbolTable();
        CodeSymbol owner = classSymbol("demo.User", "demo/User.java", null);
        table.add(owner);
        table.add(methodSymbol("demo.User#getName", "getName", owner));
        table.add(methodSymbol("demo.User#setName", "setName", owner));

        ProjectAnalysisResult analysis = analysisOf(table, List.of());
        CodeSemanticsEngine engine = new CodeSemanticsEngine(List.of(fixtureModel()));
        CodeSemanticsApplicationReport report = engine.applySymbolSemantics(analysis, List.of());

        CodeSymbol prop = analysis.getGlobalSymbolTable().getByQualifiedName("demo.User#prop:name");
        assertNotNull(prop, "accessor get/set must normalize to one PROPERTY symbol");
        assertEquals(CodeSymbolKind.PROPERTY, prop.getKind());
        assertEquals("name", prop.getName());
        assertEquals(owner.getId(), prop.getParentId());
        assertTrue(prop.getExtData().contains("fixture-bean"));
        // set accessor must not create a second property symbol (accessor is not a key)
        assertEquals(1, report.getPropertySymbolsCreated());
    }

    @Test
    void testExcludedAccessorStaysIndependent() {
        // exclude 按 owner 匹配：仅命中声明 owner 的访问器被豁免
        CodeSemanticsModel model = new CodeSemanticsModel("test-exclude",
                List.of(new PropertyMappingRule("exclude-owner", "java",
                        List.of(new PropertyMappingRule.AccessorRule("get{name}", "camelLower", "read", null)),
                        List.of(new PropertyMappingRule.ExcludeRule("getId", "demo.Entity")))),
                List.of(), List.of(), List.of());
        SymbolTable table = new SymbolTable();
        CodeSymbol owner = classSymbol("demo.Entity", "demo/Entity.java", null);
        table.add(owner);
        table.add(methodSymbol("demo.Entity#getId", "getId", owner));

        ProjectAnalysisResult analysis = analysisOf(table, List.of());
        CodeSemanticsEngine engine = new CodeSemanticsEngine(List.of(model));
        CodeSemanticsApplicationReport report = engine.applySymbolSemantics(analysis, List.of());

        assertNull(analysis.getGlobalSymbolTable().getByQualifiedName("demo.Entity#prop:id"),
                "excluded accessor (getId on declared owner) must stay independent");
        assertEquals(1, report.getAccessorExcluded());
    }

    // ---- engine-level: classFold triple corroboration ----

    @Test
    void testClassFoldUnderTripleCorroboration() {
        SymbolTable table = new SymbolTable();
        CodeSymbol genBase = classSymbol("demo._User", "_gen/demo/_User.java", null);
        genBase.setSuperClassName(null);
        CodeSymbol logical = classSymbol("demo.User", "demo/User.java", null);
        logical.setSuperClassName("_User");
        CodeSymbol member = new CodeSymbol();
        member.setId("demo._User#getName");
        member.setQualifiedName("demo._User#getName");
        member.setName("getName");
        member.setKind(CodeSymbolKind.METHOD);
        member.setParentId(genBase.getId());
        table.add(genBase);
        table.add(logical);
        table.add(member);

        // 佐证之三：源模型文件存在
        CodeFileAnalysisResult modelFile = new CodeFileAnalysisResult();
        modelFile.setFilePath("demo/model/user.orm.xml");
        modelFile.setSymbols(List.of());

        ProjectAnalysisResult analysis = analysisOf(table, List.of(modelFile));
        CodeSemanticsEngine engine = new CodeSemanticsEngine(List.of(fixtureModel()));
        CodeSemanticsApplicationReport report = engine.applySymbolSemantics(analysis, List.of(modelFile));

        assertEquals("demo.User", member.getParentId(),
                "folded member must be redirected to the logical class");
        assertTrue(member.getExtData().contains(CodeSemanticsEngine.EXT_ORIGINAL_PARENT_ID),
                "original parentId must be preserved in extData for audit");
        assertTrue(genBase.getExtData().contains("implementation-detail"),
                "generated base must be marked implementation-detail");
        // 折叠阶段同时重定向两个归属符号：源码 member + propertyMapping 阶段在生成类下
        // 归一出的 PROPERTY 符号（owner=genBase）——两者都必须落到逻辑类
        assertEquals(1, report.getClassesFolded());
        assertEquals(2, report.getMembersRedirected());
    }

    @Test
    void testReverseDerivationAndHandwrittenUnderscoreDoNotFold() {
        SymbolTable table = new SymbolTable();
        // 反向派生：_UserEx extends User —— 命名约定不成立，不折叠
        CodeSymbol reverse = classSymbol("demo._UserEx", "demo/_UserEx.java", null);
        reverse.setSuperClassName("User");
        CodeSymbol user = classSymbol("demo.User", "demo/User.java", null);
        // 手写 _ 前缀基类：不在 _gen 目录，佐证之二不成立，不折叠
        CodeSymbol handwrittenBase = classSymbol("demo._Foo", "demo/_Foo.java", null);
        CodeSymbol sub = classSymbol("demo.Foo", "demo/Foo.java", null);
        sub.setSuperClassName("_Foo");
        table.add(reverse);
        table.add(user);
        table.add(handwrittenBase);
        table.add(sub);

        CodeFileAnalysisResult modelFile = new CodeFileAnalysisResult();
        modelFile.setFilePath("demo/model/foo.orm.xml");
        modelFile.setSymbols(List.of());

        ProjectAnalysisResult analysis = analysisOf(table, List.of(modelFile));
        CodeSemanticsEngine engine = new CodeSemanticsEngine(List.of(fixtureModel()));
        CodeSemanticsApplicationReport report = engine.applySymbolSemantics(analysis, List.of(modelFile));

        assertEquals(0, report.getClassesFolded(),
                "reverse derivation and handwritten _ classes must not fold");
        assertEquals(0, report.getMembersRedirected());
    }

    // ---- stringPropPath: call context edges + glob unresolved ----

    @Test
    void testStringPropPathCallContextProducesInferredEdge() {
        SymbolTable table = new SymbolTable();
        CodeSymbol owner = classSymbol("demo.User", "demo/User.java", null);
        table.add(owner);
        // 预置 PROPERTY 符号（模拟归一已发生）
        CodeSymbol prop = new CodeSymbol();
        prop.setId("demo.User#prop:userName");
        prop.setQualifiedName("demo.User#prop:userName");
        prop.setName("userName");
        prop.setKind(CodeSymbolKind.PROPERTY);
        prop.setParentId(owner.getId());
        table.add(prop);

        CodeFileAnalysisResult file = new CodeFileAnalysisResult();
        file.setFilePath("demo/User.java");
        file.setSourceCode("Object v = BeanTool.getComplexProperty(\"userName\", entity);");
        CodeSymbol fileClass = classSymbol("demo.User", "demo/User.java", null);
        file.setSymbols(List.of(fileClass));

        CodeSemanticsEngine engine = new CodeSemanticsEngine(List.of(fixtureModel()));
        CodeSemanticsApplicationReport report = new CodeSemanticsApplicationReport();
        List<CodeSemanticEdge> edges = engine.extractStringPropEdges(List.of(file), table, report);

        assertEquals(1, edges.size(), "call context literal must produce one property-reference edge");
        CodeSemanticEdge edge = edges.get(0);
        assertEquals(SemanticRelationType.REFERENCES_PROPERTY, edge.getRelationType());
        assertEquals(EdgeConfidence.INFERRED, edge.getConfidence());
        assertEquals(EdgeProvenance.FRAMEWORK_INFERENCE, edge.getProvenance());
        assertEquals("demo.User#prop:userName", edge.getTargetSymbolId());
        assertTrue(report.getUnresolved().stream()
                        .noneMatch(u -> u.contains("User.java")),
                "call context must resolve deterministically, not register unresolved");
    }

    @Test
    void testGlobContextRegistersUnresolvedNotSilent() {
        CodeFileAnalysisResult file = new CodeFileAnalysisResult();
        file.setFilePath("demo/User.xmeta");
        file.setSourceCode("<prop name=\"userName\"/>");

        CodeSemanticsEngine engine = new CodeSemanticsEngine(List.of(fixtureModel()));
        CodeSemanticsApplicationReport report = new CodeSemanticsApplicationReport();
        List<CodeSemanticEdge> edges = engine.extractStringPropEdges(List.of(file), new SymbolTable(), report);

        assertTrue(edges.isEmpty(), "glob context has no deterministic owner; no edge");
        assertFalse(report.getUnresolved().isEmpty(),
                "unresolved must be registered explicitly, not silently dropped");
    }

    // ---- refactorPolicy query surface ----

    @Test
    void testRefactorPolicyQueries() {
        CodeSemanticsEngine engine = new CodeSemanticsEngine(List.of(fixtureModel()));
        List<String> globs = engine.getForbiddenEditGlobs();
        assertTrue(globs.contains("**/_gen/**"));
        assertTrue(globs.contains("_*.java"));
        assertEquals(List.of("accessors", "ownerModelColumn", "stringPropPaths"),
                engine.getRenamePropagateTargets("property"));
    }

    // ---- integration point ② + ① end-to-end: ProjectAnalyzer wiring (full + streaming) ----

    @Test
    void testProjectAnalyzerWiringEndToEnd() throws IOException {
        Path modelDir = tempDir.resolve("model");
        Files.createDirectories(modelDir);
        Files.writeString(modelDir.resolve("user.orm.xml"), "<entity name=\"User\"/>");

        Path genDir = tempDir.resolve("_gen");
        Files.createDirectories(genDir);
        Files.writeString(genDir.resolve("_User.java"), "class _User {}");

        Files.writeString(tempDir.resolve("User.java"),
                "class User { String getName() { return BeanTool.getComplexProperty(\"name\", this); } }");

        LanguageAdapterRegistry registry = new LanguageAdapterRegistry();
        registry.registerAdapter(new FixtureAdapter());

        CodeSemanticsEngine engine = new CodeSemanticsEngine(List.of(fixtureModel()));
        ProjectAnalyzer analyzer = new ProjectAnalyzer(registry);
        analyzer.setCodeSemanticsEngine(engine);
        // 集成点 ①：extractor 通道
        analyzer.registerSemanticExtractor(new CodeSemanticsPropPathExtractor(engine));

        ProjectAnalysisResult result = analyzer.analyzeProject(FileHelper.getFileUrl(tempDir.toFile()));

        // 接线验证（集成点 ②）：PROPERTY 符号真实出现在分析输出中
        assertNotNull(result.getGlobalSymbolTable().getByQualifiedName("User#prop:name"),
                "engine must be invoked at runtime: PROPERTY symbol must exist in the analysis output");
        // 集成点 ①：INFERRED REFERENCES_PROPERTY 边进入 semanticEdges
        boolean hasPropEdge = result.getSemanticEdges().stream()
                .anyMatch(e -> e.getRelationType() == SemanticRelationType.REFERENCES_PROPERTY
                        && e.getProvenance() == EdgeProvenance.FRAMEWORK_INFERENCE);
        assertTrue(hasPropEdge, "extractor channel must deliver REFERENCES_PROPERTY edges");
    }

    @Test
    void testStreamingPathWiring() throws IOException {
        Files.writeString(tempDir.resolve("Thing.java"), "class Thing { String getValue() { return null; } }");

        LanguageAdapterRegistry registry = new LanguageAdapterRegistry();
        registry.registerAdapter(new FixtureAdapter());

        CodeSemanticsEngine engine = new CodeSemanticsEngine(List.of(fixtureModel()));
        ProjectAnalyzer analyzer = new ProjectAnalyzer(registry);
        analyzer.setCodeSemanticsEngine(engine);

        ProjectAnalysisResult result = analyzer.analyzeProject(
                FileHelper.getFileUrl(tempDir.toFile()), java.util.Collections.emptySet());

        assertNotNull(result.getGlobalSymbolTable().getByQualifiedName("Thing#prop:value"),
                "streaming path must apply code-semantics too");
    }

    // ---- fixture analyzer: emits class + accessor methods + gen class per file ----

    private static final class FixtureAdapter implements ILanguageAdapter {
        private final ICodeFileAnalyzer analyzer = new FixtureAnalyzer();

        @Override
        public CodeLanguage getLanguage() {
            return CodeLanguage.JAVA;
        }

        @Override
        public ICodeFileAnalyzer getFileAnalyzer() {
            return analyzer;
        }

        @Override
        public List<String> getFileExtensions() {
            return Collections.singletonList(".java");
        }

        @Override
        public List<String> getExcludePatterns() {
            return Collections.emptyList();
        }
    }

    private static final class FixtureAnalyzer implements ICodeFileAnalyzer {
        @Override
        public CodeLanguage getLanguage() {
            return CodeLanguage.JAVA;
        }

        @Override
        public CodeFileAnalysisResult analyze(String filePath, String sourceCode) {
            CodeFileAnalysisResult result = new CodeFileAnalysisResult();
            result.setFilePath(filePath);
            result.setLanguage(CodeLanguage.JAVA);
            result.setLineCount(sourceCode.split("\n").length);
            result.setSourceCode(sourceCode);
            List<CodeSymbol> symbols = new ArrayList<>();
            String className = extractClassName(sourceCode);
            if (className != null) {
                String qn = className.startsWith("_") || filePath.contains("_gen")
                        ? className : className;
                CodeSymbol cls = classSymbol(qn, filePath, null);
                if (sourceCode.contains(" extends ")) {
                    int idx = sourceCode.indexOf(" extends ") + " extends ".length();
                    int end = idx;
                    while (end < sourceCode.length() && Character.isJavaIdentifierPart(sourceCode.charAt(end)))
                        end++;
                    cls.setSuperClassName(sourceCode.substring(idx, end));
                }
                symbols.add(cls);
                // accessor methods
                for (String accessor : new String[]{"getName", "setName", "isFlag", "getValue", "getId"}) {
                    if (sourceCode.contains(accessor + "(")) {
                        CodeSymbol m = new CodeSymbol();
                        m.setId(className + "#" + accessor);
                        m.setQualifiedName(className + "#" + accessor);
                        m.setName(accessor);
                        m.setKind(CodeSymbolKind.METHOD);
                        m.setParentId(cls.getId());
                        m.setLanguage("java");
                        symbols.add(m);
                    }
                }
            }
            result.setSymbols(symbols);
            result.setCalls(new ArrayList<>());
            return result;
        }

        private String extractClassName(String source) {
            int idx = source.indexOf("class ");
            if (idx < 0)
                return null;
            String rest = source.substring(idx + "class ".length()).trim();
            int end = 0;
            while (end < rest.length() && (Character.isJavaIdentifierPart(rest.charAt(end))))
                end++;
            return end == 0 ? null : rest.substring(0, end);
        }

        @Override
        public List<String> getFileExtensions() {
            return Collections.singletonList(".java");
        }
    }

    // ---- helpers ----

    private static CodeSymbol classSymbol(String qualifiedName, String filePath, String id) {
        CodeSymbol symbol = new CodeSymbol();
        symbol.setId(id != null ? id : qualifiedName);
        symbol.setQualifiedName(qualifiedName);
        int dot = qualifiedName.lastIndexOf('.');
        symbol.setName(dot < 0 ? qualifiedName : qualifiedName.substring(dot + 1));
        symbol.setKind(CodeSymbolKind.CLASS);
        symbol.setFilePath(filePath);
        symbol.setLanguage("java");
        return symbol;
    }

    private static CodeSymbol methodSymbol(String qualifiedName, String name, CodeSymbol owner) {
        CodeSymbol symbol = new CodeSymbol();
        symbol.setId(qualifiedName);
        symbol.setQualifiedName(qualifiedName);
        symbol.setName(name);
        symbol.setKind(CodeSymbolKind.METHOD);
        symbol.setParentId(owner.getId());
        symbol.setLanguage("java");
        return symbol;
    }

    private static ProjectAnalysisResult analysisOf(SymbolTable table, List<CodeFileAnalysisResult> files) {
        return new ProjectAnalysisResult(new ArrayList<>(files), table, null);
    }
}
