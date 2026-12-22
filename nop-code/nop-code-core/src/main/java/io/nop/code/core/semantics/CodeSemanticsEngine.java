package io.nop.code.core.semantics;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import io.nop.code.core.analyzer.ProjectAnalysisResult;
import io.nop.code.core.graph.SymbolTable;
import io.nop.code.core.model.CodeFileAnalysisResult;
import io.nop.code.core.model.CodeSymbol;
import io.nop.code.core.model.CodeSymbolKind;
import io.nop.commons.util.StringHelper;

/**
 * N10.1: {@code code-semantics} 规则引擎（设计
 * {@code ai-dev/design/nop-code/platform-semantics-design.md} §3.2）。
 *
 * <p>装载多个 {@link CodeSemanticsModel}（装载序 = 传入序），在符号解析后的语义
 * 应用阶段消费。两个消费面：</p>
 * <ul>
 *   <li>{@link #applySymbolSemantics(ProjectAnalysisResult, List)}（集成点 ②）——
 *       propertyMapping 归一（METHOD accessor → PROPERTY 符号，kind=PROPERTY，
 *       key 以属性名为准）与 classFold 折叠（三重佐证下成员归属重定向，
 *       原始 parentId 保留在 extData 供审计）；</li>
 *   <li>{@link #extractStringPropEdges(List, SymbolTable)}（集成点 ① 的引擎侧，
 *       经 {@link CodeSemanticsPropPathExtractor} 进入 extractor 通道）——
 *       stringPropPath 上下文中的字符串属性路径 → INFERRED REFERENCES_PROPERTY 边。</li>
 * </ul>
 *
 * <p>命名空间隔离与冲突消解（设计 §4.2）：多模型同 id 规则以装载序先到先得；
 * 同一 accessor 命中不同属性名时按 特异性（带 exclude/appliesTo 约束者胜）→
 * 装载序 消解，消解不掉的登记 AMBIGUOUS，不静默取舍。refactorPolicy 规则装载
 * 后仅提供查询（{@link #getForbiddenEditGlobs()}），rename 执行属 N10.4。</p>
 */
public final class CodeSemanticsEngine {

    /** extData 键：折叠前的原始 parentId（审计位）。 */
    public static final String EXT_ORIGINAL_PARENT_ID = "semantics.originalParentId";
    /** extData 键：折叠规则 id。 */
    public static final String EXT_FOLD_RULE_ID = "semantics.foldRuleId";
    /** extData 键：查询默认过滤标记（implementation-detail）。 */
    public static final String EXT_VISIBILITY = "semantics.visibility";
    /** extData 键：归一规则与 accessor 清单。 */
    public static final String EXT_PROPERTY_MAPPING = "semantics.propertyMapping";

    private final List<CodeSemanticsModel> models;

    public CodeSemanticsEngine(List<CodeSemanticsModel> models) {
        this.models = models == null ? List.of() : List.copyOf(models);
    }

    public List<CodeSemanticsModel> getModels() {
        return models;
    }

    /**
     * 集成点 ②：符号视图归一 + 折叠投影。直接修改传入 analysis 的 SymbolTable
     * （新增 PROPERTY 符号 / 成员归属重定向 + extData 审计位），返回审计面。
     */
    public CodeSemanticsApplicationReport applySymbolSemantics(ProjectAnalysisResult analysis,
                                                               List<CodeFileAnalysisResult> fileResults) {
        CodeSemanticsApplicationReport report = new CodeSemanticsApplicationReport();
        if (models.isEmpty())
            return report;
        applyPropertyMappings(analysis, fileResults, report);
        applyClassFolds(analysis, fileResults, report);
        return report;
    }

    private void applyPropertyMappings(ProjectAnalysisResult analysis, List<CodeFileAnalysisResult> fileResults,
                                       CodeSemanticsApplicationReport report) {
        Collection<CodeSymbol> all = analysis.getGlobalSymbolTable().getAll();
        // (ownerQn + "#" + accessorName) → resolved [rule, propName]；跨模型冲突消解用
        Map<String, PropertyResolution> resolved = new HashMap<>();
        // N10.2 (plan 38)：继承边索引（subType symbol id → superType QN 列表），层级解析 exclude 用
        Map<String, List<String>> inheritanceBySubType = collectInheritances(fileResults);

        for (CodeSymbol symbol : all) {
            if (symbol.getKind() != CodeSymbolKind.METHOD || StringHelper.isEmpty(symbol.getName()))
                continue;
            String ownerQn = ownerQualifiedName(symbol, analysis);
            CodeSymbol ownerSymbol = ownerSymbol(symbol, analysis);
            for (CodeSemanticsModel model : models) {
                for (PropertyMappingRule rule : model.getPropertyMappings()) {
                    if (!languageMatches(rule.language(), symbol.getLanguage()))
                        continue;
                    PropertyMappingRule.AccessorRule accessor = matchAccessor(rule, symbol.getName());
                    if (accessor == null) {
                        if (isExcluded(rule, symbol.getName(), ownerQn, ownerSymbol, analysis,
                                inheritanceBySubType))
                            report.incrementAccessorExcluded();
                        continue;
                    }
                    if (isExcluded(rule, symbol.getName(), ownerQn, ownerSymbol, analysis,
                            inheritanceBySubType)) {
                        report.incrementAccessorExcluded();
                        continue;
                    }
                    String propName = propertyName(symbol.getName(), accessor);
                    if (StringHelper.isEmpty(propName))
                        continue;
                    String key = ownerQn + "#" + symbol.getName();
                    PropertyResolution existing = resolved.get(key);
                    if (existing != null) {
                        if (!existing.propName.equals(propName)) {
                            // 消解：特异性（带约束的 accessor/rule）优先，其次装载序（先到先得）
                            PropertyResolution winner = moreSpecific(accessor, rule, existing)
                                    ? new PropertyResolution(rule, model, propName)
                                    : existing;
                            resolved.put(key, winner);
                            report.incrementConflictsResolved();
                            report.registerAmbiguous("accessor '" + symbol.getName() + "' on '" + ownerQn
                                    + "' maps to both '" + existing.propName + "' and '" + propName
                                    + "'; resolved to '" + winner.propName + "' (specificity then load order)");
                        }
                        continue;
                    }
                    resolved.put(key, new PropertyResolution(rule, model, propName));
                }
            }
        }

        // 去重：同一 owner+prop 只创建一个 PROPERTY 符号（accessor 不单独成 key）
        Map<String, CodeSymbol> created = new LinkedHashMap<>();
        for (Map.Entry<String, PropertyResolution> entry : resolved.entrySet()) {
            String key = entry.getKey();
            PropertyResolution resolution = entry.getValue();
            int hash = key.indexOf('#');
            String ownerQn = key.substring(0, hash);
            String accessorName = key.substring(hash + 1);
            String propQn = ownerQn + "#prop:" + resolution.propName();
            CodeSymbol propSymbol = created.get(propQn);
            if (propSymbol == null) {
                CodeSymbol existing = analysis.getGlobalSymbolTable().getByQualifiedName(propQn);
                if (existing != null) {
                    propSymbol = existing;
                    report.incrementPropertySymbolsReused();
                } else {
                    propSymbol = new CodeSymbol();
                    // N10.2：id = 确定性哈希（36 字符域，沿 SymbolIds 约定；全 QN 超出列宽）
                    String propNaturalKey = "prop:" + propQn;
                    propSymbol.setId(io.nop.code.core.identity.SymbolIds.edgeId(
                            io.nop.code.core.identity.SymbolIds.UNSCOPED, propNaturalKey));
                    propSymbol.setQualifiedName(propQn);
                    // 符号身份（symbol-identity 设计）：PROPERTY 的 key 以属性名为准，
                    // accessor 不单独成 key；确定性 key 供持久化 NOT-NULL 约束
                    propSymbol.setSymbolKey(propNaturalKey);
                    propSymbol.setSymbolKeyVersion(1);
                    propSymbol.setName(resolution.propName());
                    propSymbol.setKind(CodeSymbolKind.PROPERTY);
                    CodeSymbol owner = analysis.getGlobalSymbolTable().getByQualifiedName(ownerQn);
                    propSymbol.setParentId(owner == null ? null : owner.getId());
                    propSymbol.setExtData(EXT_PROPERTY_MAPPING + "={\"ruleId\":\"" + resolution.rule().id()
                            + "\",\"accessor\":\"" + accessorName + "\"}");
                    analysis.getGlobalSymbolTable().add(propSymbol);
                    // N10.2 (plan 38, R-audit Fix)：PROPERTY 符号必须随 owner 所在文件的
                    // fileResult 持久化——否则生产索引路径上 INFERRED 边引用未持久化符号，
                    // 触发 NOP_CODE_SEMANTIC_EDGE 完整性冲突
                    attachToOwnerFile(propSymbol, ownerQn, fileResults);
                    report.incrementPropertySymbolsCreated();
                }
                created.put(propQn, propSymbol);
            }
        }
    }

    private static void attachToOwnerFile(CodeSymbol propSymbol, String ownerQn,
                                          List<CodeFileAnalysisResult> fileResults) {
        if (fileResults == null)
            return;
        for (CodeFileAnalysisResult file : fileResults) {
            if (file.getSymbols() == null)
                continue;
            for (CodeSymbol symbol : file.getSymbols()) {
                if (ownerQn.equals(symbol.getQualifiedName())) {
                    file.getSymbols().add(propSymbol);
                    return;
                }
            }
        }
    }

    private void applyClassFolds(ProjectAnalysisResult analysis, List<CodeFileAnalysisResult> fileResults,
                                 CodeSemanticsApplicationReport report) {
        SymbolTable table = analysis.getGlobalSymbolTable();
        Set<String> filePaths = collectFilePaths(fileResults);

        for (CodeSemanticsModel model : models) {
            for (ClassFoldRule rule : model.getClassFolds()) {
                String subclassToken = literalToken(rule.subclassPattern());
                String baseToken = literalToken(rule.baseNamePattern());
                if (subclassToken == null || baseToken == null) {
                    report.registerUnresolved("classFold '" + rule.id()
                            + "' declares patterns other than a single {base} token; skipped (fail-closed registration)");
                    continue;
                }
                for (CodeSymbol symbol : table.getAll()) {
                    if (symbol.getKind() != CodeSymbolKind.CLASS || StringHelper.isEmpty(symbol.getSuperClassName()))
                        continue;
                    String subName = symbol.getName();
                    String baseName = symbol.getSuperClassName();
                    if (!matchesToken(rule.subclassPattern(), subName, subclassToken)
                            || !matchesToken(rule.baseNamePattern(), baseName, baseToken))
                        continue; // 命名约定不成立：普通继承不折叠
                    // N10.3：基类解析沿 resolveClassSymbol（包上下文/QN/简名回退），
                    // 支持 superClassName 为 FQN 或简名两种提取形态
                    CodeSymbol baseClass = resolveClassSymbol(analysis, baseName, symbol);
                    if (baseClass == null)
                        continue;
                    if (rule.guard().baseInGenDir()
                            && (baseClass.getFilePath() == null || !baseClass.getFilePath().contains("_gen")))
                        continue; // 佐证之二不成立：手写 _ 前缀类不折叠
                    if (rule.guard().sourceModelExists() && !sourceModelExists(rule, filePaths))
                        continue; // 佐证之三不成立：无源模型文件
                    foldClass(rule, symbol, baseClass, table, report);
                }
            }
        }
    }

    private void foldClass(ClassFoldRule rule, CodeSymbol subClass, CodeSymbol baseClass,
                           SymbolTable table, CodeSemanticsApplicationReport report) {
        int redirected = 0;
        for (CodeSymbol member : table.getAll()) {
            if (member.getParentId() != null && member.getParentId().equals(baseClass.getId())) {
                String original = member.getParentId();
                member.setParentId(subClass.getId());
                member.setExtData(appendExt(member.getExtData(),
                        EXT_ORIGINAL_PARENT_ID + "=" + original));
                redirected++;
            }
        }
        baseClass.setExtData(appendExt(baseClass.getExtData(),
                EXT_VISIBILITY + "=" + rule.visibility().generatedClass(),
                EXT_FOLD_RULE_ID + "=" + rule.id()));
        report.incrementClassesFolded();
        report.incrementMembersRedirected(redirected);
    }

    /**
     * stringPropPath 引擎：按 context 匹配文件/调用点，解析字符串属性路径段到
     * PROPERTY 符号。确定性解析失败登记 unresolved，不静默丢弃。
     */
    public List<io.nop.code.core.semantic.CodeSemanticEdge> extractStringPropEdges(
            List<CodeFileAnalysisResult> fileResults, SymbolTable symbolTable,
            CodeSemanticsApplicationReport report) {
        List<io.nop.code.core.semantic.CodeSemanticEdge> edges = new ArrayList<>();
        if (models.isEmpty())
            return edges;
        for (CodeFileAnalysisResult file : fileResults) {
            String filePath = file.getFilePath();
            if (filePath == null)
                continue;
            String source = file.getSourceCode();
            String declClassQn = declaredClassName(file);
            for (CodeSemanticsModel model : models) {
                for (StringPropPathRule rule : model.getStringPropPaths()) {
                    for (StringPropPathRule.PropPathContext context : rule.contexts()) {
                        List<String> literals = matchContext(context, filePath, source, rule.id(), report);
                        for (String literal : literals) {
                            for (String segment : splitPropPath(literal)) {
                                io.nop.code.core.semantic.CodeSemanticEdge edge =
                                        resolvePropRef(symbolTable, declClassQn, segment, rule.id());
                                if (edge != null) {
                                    edges.add(edge);
                                    report.incrementPropEdges(1);
                                }
                            }
                        }
                    }
                }
            }
        }
        return edges;
    }

    private io.nop.code.core.semantic.CodeSemanticEdge resolvePropRef(SymbolTable table,
                                                                      String declClassQn, String propName,
                                                                      String ruleId) {
        if (declClassQn == null) {
            return null; // glob 上下文（xmeta/orm 等）无确定 owner：不产边，见 unresolved 登记
        }
        String propQn = declClassQn + "#prop:" + propName;
        io.nop.code.core.semantic.CodeSemanticEdge edge = new io.nop.code.core.semantic.CodeSemanticEdge();
        CodeSymbol target = table.getByQualifiedName(propQn);
        if (target == null) {
            return null;
        }
        CodeSymbol source = table.getByQualifiedName(declClassQn);
        edge.setSourceSymbolId(source != null ? source.getId() : declClassQn);
        edge.setTargetSymbolId(target.getId());
        edge.setDirected(true);
        edge.setRelationType(io.nop.code.core.semantic.SemanticRelationType.REFERENCES_PROPERTY);
        edge.setConfidence(io.nop.code.core.semantic.EdgeConfidence.INFERRED);
        edge.setProvenance(io.nop.code.core.model.EdgeProvenance.FRAMEWORK_INFERENCE);
        edge.setExtractorId("code-semantics:" + ruleId);
        edge.setRationale("string property path context from code-semantics rule " + ruleId);
        return edge;
    }

    private List<String> matchContext(StringPropPathRule.PropPathContext context, String filePath,
                                      String source, String ruleId, CodeSemanticsApplicationReport report) {
        List<String> literals = new ArrayList<>();
        if (!StringHelper.isEmpty(context.fileGlob())) {
            if (globMatches(context.fileGlob(), filePath)) {
                // glob 上下文无确定性 owner：命中即登记 unresolved 审计（不产边）
                report.registerUnresolved("stringPropPath '" + ruleId + "' matched file '" + filePath
                        + "' by fileGlob; no deterministic owner class to resolve the property reference");
            }
            return literals;
        }
        // call 上下文：在源码中定位 callName("literal"...) 形态的第一实参字符串字面量。
        // call 值形如 `fqn.Class#m1,m2`（设计 §3.1）：类前缀仅作文档性限定，方法段支持逗号分隔。
        if (!StringHelper.isEmpty(context.call()) && source != null) {
            String[] callParts = context.call().split("#");
            String methodSegment = callParts[callParts.length - 1];
            for (String methodName : methodSegment.split(",")) {
                String name = methodName.trim();
                if (!name.isEmpty())
                    literals.addAll(findFirstStringArgs(source, name, 8));
            }
        }
        return literals;
    }

    /**
     * refactorPolicy 查询面：全部装载模型的禁改 glob 并集（rename 执行属 N10.4）。
     */
    public List<String> getForbiddenEditGlobs() {
        List<String> globs = new ArrayList<>();
        for (CodeSemanticsModel model : models) {
            for (RefactorPolicyRule policy : model.getRefactorPolicies()) {
                for (RefactorPolicyRule.ForbiddenEditRule edit : policy.forbiddenEdits()) {
                    for (String glob : edit.pathGlob().split(","))
                        globs.add(glob.trim());
                }
            }
        }
        return globs;
    }

    /**
     * N10.4 (plan 40)：完整禁改规则清单（glob + action + hint），供影响面路由使用。
     */
    public List<RefactorPolicyRule.ForbiddenEditRule> getForbiddenEdits() {
        List<RefactorPolicyRule.ForbiddenEditRule> rules = new ArrayList<>();
        for (CodeSemanticsModel model : models) {
            for (RefactorPolicyRule policy : model.getRefactorPolicies()) {
                rules.addAll(policy.forbiddenEdits());
            }
        }
        return rules;
    }

    public List<String> getRenamePropagateTargets(String target) {
        List<String> targets = new ArrayList<>();
        for (CodeSemanticsModel model : models) {
            for (RefactorPolicyRule policy : model.getRefactorPolicies()) {
                for (RefactorPolicyRule.RenameRule rename : policy.renames()) {
                    if (rename.target().equals(target) && !StringHelper.isEmpty(rename.propagate()))
                        for (String t : rename.propagate().split(","))
                            targets.add(t.trim());
                }
            }
        }
        return targets;
    }

    // ---- helpers ----

    private record PropertyResolution(PropertyMappingRule rule, CodeSemanticsModel model, String propName) {
    }

    private static boolean moreSpecific(PropertyMappingRule.AccessorRule accessor, PropertyMappingRule rule,
                                        PropertyResolution existing) {
        int score = accessor.appliesTo() != null ? 1 : 0;
        score += rule.excludes().isEmpty() ? 0 : 1;
        PropertyMappingRule.AccessorRule existingAccessor = null;
        for (PropertyMappingRule.AccessorRule a : existing.rule().accessors()) {
            if (a.appliesTo() != null)
                existingAccessor = a;
        }
        int existingScore = existing.rule().excludes().isEmpty() ? 0 : 1;
        if (existingAccessor != null)
            existingScore += 1;
        return score > existingScore;
    }

    private static String ownerQualifiedName(CodeSymbol method, ProjectAnalysisResult analysis) {
        if (method.getParentId() != null) {
            CodeSymbol owner = analysis.getGlobalSymbolTable().getById(method.getParentId());
            if (owner != null && owner.getQualifiedName() != null)
                return owner.getQualifiedName();
        }
        if (method.getQualifiedName() != null) {
            int dot = method.getQualifiedName().lastIndexOf('.');
            int hash = method.getQualifiedName().indexOf('#');
            if (hash > 0)
                return method.getQualifiedName().substring(0, hash);
            if (dot > 0)
                return method.getQualifiedName().substring(0, dot);
        }
        return method.getQualifiedName() == null ? "" : method.getQualifiedName();
    }

    private static boolean languageMatches(String ruleLanguage, String symbolLanguage) {
        if (StringHelper.isEmpty(ruleLanguage) || "*".equals(ruleLanguage))
            return true;
        if (StringHelper.isEmpty(symbolLanguage))
            return true;
        return ruleLanguage.equalsIgnoreCase(symbolLanguage);
    }

    private static PropertyMappingRule.AccessorRule matchAccessor(PropertyMappingRule rule, String methodName) {
        for (PropertyMappingRule.AccessorRule accessor : rule.accessors()) {
            if (accessorMatches(accessor, methodName))
                return accessor;
        }
        return null;
    }

    /** pattern 形态限定为「字面量前缀 + {name} + 可选字面量后缀」，如 get{name}。 */
    private static boolean accessorMatches(PropertyMappingRule.AccessorRule accessor, String methodName) {
        String prefix = literalToken(accessor.pattern());
        if (prefix == null || !methodName.startsWith(prefix) || methodName.length() <= prefix.length())
            return false;
        int close = accessor.pattern().indexOf('}');
        if (close < 0)
            return false;
        String suffix = accessor.pattern().substring(close + 1);
        if (suffix.isEmpty())
            return true;
        return methodName.endsWith(suffix) && methodName.length() > prefix.length() + suffix.length();
    }

    /**
     * N10.2 (plan 38)：exclude 命中为**层级感知**——除声明类 QN 直接匹配外，沿
     * superClassName 链与继承边（CodeInheritance，implements/extends）做有界祖先
     * 解析后再匹配 exclude.owner。真实实体链
     * {@code NopCodeFile -> DynamicOrmEntity -> OrmEntity implements IOrmEntity}
     * 必须命中 {@code getId}@{@code io.nop.orm.IOrmEntity} 豁免（plan 37 版本仅比对
     * 声明类 QN，对真实实体全量 no-op——closure audit 前发现的契约缺口）。
     */
    private boolean isExcluded(PropertyMappingRule rule, String methodName, String ownerQn,
                               CodeSymbol ownerSymbol, ProjectAnalysisResult analysis,
                               Map<String, List<String>> inheritanceBySubType) {
        for (PropertyMappingRule.ExcludeRule exclude : rule.excludes()) {
            if (!methodName.equals(exclude.pattern()))
                continue;
            if (StringHelper.isEmpty(exclude.owner()))
                return true;
            if (ownerOrAncestorMatches(exclude.owner(), ownerSymbol, analysis, inheritanceBySubType))
                return true;
        }
        return false;
    }

    private boolean ownerOrAncestorMatches(String owner, CodeSymbol ownerSymbol,
                                           ProjectAnalysisResult analysis,
                                           Map<String, List<String>> inheritanceBySubType) {
        java.util.ArrayDeque<CodeSymbol> queue = new java.util.ArrayDeque<>();
        java.util.Set<String> visited = new java.util.HashSet<>();
        if (ownerSymbol != null)
            queue.add(ownerSymbol);
        int depth = 0;
        while (!queue.isEmpty() && depth < 32) {
            CodeSymbol cur = queue.poll();
            depth++;
            if (cur.getQualifiedName() != null && typeRefMatches(cur.getQualifiedName(), owner))
                return true;
            // superClassName 链
            if (!StringHelper.isEmpty(cur.getSuperClassName())) {
                if (typeRefMatches(cur.getSuperClassName(), owner))
                    return true;
                CodeSymbol superSym = resolveClassSymbol(analysis, cur.getSuperClassName(), cur);
                if (superSym != null && visited.add(superSym.getId()))
                    queue.add(superSym);
            }
            // 继承边（implements/extends，经 CodeInheritance）
            if (cur.getId() != null) {
                for (String superQn : inheritanceBySubType.getOrDefault(cur.getId(), List.of())) {
                    if (typeRefMatches(superQn, owner))
                        return true;
                    CodeSymbol superSym = analysis.getGlobalSymbolTable().getByQualifiedName(superQn);
                    if (superSym == null)
                        superSym = resolveClassSymbol(analysis, simpleName(superQn), cur);
                    if (superSym != null && visited.add(superSym.getId()))
                        queue.add(superSym);
                }
            }
        }
        return false;
    }

    private CodeSymbol ownerSymbol(CodeSymbol method, ProjectAnalysisResult analysis) {
        if (method.getParentId() != null)
            return analysis.getGlobalSymbolTable().getById(method.getParentId());
        return null;
    }

    private CodeSymbol resolveClassSymbol(ProjectAnalysisResult analysis, String className,
                                          CodeSymbol context) {
        SymbolTable table = analysis.getGlobalSymbolTable();
        if (className == null)
            return null;
        if (context != null && context.getQualifiedName() != null) {
            int dot = context.getQualifiedName().lastIndexOf('.');
            if (dot > 0) {
                CodeSymbol sym = table.getByQualifiedName(
                        context.getQualifiedName().substring(0, dot + 1) + className);
                if (sym != null)
                    return sym;
            }
        }
        CodeSymbol byQn = table.getByQualifiedName(className);
        if (byQn != null)
            return byQn;
        // findBaseClass 按简名匹配
        return findBaseClass(table, simpleName(className));
    }

    /** 类型引用匹配：全等 / 任一方向的后缀段匹配 / 简名相等。 */
    static boolean typeRefMatches(String typeRef, String owner) {
        if (typeRef == null || owner == null)
            return false;
        if (typeRef.equals(owner) || typeRef.endsWith("." + owner) || owner.endsWith("." + typeRef))
            return true;
        return simpleName(typeRef).equals(simpleName(owner));
    }

    private static String simpleName(String qn) {
        if (qn == null)
            return "";
        int dot = qn.lastIndexOf('.');
        return dot < 0 ? qn : qn.substring(dot + 1);
    }

    private static Map<String, List<String>> collectInheritances(List<CodeFileAnalysisResult> fileResults) {
        Map<String, List<String>> map = new HashMap<>();
        if (fileResults == null)
            return map;
        for (CodeFileAnalysisResult file : fileResults) {
            if (file.getInheritances() == null)
                continue;
            for (io.nop.code.core.model.CodeInheritance inh : file.getInheritances()) {
                if (inh.getSubTypeId() != null && !StringHelper.isEmpty(inh.getSuperTypeQualifiedName()))
                    map.computeIfAbsent(inh.getSubTypeId(), k -> new ArrayList<>())
                            .add(inh.getSuperTypeQualifiedName());
            }
        }
        return map;
    }

    private static String propertyName(String methodName, PropertyMappingRule.AccessorRule accessor) {
        String prefix = literalToken(accessor.pattern());
        if (prefix == null || !methodName.startsWith(prefix))
            return null;
        int close = accessor.pattern().indexOf('}');
        String suffix = accessor.pattern().substring(close + 1);
        String name = methodName.substring(prefix.length());
        if (!suffix.isEmpty()) {
            if (!name.endsWith(suffix))
                return null;
            name = name.substring(0, name.length() - suffix.length());
        }
        if (name.isEmpty())
            return null;
        String style = accessor.propStyle();
        if (style == null || "camelLower".equals(style))
            return Character.toLowerCase(name.charAt(0)) + name.substring(1);
        return name;
    }

    /** "{base}" → "base"（唯一 token），其他形态返回 null。 */
    private static String literalToken(String pattern) {
        if (pattern == null)
            return null;
        int open = pattern.indexOf('{');
        int close = pattern.indexOf('}');
        if (open < 0 || close <= open)
            return pattern;
        // 允许且仅允许一个 {token}；返回 token 前的字面量
        return pattern.substring(0, open);
    }

    private static boolean matchesToken(String pattern, String name, String literal) {
        int open = pattern.indexOf('{');
        if (open < 0)
            return pattern.equals(name);
        int close = pattern.indexOf('}');
        if (close < 0)
            return false;
        String suffix = pattern.substring(close + 1);
        return name.startsWith(literal) && name.length() > literal.length()
                && name.endsWith(suffix)
                && name.length() >= literal.length() + suffix.length() + 1;
    }

    private static CodeSymbol findBaseClass(SymbolTable table, String baseName) {
        for (CodeSymbol symbol : table.getAll()) {
            if (baseName.equals(symbol.getName())
                    && (symbol.getKind() == CodeSymbolKind.CLASS))
                return symbol;
        }
        return null;
    }

    private static boolean sourceModelExists(ClassFoldRule rule, Set<String> filePaths) {
        String glob = rule.ownerModel() == null ? null : rule.ownerModel().glob();
        if (StringHelper.isEmpty(glob))
            return false;
        for (String path : filePaths) {
            if (globMatches(glob, path))
                return true;
        }
        return false;
    }

    /** 简化 glob：仅支持双星前缀（跨目录）与单星（段内）通配。 */
    static boolean globMatches(String glob, String path) {
        // N10.3：段级 glob 匹配（** 跨段，* 段内），无正则转义歧义
        return globSegs(glob.split("/"), 0, path.split("/"), 0);
    }

    private static boolean globSegs(String[] g, int gi, String[] p, int pi) {
        while (true) {
            if (gi == g.length)
                return pi == p.length;
            if (g[gi].equals("**")) {
                for (int k = pi; k <= p.length; k++) {
                    if (globSegs(g, gi + 1, p, k))
                        return true;
                }
                return false;
            }
            if (pi == p.length)
                return false;
            if (!globSeg(g[gi], p[pi]))
                return false;
            gi++;
            pi++;
        }
    }

    private static boolean globSeg(String glob, String seg) {
        if (!glob.contains("*"))
            return glob.equals(seg);
        String[] parts = glob.split("\\*", -1);
        if (!seg.startsWith(parts[0]))
            return false;
        int pos = parts[0].length();
        for (int i = 1; i < parts.length - 1; i++) {
            int idx = seg.indexOf(parts[i], pos);
            if (idx < 0)
                return false;
            pos = idx + parts[i].length();
        }
        return seg.length() - pos >= parts[parts.length - 1].length()
                && seg.endsWith(parts[parts.length - 1]);
    }

    private static Set<String> collectFilePaths(List<CodeFileAnalysisResult> fileResults) {
        Set<String> paths = new java.util.HashSet<>();
        if (fileResults != null) {
            for (CodeFileAnalysisResult file : fileResults) {
                if (file.getFilePath() != null)
                    paths.add(file.getFilePath());
            }
        }
        return paths;
    }

    private static String declaredClassName(CodeFileAnalysisResult file) {
        for (CodeSymbol symbol : file.getSymbols()) {
            if (symbol.getKind() == CodeSymbolKind.CLASS && symbol.getQualifiedName() != null)
                return symbol.getQualifiedName();
        }
        return null;
    }

    private static List<String> splitPropPath(String literal) {
        List<String> segments = new ArrayList<>();
        for (String segment : literal.split("\\.")) {
            if (!segment.isEmpty())
                segments.add(segment);
        }
        return segments;
    }

    /** 源码中定位 `methodName("...")` 形态的前 N 个字符串字面量实参。 */
    private static List<String> findFirstStringArgs(String source, String methodName, int limit) {
        List<String> result = new ArrayList<>();
        String needle = methodName + "(\"";
        int idx = 0;
        while (result.size() < limit && (idx = source.indexOf(needle, idx)) >= 0) {
            int start = idx + needle.length();
            int end = source.indexOf('"', start);
            if (end < 0)
                break;
            result.add(source.substring(start, end));
            idx = end;
        }
        return result;
    }

    private static String appendExt(String extData, String... entries) {
        StringBuilder sb = new StringBuilder(extData == null ? "" : extData);
        for (String entry : entries) {
            if (sb.length() > 0)
                sb.append(';');
            sb.append(entry);
        }
        return sb.toString();
    }

    private static String lower(String s) {
        return s == null ? null : s.toLowerCase(Locale.ROOT);
    }
}
