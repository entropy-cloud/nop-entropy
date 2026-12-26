package io.nop.code.lang.java.analyzer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.Modifier;
import com.github.javaparser.ast.body.AnnotationDeclaration;
import com.github.javaparser.ast.body.AnnotationMemberDeclaration;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.EnumConstantDeclaration;
import com.github.javaparser.ast.body.EnumDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.RecordDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.AssignExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.comments.JavadocComment;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.NormalAnnotationExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.github.javaparser.ast.nodeTypes.NodeWithAnnotations;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.ast.visitor.VoidVisitorAdapter;
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration;
import com.github.javaparser.symbolsolver.JavaSymbolSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;

import io.nop.api.core.util.SourceLocation;
import io.nop.code.core.analyzer.CodeAnalysisContext;
import io.nop.code.core.analyzer.ICodeFileAnalyzer;
import io.nop.code.core.analyzer.KnownTypeFilter;
import io.nop.code.core.model.CodeAccessModifier;
import io.nop.code.core.model.CodeAnnotationUsage;
import io.nop.code.core.model.EdgeProvenance;
import io.nop.code.core.model.CodeFileAnalysisResult;
import io.nop.code.core.model.CodeInheritance;
import io.nop.code.core.model.CodeLanguage;
import io.nop.code.core.model.CodeMethodCall;
import io.nop.code.core.model.CodeRelationType;
import io.nop.code.core.model.CodeRouteInfo;
import io.nop.code.core.model.CodeSymbol;
import io.nop.code.core.model.CodeUsage;
import io.nop.code.core.model.CodeUsageKind;
import io.nop.code.core.identity.JvmNames;
import io.nop.code.core.identity.SymbolIds;
import io.nop.code.core.identity.SymbolKey;
import io.nop.code.core.identity.SymbolKeyBuilder;
import io.nop.code.core.model.CodeUnresolvedRef;
import io.nop.code.core.model.CodeSymbolKind;
import io.nop.core.lang.json.JsonTool;
/**
 * Java文件分析器
 * 使用JavaParser解析Java源代码，提取符号信息、引用关系等
 * 支持符号解析，可获取方法调用的全限定名
 * 直接输出Code*模型，无需转换层
 */
public class JavaFileAnalyzer implements ICodeFileAnalyzer {

    private static final Logger LOG = LoggerFactory.getLogger(JavaFileAnalyzer.class);

    private final CombinedTypeSolver typeSolver;

    /** 包住 typeSolver 的串行化入口（构造时即建立；源码根可后置注册）。 */
    private final SerializedTypeSolver typeSolverResolver;

    /** 已注册源码根计数（addSourceRoot 维护；接线检查与测试用）。 */
    private volatile int sourceRootsRegistered;

    private final ParserConfiguration parserConfiguration;

    private MethodCallFilter methodCallFilter = MethodCallFilter.createDefault();

    // N5.2: framework route knowledge is externalized; the Spring convention is the
    // behavior-preserving default and can be replaced via setRouteConvention.
    private io.nop.code.lang.java.convention.IFrameworkRouteConvention routeConvention =
            new io.nop.code.lang.java.convention.SpringFrameworkRouteConvention();

    public void setRouteConvention(io.nop.code.lang.java.convention.IFrameworkRouteConvention routeConvention) {
        this.routeConvention = routeConvention;
    }

    private boolean enableSymbolResolution = true;

    public JavaFileAnalyzer() {
        this.typeSolver = new CombinedTypeSolver();
        this.typeSolver.add(new ReflectionTypeSolver(true));
        // 项目源码根注册点：ReflectionTypeSolver 看不到被索引项目自身的类型，跨类方法调用的
        // calleeQualifiedName 因此整层缺失（只有同类隐式调用的兜底）。源码根经 addSourceRoot
        // 进入 CombinedTypeSolver；整链经 SerializedTypeSolver 串行（javaparser 求解器/缓存
        // 非线程安全），文件级 analyze 并发契约不变（TestJavaFileAnalyzerConcurrent）。
        this.typeSolverResolver = new SerializedTypeSolver(this.typeSolver);
        JavaSymbolSolver symbolSolver = new JavaSymbolSolver(this.typeSolverResolver);
        this.parserConfiguration = new ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
                .setSymbolResolver(symbolSolver);
    }

    /**
     * 注册一个项目源码根（{@code src/main/java} 之类的目录，其下为包目录结构）。
     * 每个根一个 {@code JavaParserTypeSolver}：按需解析根下其他文件的声明，
     * 使跨类方法调用能解析出全限定名并链接为调用边。可重复调用（每根一次）。
     *
     * <p>缓存传入有界 LRU（{@link BoundedCache}）而非 javaparser 默认的无界
     * {@code HashMap}：被解析 AST 不再常驻内存，且解析在串行锁内进行，缓存访问安全。
     */
    public void addSourceRoot(Path srcRoot) {
        JavaParserTypeSolver sourceSolver = new JavaParserTypeSolver(
                srcRoot.toAbsolutePath().normalize(), new JavaParser(parserConfiguration),
                new BoundedCache<>(2048), new BoundedCache<>(512), new BoundedCache<>(65536));
        typeSolver.add(sourceSolver);
        sourceRootsRegistered++;
        LOG.info("nop.code.java.source-root-added:path={}", srcRoot);
    }

    /** 测试与接线检查用：当前已注册的源码根数。 */
    public int sourceRootCount() {
        return sourceRootsRegistered;
    }

    public void setMethodCallFilter(MethodCallFilter filter) {
        this.methodCallFilter = filter;
    }

    public MethodCallFilter getMethodCallFilter() {
        return methodCallFilter;
    }

    public void setEnableSymbolResolution(boolean enable) {
        this.enableSymbolResolution = enable;
    }

    public CombinedTypeSolver getTypeSolver() {
        return typeSolver;
    }

    @Override
    public CodeLanguage getLanguage() {
        return CodeLanguage.JAVA;
    }

    @Override
    public CodeFileAnalysisResult analyze(String filePath, String sourceCode) {
        return analyze(CodeAnalysisContext.of(filePath, sourceCode));
    }

    @Override
    public CodeFileAnalysisResult analyze(CodeAnalysisContext context) {
        return analyze(context.getIndexId(), SourceLocation.fromPath(context.getFilePath()),
                context.getSourceCode());
    }

    @Override
    public List<String> getFileExtensions() {
        return Collections.singletonList(".java");
    }

    /**
     * 解析Java源代码文件
     *
     * @param loc        源码位置
     * @param sourceCode 源代码内容
     * @return CodeFileAnalysisResult 包含所有解析出的信息
     */
    public CodeFileAnalysisResult analyze(SourceLocation loc, String sourceCode) {
        return analyze(null, loc, sourceCode);
    }

    public CodeFileAnalysisResult analyze(String indexId, SourceLocation loc, String sourceCode) {
        if (sourceCode == null || sourceCode.isBlank()) {
            return null;
        }

        ParseResult<CompilationUnit> parseResult = new JavaParser(parserConfiguration).parse(sourceCode);
        if (!parseResult.isSuccessful() || !parseResult.getResult().isPresent()) {
            return null;
        }

        CompilationUnit cu = parseResult.getResult().get();
        CodeFileAnalysisResult result = new CodeFileAnalysisResult();
        result.setFilePath(loc.getPath());
        result.setSourceCode(sourceCode);
        result.setLineCount(countLines(sourceCode));
        result.setLanguage(CodeLanguage.JAVA);

        // 提取包名
        cu.getPackageDeclaration().ifPresent(pkg ->
                result.setPackageName(pkg.getNameAsString()));

        // 提取导入
        for (ImportDeclaration imp : cu.getImports()) {
            result.getImports().add(imp.getNameAsString());
        }

        // 使用Visitor遍历AST提取符号
        IndexVisitor visitor = new IndexVisitor(indexId, result, methodCallFilter, enableSymbolResolution);
        visitor.visit(cu, null);
        resolveImplicitSameClassCalls(visitor, result);

        return result;
    }

    /**
     * 同类隐式调用兜底：反射求解器看不到被索引模块自身的类型时，resolve() 对无 scope
     * 的调用抛异常，calleeQualifiedName 保持 null，按限定名链接的调用边整层丢失。
     * 访问结束后补一轮归属：无 scope 且 enclosing 类型（caller 方法所在类型）声明了
     * 同名方法的调用归属该类型——本文件 symbolMap 在访问结束后是完整的，不受
     * 声明顺序影响；静态导入与继承方法因不在其中而不会被误归属。
     */
    private void resolveImplicitSameClassCalls(IndexVisitor visitor, CodeFileAnalysisResult result) {
        if (result.getCalls() == null || result.getCalls().isEmpty()) {
            return;
        }
        Map<String, CodeSymbol> symbolMap = visitor.getSymbolMap();
        Map<String, CodeSymbol> symbolById = new HashMap<>();
        for (CodeSymbol symbol : result.getSymbols()) {
            symbolById.put(symbol.getId(), symbol);
        }
        for (CodeMethodCall call : result.getCalls()) {
            if (call.getCalleeQualifiedName() != null || call.getContext() != null
                    || call.getCallerId() == null) {
                continue;
            }
            CodeSymbol callerMethod = symbolById.get(call.getCallerId());
            if (callerMethod == null || callerMethod.getQualifiedName() == null) {
                continue;
            }
            String callerQn = callerMethod.getQualifiedName();
            int dot = callerQn.lastIndexOf('.');
            if (dot <= 0) {
                continue;
            }
            String candidate = callerQn.substring(0, dot) + "." + call.getMethodName();
            if (symbolMap.containsKey(candidate)) {
                call.setCalleeQualifiedName(candidate);
            }
        }
    }

    private class IndexVisitor extends VoidVisitorAdapter<Void> {
        private final CodeFileAnalysisResult result;
        private final MethodCallFilter methodCallFilter;
        private final boolean enableSymbolResolution;
        private final String indexId;
        private final Map<String, CodeSymbol> symbolMap = new HashMap<>();
        private final Map<String, Integer> keyOccurrences = new HashMap<>();
        private CodeSymbol currentTypeSymbol;
        private CodeSymbol currentMethodSymbol;

        public IndexVisitor(String indexId, CodeFileAnalysisResult result, MethodCallFilter methodCallFilter, boolean enableSymbolResolution) {
            this.indexId = indexId;
            this.result = result;
            this.methodCallFilter = methodCallFilter;
            this.enableSymbolResolution = enableSymbolResolution;
        }

        /**
         * Deterministic id of one symbol. The occurrence ordinal is only non-zero when the same
         * natural key is emitted twice by this file (source-order disambiguation).
         */
        private void applyIdentity(CodeSymbol symbol, SymbolKeyBuilder builder) {
            SymbolKey base = builder.occurrenceOrdinal(0).build();
            int ordinal = keyOccurrences.merge(base.encode(), 1, Integer::sum) - 1;
            SymbolKey key = ordinal == 0 ? base : builder.occurrenceOrdinal(ordinal).build();
            symbol.setId(SymbolIds.symbolId(indexId, key));
            symbol.setSymbolKey(key.encode());
            symbol.setSymbolKeyVersion(1);
        }

        private String binaryNameOf(TypeDeclaration<?> decl) {
            java.util.Deque<String> chain = new java.util.ArrayDeque<>();
            com.github.javaparser.ast.Node cur = decl;
            while (cur != null) {
                if (cur instanceof TypeDeclaration<?>) chain.addFirst(((TypeDeclaration<?>) cur).getNameAsString());
                cur = cur.getParentNode().orElse(null);
            }
            return JvmNames.binaryName(result.getPackageName(), new ArrayList<>(chain));
        }

        private String declaringTypeFqnOf(TypeDeclaration<?> decl) {
            String binary = binaryNameOf(decl);
            int idx = binary.lastIndexOf('$');
            if (idx >= 0) return binary.substring(0, idx);
            return result.getPackageName() == null ? "" : result.getPackageName();
        }

        private String enclosingTypeBinaryName(com.github.javaparser.ast.Node node) {
            com.github.javaparser.ast.Node cur = node;
            while (cur != null) {
                if (cur instanceof TypeDeclaration<?>) return binaryNameOf((TypeDeclaration<?>) cur);
                cur = cur.getParentNode().orElse(null);
            }
            return result.getPackageName() == null ? "" : result.getPackageName();
        }

        private SymbolKeyBuilder typeKeyBuilder(TypeDeclaration<?> decl, CodeSymbolKind kind) {
            return SymbolKeyBuilder.create().language(CodeLanguage.JAVA).kind(kind)
                    .declaringTypeFqn(declaringTypeFqnOf(decl)).memberName(decl.getNameAsString());
        }

        private SymbolKeyBuilder memberKeyBuilder(CodeSymbolKind kind, String memberName,
                                                  List<com.github.javaparser.ast.body.Parameter> params,
                                                  com.github.javaparser.ast.Node node) {
            return SymbolKeyBuilder.create().language(CodeLanguage.JAVA).kind(kind)
                    .declaringTypeFqn(enclosingTypeBinaryName(node)).memberName(memberName)
                    .params(erasedParamDescriptors(params));
        }

        private List<String> erasedParamDescriptors(List<com.github.javaparser.ast.body.Parameter> params) {
            List<String> out = new ArrayList<>();
            for (com.github.javaparser.ast.body.Parameter param : params) {
                String descriptor;
                try {
                    descriptor = param.getType().resolve().describe();
                } catch (Exception e) {
                    descriptor = JvmNames.descriptorOf(param.getType().asString());
                }
                if (param.isVarArgs() && !descriptor.startsWith("[")) descriptor = "[" + descriptor;
                out.add(descriptor);
            }
            return out;
        }

        Map<String, CodeSymbol> getSymbolMap() {
            return symbolMap;
        }

        // ===== 过程内数据流收集（Phase 4，model-extensions §3.4）=====
        private final Map<String, String> paramNameToType = new HashMap<>();
        private final Map<String, String> fieldNames = new HashMap<>();
        private final List<String[]> flowDefs = new ArrayList<>();   // [varName, defSiteKind, defSymbolId, line, column]
        private final List<String[]> flowUses = new ArrayList<>();   // [varName, line, column]
        private static final int MAX_FLOWS_PER_METHOD = 1000;

        private void resetFlowState() {
            paramNameToType.clear();
            flowDefs.clear();
            flowUses.clear();
        }

        /**
         * F-nop-code-dao-api-core-04：数据流状态是方法级状态，方法体内出现匿名类/局部类的方法时
         * 内层 visit 会 reset——进入方法/构造器前先快照，flush 后恢复，外层收集不丢。
         */
        private record FlowStateSnapshot(Map<String, String> paramNameToType,
                                         List<String[]> flowDefs, List<String[]> flowUses) {
        }

        private FlowStateSnapshot snapshotFlowState() {
            return new FlowStateSnapshot(new HashMap<>(paramNameToType),
                    new ArrayList<>(flowDefs), new ArrayList<>(flowUses));
        }

        private void restoreFlowState(FlowStateSnapshot snapshot) {
            paramNameToType.clear();
            paramNameToType.putAll(snapshot.paramNameToType());
            flowDefs.clear();
            flowDefs.addAll(snapshot.flowDefs());
            flowUses.clear();
            flowUses.addAll(snapshot.flowUses());
        }

        /**
         * plan 2649 F-02：fieldNames 是类级信息，随类型声明压栈/出栈（内嵌类不串层），
         * 不再随方法重置——否则首个方法进入即清空，FIELD/FIELD_ACCESS 永不产生。
         */
        private java.util.Map<String, String> pushTypeFieldScope() {
            java.util.Map<String, String> parent = new java.util.HashMap<>(fieldNames);
            fieldNames.clear();
            return parent;
        }

        private void popTypeFieldScope(java.util.Map<String, String> parent) {
            fieldNames.clear();
            fieldNames.putAll(parent);
        }

        private void recordDef(String varName, String siteKind, String symbolId, Integer line, Integer column) {
            if (flowDefs.size() + flowUses.size() >= MAX_FLOWS_PER_METHOD)
                return;
            flowDefs.add(new String[]{varName, siteKind, symbolId,
                    line == null ? "0" : line.toString(), column == null ? "0" : column.toString()});
        }

        private void recordUse(String varName, Integer line, Integer column) {
            if (flowDefs.size() + flowUses.size() >= MAX_FLOWS_PER_METHOD)
                return;
            flowUses.add(new String[]{varName, line == null ? "0" : line.toString(),
                    column == null ? "0" : column.toString()});
        }

        /**
         * 方法结束：同方法体内 varName 的最近前序定义 → 后续使用配成 ASSIGN/PARAMETER/FIELD_ACCESS 流。
         * F-nop-code-dao-api-core-05：按位置配对——只取位于使用点之前的最近定义，
         * 变量重定义之后的使用才指向新定义（先按遍历序线性扫描即可，位置有序）。
         * RETURN 流需要精确的 return 位置归属，Phase 4 不产出（宁缺毋错）。
         */
        private void flushDataFlows(CodeSymbol methodSymbol) {
            if (methodSymbol == null)
                return;
            int emitted = 0;
            for (String[] use : flowUses) {
                if (emitted >= MAX_FLOWS_PER_METHOD)
                    break;
                int defIdx = latestDefBefore(use[0],
                        Long.parseLong(use[1]) * 10000L + Long.parseLong(use[2]));
                if (defIdx < 0)
                    continue;
                String[] def = flowDefs.get(defIdx);
                io.nop.code.core.model.CodeDataFlow flow = new io.nop.code.core.model.CodeDataFlow();
                flow.setId(UUID.randomUUID().toString());
                flow.setEnclosingSymbolId(methodSymbol.getId());
                flow.setVarName(use[0]);
                flow.setDefSiteKind(def[1] == null ? null
                        : io.nop.code.core.model.CodeDataFlow.DefSiteKind.valueOf(def[1]));
                flow.setDefSymbolId(def[2]);
                flow.setDefLine(Integer.parseInt(def[3]));
                flow.setDefColumn(Integer.parseInt(def[4]));
                flow.setUseSymbolId(def[2]); // use 端符号 ID：仅在定义端解析到已索引符号时同源可填
                flow.setUseLine(Integer.parseInt(use[1]));
                flow.setUseColumn(Integer.parseInt(use[2]));
                flow.setFlowKind("PARAMETER".equals(def[1])
                        ? io.nop.code.core.model.CodeDataFlow.FlowKind.PARAMETER
                        : "FIELD".equals(def[1])
                                ? io.nop.code.core.model.CodeDataFlow.FlowKind.FIELD_ACCESS
                                : io.nop.code.core.model.CodeDataFlow.FlowKind.ASSIGN);
                flow.setProvenance(EdgeProvenance.AST_EXTRACTION);
                result.getDataFlows().add(flow);
                emitted++;
            }
        }

        /** def 条目布局：[varName, siteKind, symbolId, line, column]；取 usePos 之前同名的最近定义下标。 */
        private int latestDefBefore(String varName, long usePos) {
            int best = -1;
            long bestPos = -1;
            for (int i = 0; i < flowDefs.size(); i++) {
                String[] def = flowDefs.get(i);
                if (!def[0].equals(varName))
                    continue;
                long defPos = Long.parseLong(def[3]) * 10000L + Long.parseLong(def[4]);
                if (defPos <= usePos && defPos > bestPos) {
                    best = i;
                    bestPos = defPos;
                }
            }
            return best;
        }

        private CodeInheritance createInheritance(String subTypeId, String superTypeName, CodeRelationType relationType) {
            CodeInheritance inh = new CodeInheritance();
            inh.setId(UUID.randomUUID().toString());
            inh.setSubTypeId(subTypeId);
            inh.setSuperTypeQualifiedName(superTypeName);
            inh.setRelationType(relationType);
            inh.setProvenance(EdgeProvenance.AST_EXTRACTION);
            return inh;
        }

        /**
         * 类型引用型 usage（RETURNS / TYPE_OF 等）：解析到符号 → usage 边；否则登记 unresolvedRef（带原始名候选）。
         */
        private void addTypeUsage(CodeSymbol source, String typeName, CodeUsageKind kind,
                                  com.github.javaparser.ast.nodeTypes.NodeWithRange<?> node) {
            if (typeName == null || typeName.isEmpty())
                return;
            String shortName = extractShortTypeName(typeName);
            CodeSymbol target = findSymbolByShortName(shortName);
            if (target != null) {
                CodeUsage usage = new CodeUsage();
                usage.setId(UUID.randomUUID().toString());
                usage.setSourceSymbolId(source.getId());
                usage.setKind(kind);
                usage.setTargetQualifiedName(typeName);
                usage.setResolvedTargetId(target.getId());
                usage.setProvenance(EdgeProvenance.AST_EXTRACTION);
                node.getRange().ifPresent(range -> {
                    usage.setLine(range.begin.line);
                    usage.setColumn(range.begin.column);
                });
                result.getUsages().add(usage);
            } else {
                CodeUnresolvedRef ref = new CodeUnresolvedRef();
                ref.setId(UUID.randomUUID().toString());
                ref.setFromSymbolId(source.getId());
                ref.setReferenceName(typeName);
                ref.setReferenceKind(kind);
                node.getRange().ifPresent(range -> {
                    ref.setLine(range.begin.line);
                    ref.setColumn(range.begin.column);
                });
                ref.setCandidates(java.util.Collections.singletonList(shortName));
                ref.setStatus(CodeUnresolvedRef.UnresolvedRefStatus.PENDING);
                result.getUnresolvedRefs().add(ref);
            }
        }

        /**
         * OVERRIDES：@Override 方法 → 目标为各祖先类型（父类 + 接口）的同名方法。
         * 祖先符号不在本文件时带候选 unresolvedRef，交由重解析管线回填。
         */
        private void addOverridesUsage(CodeSymbol method, com.github.javaparser.ast.body.MethodDeclaration decl) {
            java.util.List<String> candidateQns = new java.util.ArrayList<>();
            if (currentTypeSymbol != null) {
                if (currentTypeSymbol.getSuperClassName() != null) {
                    candidateQns.add(currentTypeSymbol.getSuperClassName() + "." + decl.getNameAsString());
                }
                // 接口祖先：从继承边收集（EXTENDS 对接口、IMPLEMENTS 对类）
                for (CodeInheritance inh : result.getInheritances()) {
                    if (method.getDeclaringSymbolId() != null
                            && method.getDeclaringSymbolId().equals(inh.getSubTypeId())) {
                        candidateQns.add(inh.getSuperTypeQualifiedName() + "." + decl.getNameAsString());
                    }
                }
            }
            if (candidateQns.isEmpty())
                candidateQns.add(decl.getNameAsString());

            CodeSymbol resolvedFinal = null;
            for (String qn : candidateQns) {
                CodeSymbol cand = symbolMap.get(qn);
                if (cand != null) {
                    resolvedFinal = cand;
                    break;
                }
            }
            final CodeSymbol resolved = resolvedFinal;

            decl.getRange().ifPresent(range -> {
                if (resolved != null) {
                    CodeUsage usage = new CodeUsage();
                    usage.setId(UUID.randomUUID().toString());
                    usage.setSourceSymbolId(method.getId());
                    usage.setKind(CodeUsageKind.OVERRIDES);
                    usage.setTargetQualifiedName(resolved.getQualifiedName());
                    usage.setResolvedTargetId(resolved.getId());
                    usage.setProvenance(EdgeProvenance.AST_EXTRACTION);
                    usage.setLine(range.begin.line);
                    usage.setColumn(range.begin.column);
                    result.getUsages().add(usage);
                } else {
                    CodeUnresolvedRef ref = new CodeUnresolvedRef();
                    ref.setId(UUID.randomUUID().toString());
                    ref.setFromSymbolId(method.getId());
                    ref.setReferenceName(decl.getNameAsString());
                    ref.setReferenceKind(CodeUsageKind.OVERRIDES);
                    ref.setLine(range.begin.line);
                    ref.setColumn(range.begin.column);
                    ref.setCandidates(candidateQns);
                    ref.setStatus(CodeUnresolvedRef.UnresolvedRefStatus.PENDING);
                    result.getUnresolvedRefs().add(ref);
                }
            });
        }

        /**
         * 提取类型名的短名（去泛型与包前缀），供同文件符号匹配。
         */
        private String extractShortTypeName(String typeName) {
            String t = typeName;
            int lt = t.indexOf('<');
            if (lt >= 0)
                t = t.substring(0, lt);
            int dot = t.lastIndexOf('.');
            if (dot >= 0)
                t = t.substring(dot + 1);
            int bracket = t.indexOf('[');
            if (bracket >= 0)
                t = t.substring(0, bracket);
            return t;
        }

        @Override
        public void visit(ClassOrInterfaceDeclaration decl, Void arg) {
            CodeSymbol symbol = createSymbolFromTypeDecl(decl, decl.isInterface() ? CodeSymbolKind.INTERFACE : CodeSymbolKind.CLASS);

            // 处理继承
            if (decl.getExtendedTypes().isNonEmpty()) {
                for (ClassOrInterfaceType superType : decl.getExtendedTypes()) {
                    result.getInheritances().add(
                            createInheritance(symbol.getId(), superType.getNameAsString(), CodeRelationType.EXTENDS));
                }
            }

            // 处理实现
            for (ClassOrInterfaceType implType : decl.getImplementedTypes()) {
                result.getInheritances().add(
                        createInheritance(symbol.getId(), implType.getNameAsString(), CodeRelationType.IMPLEMENTS));
            }

            // 处理注解
            processAnnotations(decl, symbol);

            boolean isSealed = decl.getModifiers().stream()
                    .anyMatch(m -> m.getKeyword() == Modifier.Keyword.SEALED);
            if (isSealed) {
                String permitsList = decl.getPermittedTypes().stream()
                        .map(n -> n.getNameAsString())
                        .reduce((a, b) -> a + "," + b)
                        .orElse("");
                Map<String, Object> extMap = new LinkedHashMap<>();
                String existingExtData = symbol.getExtData();
                if (existingExtData != null) {
                    try {
                        Map<String, Object> parsed = JsonTool.parseMap(existingExtData);
                        if (parsed != null) {
                            extMap.putAll(parsed);
                        }
                    } catch (Exception e) {
                        LOG.debug("Failed to parse existing extData for sealed info", e);
                    }
                }
                extMap.put("sealed", true);
                if (!permitsList.isEmpty()) {
                    extMap.put("permits", permitsList);
                }
                symbol.setExtData(JsonTool.stringify(extMap));
            }

            CodeSymbol parentType = currentTypeSymbol;
            java.util.Map<String, String> parentFields = pushTypeFieldScope();
            currentTypeSymbol = symbol;
            super.visit(decl, arg);
            currentTypeSymbol = parentType;
            popTypeFieldScope(parentFields);

            extractSpringRoutes(decl);
        }

        @Override
        public void visit(EnumDeclaration decl, Void arg) {
            CodeSymbol symbol = createSymbolFromTypeDecl(decl, CodeSymbolKind.ENUM);

            // 处理实现的接口
            for (ClassOrInterfaceType implType : decl.getImplementedTypes()) {
                result.getInheritances().add(
                        createInheritance(symbol.getId(), implType.getNameAsString(), CodeRelationType.IMPLEMENTS));
            }

            // 处理注解
            processAnnotations(decl, symbol);

            CodeSymbol parentType = currentTypeSymbol;
            java.util.Map<String, String> parentFields = pushTypeFieldScope();
            currentTypeSymbol = symbol;
            super.visit(decl, arg);
            currentTypeSymbol = parentType;
            popTypeFieldScope(parentFields);
        }

        @Override
        public void visit(AnnotationDeclaration decl, Void arg) {
            CodeSymbol symbol = createSymbolFromTypeDecl(decl, CodeSymbolKind.ANNOTATION_TYPE);

            // 处理注解
            processAnnotations(decl, symbol);

            CodeSymbol parentType = currentTypeSymbol;
            java.util.Map<String, String> parentFields = pushTypeFieldScope();
            currentTypeSymbol = symbol;
            super.visit(decl, arg);
            currentTypeSymbol = parentType;
            popTypeFieldScope(parentFields);
        }

        @Override
        public void visit(RecordDeclaration decl, Void arg) {
            CodeSymbol symbol = new CodeSymbol();
            applyIdentity(symbol, typeKeyBuilder(decl, CodeSymbolKind.CLASS));
            symbol.setName(decl.getNameAsString());
            String qualifiedName = decl.getFullyQualifiedName().orElse(decl.getNameAsString());
            if (currentTypeSymbol != null) {
                symbol.setDeclaringSymbolId(currentTypeSymbol.getId());
                if (!qualifiedName.contains(".")) {
                    qualifiedName = currentTypeSymbol.getQualifiedName() + "." + decl.getNameAsString();
                }
            }
            symbol.setQualifiedName(qualifiedName);
            symbol.setKind(CodeSymbolKind.CLASS);
            symbol.setAccessModifier(getAccessModifier(decl.getModifiers()));
            symbol.setAbstractFlag(false);
            symbol.setFinalFlag(decl.isFinal());
            CodeAccessModifier recordAccess = getAccessModifier(decl.getModifiers());
            symbol.setExportedFlag(recordAccess == CodeAccessModifier.PUBLIC || recordAccess == CodeAccessModifier.PROTECTED);

            if (currentTypeSymbol != null) {
                symbol.setParentId(currentTypeSymbol.getId());
            }

            result.getSymbols().add(symbol);
            symbolMap.put(qualifiedName, symbol);

            CodeSymbol parentType = currentTypeSymbol;
            java.util.Map<String, String> parentFields = pushTypeFieldScope();
            currentTypeSymbol = symbol;

            for (ClassOrInterfaceType implType : decl.getImplementedTypes()) {
                result.getInheritances().add(
                        createInheritance(symbol.getId(), implType.getNameAsString(), CodeRelationType.IMPLEMENTS));
            }

            processAnnotations(decl, symbol);

            super.visit(decl, arg);
            currentTypeSymbol = parentType;
            popTypeFieldScope(parentFields);
        }

        @Override
        public void visit(MethodDeclaration decl, Void arg) {
            CodeSymbol symbol = new CodeSymbol();
            applyIdentity(symbol, memberKeyBuilder(CodeSymbolKind.METHOD, decl.getNameAsString(), decl.getParameters(), decl));
            symbol.setKind(CodeSymbolKind.METHOD);
            symbol.setName(decl.getNameAsString());
            symbol.setAccessModifier(getAccessModifier(decl.getModifiers()));
            symbol.setDeprecated(hasDeprecatedAnnotation(decl));
            symbol.setDocumentation(getJavadoc(decl.getComment()));

            // 位置信息
            decl.getRange().ifPresent(range -> {
                symbol.setLine(range.begin.line);
                symbol.setColumn(range.begin.column);
                symbol.setEndLine(range.end.line);
                symbol.setEndColumn(range.end.column);
            });

            // 方法特有信息
            symbol.setSignature(buildMethodSignature(decl));
            String methodReturnType = decl.getType().asString();
            symbol.setReturnType(methodReturnType);
            symbol.setRawReturnType(extractRawType(methodReturnType));
            symbol.setStaticFlag(decl.isStatic());
            symbol.setSynchronizedFlag(decl.isSynchronized());
            symbol.setNativeFlag(decl.isNative());
            symbol.setAbstractFlag(decl.isAbstract());
            symbol.setFinalFlag(decl.isFinal());
            CodeAccessModifier methodAccess = getAccessModifier(decl.getModifiers());
            symbol.setExportedFlag(methodAccess == CodeAccessModifier.PUBLIC || methodAccess == CodeAccessModifier.PROTECTED);

            // 异步判定（保守）：返回类型为 Future/CompletableFuture 族
            String retSimple = decl.getType().asString();
            if (retSimple.contains("CompletableFuture") || retSimple.endsWith("Future") || retSimple.endsWith("Mono")
                    || retSimple.endsWith("Flux")) {
                symbol.setAsyncFlag(true);
            }

            // 泛型参数一等提取
            if (decl.getTypeParameters().isNonEmpty()) {
                String tps = decl.getTypeParameters().stream()
                        .map(tp -> {
                            String b = tp.getNameAsString();
                            if (tp.getTypeBound().isNonEmpty()) {
                                b += " extends " + tp.getTypeBound().stream()
                                        .map(com.github.javaparser.ast.Node::toString)
                                        .reduce((a, c) -> a + " & " + c).orElse("");
                            }
                            return b;
                        })
                        .reduce((a, b) -> a + ", " + b)
                        .orElse("");
                symbol.setTypeParameters("<" + tps + ">");
            }

            // 设置所属类型
            if (currentTypeSymbol != null) {
                symbol.setDeclaringSymbolId(currentTypeSymbol.getId());
                symbol.setQualifiedName(currentTypeSymbol.getQualifiedName() + "." + decl.getNameAsString());
            } else {
                symbol.setQualifiedName(decl.getNameAsString());
            }

            // 处理注解
            processAnnotations(decl, symbol);

            result.getSymbols().add(symbol);
            symbolMap.put(symbol.getQualifiedName(), symbol);

            if (symbol.isExportedFlag()) {
                for (com.github.javaparser.ast.body.Parameter param : decl.getParameters()) {
                    String paramType = param.getType().asString();
                    CodeSymbol typeRef = findSymbolByShortName(paramType);
                    if (typeRef != null) {
                        CodeMethodCall typeOfRef = new CodeMethodCall();
                        typeOfRef.setId(UUID.randomUUID().toString());
                        typeOfRef.setCallerId(symbol.getId());
                        typeOfRef.setCalleeId(typeRef.getId());
                        typeOfRef.setCalleeQualifiedName(typeRef.getQualifiedName());
                        typeOfRef.setMethodName(paramType);
                        typeOfRef.setLine(decl.getRange().map(r -> r.begin.line).orElse(0));
                        typeOfRef.setColumn(0);
                        typeOfRef.setProvenance(EdgeProvenance.AST_EXTRACTION);
                        Map<String, Object> meta = new LinkedHashMap<>();
                        meta.put("referenceKind", "TYPE_OF");
                        typeOfRef.setMetadata(JsonTool.stringify(meta));
                        result.getCalls().add(typeOfRef);
                    }
                }
            }

            // RETURNS：返回类型引用（解析到同文件符号 → usage 边；否则登记 unresolvedRef）。
            // plan 2649 F-03 白名单裁定：void/原始类型/已知 JDK 类型/本方法类型变量不登记
            // PENDING（永不可回填，登记只污染 unresolved 表）。
            String retShort = extractShortTypeName(retSimple);
            boolean retIsTypeVar = decl.getTypeParameters().stream()
                    .anyMatch(tp -> tp.getNameAsString().equals(retSimple));
            if (!KnownTypeFilter.isKnownJavaType(retShort) && !retIsTypeVar) {
                addTypeUsage(symbol, retSimple, CodeUsageKind.RETURNS, decl);
            }

            // OVERRIDES：@Override 注解是确定性重写信号；目标超类/接口方法解析不到时带候选登记 unresolvedRef
            if (decl.getAnnotationByName("Override").isPresent()) {
                addOverridesUsage(symbol, decl);
            }

            // 数据流状态初始化：参数登记为 PARAMETER 定义点（进入前快照外层状态，见 FlowStateSnapshot）
            FlowStateSnapshot outerFlowState = snapshotFlowState();
            resetFlowState();
            for (com.github.javaparser.ast.body.Parameter param : decl.getParameters()) {
                paramNameToType.put(param.getNameAsString(), param.getType().asString());
                CodeSymbol paramSym = findSymbolByShortName(param.getType().asString());
                recordDef(param.getNameAsString(), "PARAMETER", paramSym != null ? paramSym.getId() : null,
                        decl.getRange().map(r -> r.begin.line).orElse(0),
                        decl.getRange().map(r -> r.begin.column).orElse(0));
            }

            CodeSymbol parentMethod = currentMethodSymbol;
            currentMethodSymbol = symbol;
            super.visit(decl, arg);
            currentMethodSymbol = parentMethod;
            flushDataFlows(symbol);
            restoreFlowState(outerFlowState);
        }

        @Override
        public void visit(VariableDeclarator decl, Void arg) {
            if (currentMethodSymbol != null && currentTypeSymbol != null) {
                // 仅方法体内的局部声明（字段声明由 visit(FieldDeclaration) 处理）
                if (!decl.getParentNode().filter(n -> n instanceof FieldDeclaration).isPresent()) {
                    CodeSymbol fieldSym = findSymbolByShortName(
                            extractShortTypeName(decl.getType().asString()));
                    recordDef(decl.getNameAsString(), "LOCAL",
                            fieldSym != null ? fieldSym.getId() : null,
                            decl.getRange().map(r -> r.begin.line).orElse(0),
                            decl.getRange().map(r -> r.begin.column).orElse(0));
                }
            }
            super.visit(decl, arg);
        }

        @Override
        public void visit(AssignExpr expr, Void arg) {
            if (currentMethodSymbol != null && expr.getTarget() instanceof NameExpr) {
                String name = ((NameExpr) expr.getTarget()).getNameAsString();
                String siteKind = paramNameToType.containsKey(name) ? "PARAMETER"
                        : (fieldNames.containsKey(name) ? "FIELD" : "LOCAL");
                recordDef(name, siteKind, fieldNames.get(name),
                        expr.getRange().map(r -> r.begin.line).orElse(0),
                        expr.getRange().map(r -> r.begin.column).orElse(0));
            }
            super.visit(expr, arg);
        }

        @Override
        public void visit(NameExpr expr, Void arg) {
            if (currentMethodSymbol != null) {
                String name = expr.getNameAsString();
                boolean isDefTarget = expr.getParentNode()
                        .filter(n -> n instanceof AssignExpr && ((AssignExpr) n).getTarget() == expr)
                        .isPresent();
                if (!isDefTarget) {
                    expr.getRange().ifPresent(range -> recordUse(name, range.begin.line, range.begin.column));
                }
            }
            super.visit(expr, arg);
        }

        @Override
        public void visit(ConstructorDeclaration decl, Void arg) {
            CodeSymbol symbol = new CodeSymbol();
            applyIdentity(symbol, memberKeyBuilder(CodeSymbolKind.CONSTRUCTOR, JvmNames.CONSTRUCTOR, decl.getParameters(), decl));
            symbol.setKind(CodeSymbolKind.CONSTRUCTOR);
            symbol.setName(decl.getNameAsString());
            symbol.setAccessModifier(getAccessModifier(decl.getModifiers()));
            symbol.setDeprecated(hasDeprecatedAnnotation(decl));
            symbol.setDocumentation(getJavadoc(decl.getComment()));

            // 位置信息
            decl.getRange().ifPresent(range -> {
                symbol.setLine(range.begin.line);
                symbol.setColumn(range.begin.column);
                symbol.setEndLine(range.end.line);
                symbol.setEndColumn(range.end.column);
            });

            // 构造器签名
            symbol.setSignature(buildConstructorSignature(decl));
            String ctorReturnType = decl.getNameAsString();
            symbol.setReturnType(ctorReturnType);
            symbol.setRawReturnType(extractRawType(ctorReturnType));

            // 设置所属类型
            if (currentTypeSymbol != null) {
                symbol.setDeclaringSymbolId(currentTypeSymbol.getId());
                symbol.setQualifiedName(currentTypeSymbol.getQualifiedName() + "." + decl.getNameAsString());
            } else {
                symbol.setQualifiedName(decl.getNameAsString());
            }

            // 处理注解
            processAnnotations(decl, symbol);

            result.getSymbols().add(symbol);
            symbolMap.put(symbol.getQualifiedName(), symbol);

            CodeSymbol parentMethod = currentMethodSymbol;
            currentMethodSymbol = symbol;
            // F-nop-code-dao-api-core-04：构造器走与方法相同的数据流 reset/flush 路径，
            // 否则构造器内收集的使用点会被下一个方法的 reset 静默丢弃。
            FlowStateSnapshot outerFlowState = snapshotFlowState();
            resetFlowState();
            for (com.github.javaparser.ast.body.Parameter param : decl.getParameters()) {
                paramNameToType.put(param.getNameAsString(), param.getType().asString());
                CodeSymbol paramSym = findSymbolByShortName(param.getType().asString());
                recordDef(param.getNameAsString(), "PARAMETER", paramSym != null ? paramSym.getId() : null,
                        decl.getRange().map(r -> r.begin.line).orElse(0),
                        decl.getRange().map(r -> r.begin.column).orElse(0));
            }
            super.visit(decl, arg);
            currentMethodSymbol = parentMethod;
            flushDataFlows(symbol);
            restoreFlowState(outerFlowState);
        }

        @Override
        public void visit(FieldDeclaration decl, Void arg) {
            for (VariableDeclarator var : decl.getVariables()) {
                CodeSymbol symbol = new CodeSymbol();
                applyIdentity(symbol, memberKeyBuilder(CodeSymbolKind.FIELD, var.getNameAsString(), java.util.Collections.emptyList(), decl));
                symbol.setKind(CodeSymbolKind.FIELD);
                symbol.setName(var.getNameAsString());
            symbol.setAccessModifier(getAccessModifier(decl.getModifiers()));
            symbol.setDeprecated(hasDeprecatedAnnotation(decl));
            symbol.setDocumentation(getJavadoc(decl.getComment()));
            CodeAccessModifier typeAccess = getAccessModifier(decl.getModifiers());
            symbol.setExportedFlag(typeAccess == CodeAccessModifier.PUBLIC || typeAccess == CodeAccessModifier.PROTECTED);

                // 位置信息
                var.getRange().ifPresent(range -> {
                    symbol.setLine(range.begin.line);
                    symbol.setColumn(range.begin.column);
                    symbol.setEndLine(range.end.line);
                    symbol.setEndColumn(range.end.column);
                });

                // 字段特有信息
                String fieldTypeName = decl.getElementType().asString();
                symbol.setFieldType(fieldTypeName);
                symbol.setRawFieldType(extractRawType(fieldTypeName));
                symbol.setStaticFlag(decl.isStatic());
                symbol.setFinalFlag(decl.isFinal());
                symbol.setVolatileFlag(decl.isVolatile());
                symbol.setTransientFlag(decl.isTransient());

                // 设置所属类型
                if (currentTypeSymbol != null) {
                    symbol.setDeclaringSymbolId(currentTypeSymbol.getId());
                    symbol.setQualifiedName(currentTypeSymbol.getQualifiedName() + "." + var.getNameAsString());
                } else {
                    symbol.setQualifiedName(var.getNameAsString());
                }

                // 数据流登记：字段定义点（FIELD），符号 ID = 字段符号
                fieldNames.put(var.getNameAsString(), symbol.getId());

                // 处理注解
                processAnnotations(decl, symbol);

                result.getSymbols().add(symbol);
                symbolMap.put(symbol.getQualifiedName(), symbol);
            }
            super.visit(decl, arg);
        }

        @Override
        public void visit(EnumConstantDeclaration decl, Void arg) {
            CodeSymbol symbol = new CodeSymbol();
            applyIdentity(symbol, memberKeyBuilder(CodeSymbolKind.CONSTANT, decl.getNameAsString(), java.util.Collections.emptyList(), decl));
            symbol.setKind(CodeSymbolKind.CONSTANT);
            symbol.setName(decl.getNameAsString());
            symbol.setAccessModifier(CodeAccessModifier.PUBLIC);
            symbol.setDeprecated(hasDeprecatedAnnotation(decl));
            symbol.setDocumentation(getJavadoc(decl.getComment()));

            // 位置信息
            decl.getRange().ifPresent(range -> {
                symbol.setLine(range.begin.line);
                symbol.setColumn(range.begin.column);
                symbol.setEndLine(range.end.line);
                symbol.setEndColumn(range.end.column);
            });

            // 设置所属类型
            if (currentTypeSymbol != null) {
                symbol.setDeclaringSymbolId(currentTypeSymbol.getId());
                symbol.setQualifiedName(currentTypeSymbol.getQualifiedName() + "." + decl.getNameAsString());
            } else {
                symbol.setQualifiedName(decl.getNameAsString());
            }

            // 处理注解
            processAnnotations(decl, symbol);

            result.getSymbols().add(symbol);
            symbolMap.put(symbol.getQualifiedName(), symbol);

            super.visit(decl, arg);
        }

        @Override
        public void visit(AnnotationMemberDeclaration decl, Void arg) {
            CodeSymbol symbol = new CodeSymbol();
            applyIdentity(symbol, memberKeyBuilder(CodeSymbolKind.FIELD, decl.getNameAsString(), java.util.Collections.emptyList(), decl));
            symbol.setKind(CodeSymbolKind.FIELD); // 注解成员作为字段处理
            symbol.setName(decl.getNameAsString());
            symbol.setAccessModifier(CodeAccessModifier.PUBLIC);
            symbol.setDeprecated(hasDeprecatedAnnotation(decl));
            symbol.setDocumentation(getJavadoc(decl.getComment()));

            // 位置信息
            decl.getRange().ifPresent(range -> {
                symbol.setLine(range.begin.line);
                symbol.setColumn(range.begin.column);
                symbol.setEndLine(range.end.line);
                symbol.setEndColumn(range.end.column);
            });

            String enumFieldType = decl.getType().asString();
            symbol.setFieldType(enumFieldType);
            symbol.setRawFieldType(extractRawType(enumFieldType));

            // 设置所属类型
            if (currentTypeSymbol != null) {
                symbol.setDeclaringSymbolId(currentTypeSymbol.getId());
                symbol.setQualifiedName(currentTypeSymbol.getQualifiedName() + "." + decl.getNameAsString());
            } else {
                symbol.setQualifiedName(decl.getNameAsString());
            }

            result.getSymbols().add(symbol);
            symbolMap.put(symbol.getQualifiedName(), symbol);

            super.visit(decl, arg);
        }

        @Override
        public void visit(MethodCallExpr expr, Void arg) {
            // 提取方法调用信息
            CodeMethodCall call = new CodeMethodCall();
            call.setId(UUID.randomUUID().toString());
            call.setMethodName(expr.getNameAsString());
            call.setProvenance(enableSymbolResolution ? EdgeProvenance.SYMBOL_SOLVER : EdgeProvenance.AST_EXTRACTION);

            // 位置信息
            expr.getRange().ifPresent(range -> {
                call.setLine(range.begin.line);
                call.setColumn(range.begin.column);
            });

            // 设置调用方（当前所在的方法）
            if (currentMethodSymbol != null) {
                call.setCallerId(currentMethodSymbol.getId());
            }

            // 提取调用上下文（scope）
            expr.getScope().ifPresent(scope -> {
                call.setContext(scope.toString());
            });

            // ========== 符号解析：获取被调用方法的全限定名 ==========
            if (enableSymbolResolution) {
                try {
                    ResolvedMethodDeclaration resolved = expr.resolve();

                    // 获取被调用方法的全限定名
                    String qualifiedName = resolved.getQualifiedName();
                    call.setCalleeQualifiedName(qualifiedName);

                    // 获取精确的参数类型
                    if (resolved.getNumberOfParams() > 0) {
                        String paramTypes = java.util.stream.IntStream.range(0, resolved.getNumberOfParams())
                                .mapToObj(i -> resolved.getParam(i).getType().describe())
                                .collect(java.util.stream.Collectors.joining(", "));
                        call.setArgumentTypes(paramTypes);
                    }

                    // 获取返回类型
                    call.setCallType(resolved.getReturnType().describe());

                } catch (Exception e) {
                    if (LOG.isDebugEnabled()) {
                        LOG.debug("Failed to resolve method call: {} at {}",
                                expr.getNameAsString(),
                                expr.getRange().map(r -> r.begin.line + ":" + r.begin.column).orElse("unknown"),
                                e);
                    }

                    // 降级处理：提取参数表达式作为参数类型
                    if (!expr.getArguments().isEmpty()) {
                        String args = expr.getArguments().stream()
                                .map(a -> a.toString())
                                .reduce((a, b) -> a + ", " + b)
                                .orElse("");
                        call.setArgumentTypes(args);
                    }
                }
            } else {
                // 未启用符号解析
                if (!expr.getArguments().isEmpty()) {
                    String args = expr.getArguments().stream()
                            .map(a -> a.toString())
                            .reduce((a, b) -> a + ", " + b)
                            .orElse("");
                    call.setArgumentTypes(args);
                }
            }

            // 应用过滤器，只有通过过滤的调用才记录
            if (methodCallFilter == null || methodCallFilter.test(call)) {
                result.getCalls().add(call);
            }

            super.visit(expr, arg);
        }

        @Override
        public void visit(ObjectCreationExpr expr, Void arg) {
            String typeName = expr.getType().getNameAsString();
            CodeSymbol typeSymbol = symbolMap.get(typeName);
            if (typeSymbol == null) {
                for (CodeSymbol s : symbolMap.values()) {
                    if (s.getKind() == CodeSymbolKind.CLASS && s.getName() != null && s.getName().equals(typeName)) {
                        typeSymbol = s;
                        break;
                    }
                }
            }
            if (typeSymbol != null && currentMethodSymbol != null) {
                CodeMethodCall instantiateCall = new CodeMethodCall();
                instantiateCall.setId(UUID.randomUUID().toString());
                instantiateCall.setCallerId(currentMethodSymbol.getId());
                instantiateCall.setCalleeId(typeSymbol.getId());
                instantiateCall.setCalleeQualifiedName(typeSymbol.getQualifiedName());
                instantiateCall.setMethodName("<init>");
                instantiateCall.setCallType("CONSTRUCTOR");
                instantiateCall.setProvenance(enableSymbolResolution ? EdgeProvenance.SYMBOL_SOLVER : EdgeProvenance.AST_EXTRACTION);
                expr.getRange().ifPresent(range -> {
                    instantiateCall.setLine(range.begin.line);
                    instantiateCall.setColumn(range.begin.column);
                });
                instantiateCall.setConfidence(null);
                Map<String, Object> meta = new LinkedHashMap<>();
                meta.put("referenceKind", "INSTANTIATES");
                instantiateCall.setMetadata(JsonTool.stringify(meta));
                result.getCalls().add(instantiateCall);
            }
            super.visit(expr, arg);
        }

        /**
         * 从类型声明创建符号信息
         */
        private CodeSymbol createSymbolFromTypeDecl(TypeDeclaration<?> decl, CodeSymbolKind kind) {
            CodeSymbol symbol = new CodeSymbol();
            applyIdentity(symbol, typeKeyBuilder(decl, kind));
            symbol.setKind(kind);
            symbol.setName(decl.getNameAsString());
            CodeAccessModifier declAccess = getAccessModifier(decl.getModifiers());
            symbol.setAccessModifier(declAccess);
            symbol.setDeprecated(hasDeprecatedAnnotation(decl));
            symbol.setDocumentation(getJavadoc(decl.getComment()));
            symbol.setExportedFlag(declAccess == CodeAccessModifier.PUBLIC || declAccess == CodeAccessModifier.PROTECTED);

            // 位置信息
            decl.getRange().ifPresent(range -> {
                symbol.setLine(range.begin.line);
                symbol.setColumn(range.begin.column);
                symbol.setEndLine(range.end.line);
                symbol.setEndColumn(range.end.column);
            });

            // 构建全限定名
            String qualifiedName = decl.getFullyQualifiedName().orElse(decl.getNameAsString());
            symbol.setQualifiedName(qualifiedName);

            // 类/接口特有属性
            if (decl instanceof ClassOrInterfaceDeclaration) {
                ClassOrInterfaceDeclaration cid = (ClassOrInterfaceDeclaration) decl;
                symbol.setAbstractFlag(cid.isAbstract());
                symbol.setFinalFlag(cid.isFinal());

                // 父类（仅对类）
                if (!cid.isInterface() && cid.getExtendedTypes().isNonEmpty()) {
                    symbol.setSuperClassName(cid.getExtendedTypes().get(0).getNameAsString());
                }
            }

            // 设置父符号（嵌套类）
            if (currentTypeSymbol != null) {
                symbol.setParentId(currentTypeSymbol.getId());
            }

            result.getSymbols().add(symbol);
            symbolMap.put(qualifiedName, symbol);

            return symbol;
        }

        /**
         * 处理注解
         */
        private void processAnnotations(NodeWithAnnotations<?> node, CodeSymbol annotatedSymbol) {
            for (AnnotationExpr annotation : node.getAnnotations()) {
                CodeAnnotationUsage usage = new CodeAnnotationUsage();
                usage.setId(UUID.randomUUID().toString());
                usage.setAnnotationTypeQualifiedName(annotation.getNameAsString());
                usage.setAnnotatedSymbolId(annotatedSymbol.getId());

                annotation.getRange().ifPresent(range -> {
                    usage.setLine(range.begin.line);
                    usage.setColumn(range.begin.column);
                });

                if (annotation instanceof NormalAnnotationExpr) {
                    NormalAnnotationExpr nae = (NormalAnnotationExpr) annotation;
                    Map<String, Object> attrs = new HashMap<>();
                    nae.getPairs().forEach(pair -> attrs.put(pair.getNameAsString(), annotationValueToString(pair.getValue())));
                    usage.setAttributes(toJson(attrs));
                } else if (annotation instanceof SingleMemberAnnotationExpr) {
                    SingleMemberAnnotationExpr smae = (SingleMemberAnnotationExpr) annotation;
                    usage.setAttributes(toJson(Map.of("value", annotationValueToString(smae.getMemberValue()))));
                }

                usage.setProvenance(EdgeProvenance.AST_EXTRACTION);
                result.getAnnotationUsages().add(usage);
            }
        }

        private Object annotationValueToString(Expression expr) {
            if (expr instanceof StringLiteralExpr) {
                return ((StringLiteralExpr) expr).getValue();
            }
            return expr.toString();
        }

        /**
         * 获取访问修饰符
         */
        private CodeAccessModifier getAccessModifier(List<com.github.javaparser.ast.Modifier> modifiers) {
            for (com.github.javaparser.ast.Modifier mod : modifiers) {
                switch (mod.getKeyword()) {
                    case PUBLIC:
                        return CodeAccessModifier.PUBLIC;
                    case PROTECTED:
                        return CodeAccessModifier.PROTECTED;
                    case PRIVATE:
                        return CodeAccessModifier.PRIVATE;
                    default:
                        break;
                }
            }
            return CodeAccessModifier.PACKAGE_PRIVATE;
        }

        /**
         * 检查是否有@Deprecated注解
         */
        private boolean hasDeprecatedAnnotation(NodeWithAnnotations<?> node) {
            return node.getAnnotations().stream()
                    .anyMatch(a -> a.getNameAsString().equals("Deprecated")
                            || a.getNameAsString().equals("java.lang.Deprecated"));
        }

        /**
         * 获取Javadoc注释
         */
        private String getJavadoc(Optional<com.github.javaparser.ast.comments.Comment> comment) {
            return comment.filter(c -> c instanceof JavadocComment)
                    .map(c -> c.getContent())
                    .orElse(null);
        }

        /**
         * 构建方法签名
         */
        private String buildMethodSignature(MethodDeclaration decl) {
            StringBuilder sb = new StringBuilder();
            sb.append(decl.getNameAsString()).append("(");
            List<com.github.javaparser.ast.body.Parameter> params = decl.getParameters();
            for (int i = 0; i < params.size(); i++) {
                if (i > 0) sb.append(", ");
                sb.append(params.get(i).getType().asString());
                if (params.get(i).isVarArgs()) {
                    sb.append("...");
                }
            }
            sb.append(")");
            return sb.toString();
        }

        /**
         * 构建构造器签名
         */
        private String buildConstructorSignature(ConstructorDeclaration decl) {
            StringBuilder sb = new StringBuilder();
            sb.append(decl.getNameAsString()).append("(");
            List<com.github.javaparser.ast.body.Parameter> params = decl.getParameters();
            for (int i = 0; i < params.size(); i++) {
                if (i > 0) sb.append(", ");
                sb.append(params.get(i).getType().asString());
                if (params.get(i).isVarArgs()) {
                    sb.append("...");
                }
            }
            sb.append(")");
            return sb.toString();
        }

        /**
         * 简单的JSON转换
         */
        private String toJson(Map<String, Object> map) {
            return JsonTool.stringify(map);
        }

        private CodeSymbol findSymbolByShortName(String shortName) {
            for (CodeSymbol s : symbolMap.values()) {
                if (CodeSymbolKind.isTypeKind(s.getKind()) && s.getName() != null && s.getName().equals(shortName)) {
                    return s;
                }
            }
            return null;
        }

        private String extractRoutePath(AnnotationExpr annotation) {
            if (annotation instanceof NormalAnnotationExpr) {
                NormalAnnotationExpr nae = (NormalAnnotationExpr) annotation;
                for (var pair : nae.getPairs()) {
                    if (pair.getNameAsString().equals("path") || pair.getNameAsString().equals("value")) {
                        String val = pair.getValue().toString();
                        return val.replaceAll("^\"|\"$", "");
                    }
                }
            } else if (annotation instanceof SingleMemberAnnotationExpr) {
                SingleMemberAnnotationExpr smae = (SingleMemberAnnotationExpr) annotation;
                String val = smae.getMemberValue().toString();
                return val.replaceAll("^\"|\"$", "");
            }
            return "";
        }



        private void extractSpringRoutes(ClassOrInterfaceDeclaration classDecl) {
            String classPrefix = "";
            for (AnnotationExpr annot : classDecl.getAnnotations()) {
                if (routeConvention.classPrefixAnnotations().contains(annot.getNameAsString())) {
                    classPrefix = extractRoutePath(annot);
                    break;
                }
            }

            for (MethodDeclaration methodDecl : classDecl.getMethods()) {
                for (AnnotationExpr annot : methodDecl.getAnnotations()) {
                    String annotName = annot.getNameAsString();
                    if (routeConvention.mappingAnnotations().contains(annotName)) {
                        String methodPath = extractRoutePath(annot);
                        String fullPath = (classPrefix + "/" + methodPath)
                                .replaceAll("/+", "/")
                                .replaceAll("/$", "");
                        if (fullPath.isEmpty()) fullPath = "/";

                        String httpMethod = routeConvention.httpMethodFor(annotName);

                        CodeSymbol methodSymbol = symbolMap.get(
                                classDecl.getFullyQualifiedName().orElse("") + "." + methodDecl.getNameAsString());

                        CodeRouteInfo route = new CodeRouteInfo();
                        route.setHttpMethod(httpMethod);
                        route.setRoutePath(fullPath);
                        route.setHandlerSymbolId(methodSymbol != null ? methodSymbol.getId() : null);
                        route.setHandlerQualifiedName(methodSymbol != null ? methodSymbol.getQualifiedName() : null);
                        result.getRoutes().add(route);

                        if (methodSymbol != null) {
                            Map<String, Object> routeExt = new LinkedHashMap<>();
                            routeExt.put("routePath", fullPath);
                            routeExt.put("httpMethod", httpMethod);
                            String existingExt = methodSymbol.getExtData();
                            if (existingExt != null && !existingExt.isEmpty()) {
                                try {
                                    Object parsed = JsonTool.parseNonStrict(existingExt);
                                    if (parsed instanceof Map) {
                                        @SuppressWarnings("unchecked")
                                        Map<String, Object> merged = new LinkedHashMap<>((Map<String, Object>) parsed);
                                        merged.put("routePath", fullPath);
                                        merged.put("httpMethod", httpMethod);
                                        methodSymbol.setExtData(JsonTool.stringify(merged));
                                        continue;
                                    }
                                } catch (Exception e) {
                                    LOG.debug("Failed to parse Spring route annotation", e);
                                }
                            }
                            methodSymbol.setExtData(JsonTool.stringify(routeExt));
                        }
                    }
                }
            }
        }
    }

    private static String extractRawType(String typeText) {
        if (typeText == null) return null;
        int idx = typeText.indexOf('<');
        return idx >= 0 ? typeText.substring(0, idx) : typeText;
    }
}
