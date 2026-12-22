package io.nop.code.core.semantics;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import io.nop.code.core.analyzer.ProjectAnalysisResult;
import io.nop.code.core.graph.SymbolTable;
import io.nop.code.core.model.CodeFileAnalysisResult;
import io.nop.code.core.model.CodeSymbol;
import io.nop.code.core.model.CodeSymbolKind;
import io.nop.code.core.semantic.CodeSemanticEdge;
import io.nop.code.core.semantic.SemanticRelationType;
import io.nop.commons.util.StringHelper;

/**
 * N10.4 (plan 40)：rename 影响面规划器（设计 §3.4 契约的 core 侧过渡查询/规划面，
 * 非 nop-refactor 引擎）。仅消费 §3.2 产出（符号/边/unresolved 登记/fileResults 结构化
 * 通道），无二次解析。
 *
 * <p>各面定位手段（按 `rename.propagate` 清单取面）：</p>
 * <ul>
 *   <li>{@code accessors}——owner 的 accessor METHOD 符号所在文件；</li>
 *   <li>{@code direct_refs}——fileResults.getUsages() 匹配 owner QN（禁文本重解析）；</li>
 *   <li>{@code constants}——CONSTANT 符号名按词元精确匹配 {@code PROP_<NAME>}；</li>
 *   <li>{@code owner_model}——orm.xml 面 glob 上下文命中的文件（unresolved 字符串契约
 *       锚点 {@code matched file '<path>'}，R1 MAJOR-2 裁定）+ ownerModel glob 文件；</li>
 *   <li>{@code string_prop_paths}——INFERRED REFERENCES_PROPERTY 边 source 所在文件；</li>
 *   <li>{@code selection_refs}——selection role unresolved 登记文件（无则空面，标注原因）。</li>
 * </ul>
 * 禁改路由：文件命中 forbiddenEdit glob → {@code redirect-to-model} + hint；否则 {@code edit}。
 */
public final class RefactorImpactPlanner {

    public static final String ACTION_EDIT = "edit";
    public static final String ACTION_REDIRECT_TO_MODEL = "redirect-to-model";

    /** unresolved 字符串承载文件路径的固定锚点（裁定契约，测试钉住）。 */
    public static final String UNRESOLVED_FILE_ANCHOR = "matched file '";

    public static RefactorImpactPlan plan(ProjectAnalysisResult analysis,
                                          List<CodeFileAnalysisResult> fileResults,
                                          CodeSemanticsEngine engine, String target) {
        CodeSemanticsApplicationReport report = new CodeSemanticsApplicationReport();
        List<CodeSemanticEdge> edges = engine.extractStringPropEdges(fileResults,
                analysis.getGlobalSymbolTable(), report);
        List<String> globs = engine.getForbiddenEditGlobs();
        List<RefactorPolicyRule.ForbiddenEditRule> forbiddenRules = engine.getForbiddenEdits();
        Set<String> faces = new LinkedHashSet<>(engine.getRenamePropagateTargets(target));
        if (faces.isEmpty())
            faces.add("accessors");

        String upper = target.toUpperCase(Locale.ROOT);
        Map<String, Set<String>> faceFiles = new LinkedHashMap<>();
        for (String face : faces)
            faceFiles.put(face, new LinkedHashSet<>());

        for (String face : faces) {
            switch (face) {
                case "accessors" -> collectAccessorFiles(analysis, target, faceFiles.get(face));
                case "direct_refs" -> collectDirectRefFiles(fileResults, analysis, target, faceFiles.get(face));
                case "constants" -> collectConstantFiles(analysis, upper, faceFiles.get(face));
                case "owner_model" -> collectOrmFiles(analysis, fileResults, report, faceFiles.get(face));
                case "string_prop_paths" -> collectEdgeSourceFiles(analysis, edges, fileResults, target, faceFiles.get(face));
                case "selection_refs" -> collectSelectionFiles(report, faceFiles.get(face));
                default -> { /* 未知面：保留空集并按 zero-face 原因标注 */ }
            }
        }

        return buildPlan(faceFiles, globs, faces, forbiddenRules);
    }

    private static RefactorImpactPlan buildPlan(Map<String, Set<String>> faceFiles, List<String> globs,
                                                Set<String> faces,
                                                List<RefactorPolicyRule.ForbiddenEditRule> forbiddenRules) {
        Set<String> allFiles = new LinkedHashSet<>();
        faceFiles.values().forEach(allFiles::addAll);
        List<RefactorImpactPlan.FileAction> actions = new ArrayList<>();
        for (String file : allFiles) {
            String action = ACTION_EDIT;
            String hint = null;
            for (RefactorPolicyRule.ForbiddenEditRule rule : forbiddenRules) {
                for (String glob : rule.pathGlob().split(",")) {
                    if (CodeSemanticsEngine.globMatches(glob.trim(), file)) {
                        action = rule.action();
                        hint = StringHelper.isEmpty(rule.hint()) ? hint : rule.hint();
                        break;
                    }
                }
            }
            actions.add(new RefactorImpactPlan.FileAction(file, action, hint));
        }
        Map<String, String> zeroFaces = new HashMap<>();
        for (Map.Entry<String, Set<String>> e : faceFiles.entrySet()) {
            if (e.getValue().isEmpty())
                zeroFaces.put(e.getKey(), "zero-face: no " + e.getKey() + " references found for this target in the analyzed set");
        }
        return new RefactorImpactPlan(allFiles, actions, zeroFaces);
    }

    private static void collectAccessorFiles(ProjectAnalysisResult analysis, String target, Set<String> out) {
        String cap = Character.toUpperCase(target.charAt(0)) + target.substring(1);
        SymbolTable table = analysis.getGlobalSymbolTable();
        for (CodeSymbol symbol : (Collection<CodeSymbol>) table.getAll()) {
            if (symbol.getKind() != CodeSymbolKind.METHOD)
                continue;
            String n = symbol.getName();
            if (n.equals("get" + cap) || n.equals("set" + cap) || n.equals("is" + cap)) {
                addSymbolFile(symbol, out);
            }
        }
    }

    private static void collectDirectRefFiles(List<CodeFileAnalysisResult> fileResults,
                                              ProjectAnalysisResult analysis, String target, Set<String> out) {
        SymbolTable table = analysis.getGlobalSymbolTable();
        // owner = 目标 PROPERTY 符号的 parent
        for (CodeSymbol symbol : (Collection<CodeSymbol>) table.getAll()) {
            if (symbol.getKind() != CodeSymbolKind.PROPERTY
                    || !target.equals(symbol.getName()) || symbol.getParentId() == null)
                continue;
            CodeSymbol owner = table.getById(symbol.getParentId());
            if (owner == null || owner.getQualifiedName() == null)
                continue;
            for (CodeFileAnalysisResult file : fileResults) {
                if (file.getUsages() == null)
                    continue;
                for (var usage : file.getUsages()) {
                    if (owner.getQualifiedName().equals(usage.getTargetQualifiedName())
                            || owner.getId().equals(usage.getResolvedTargetId())) {
                        out.add(file.getFilePath());
                    }
                }
            }
        }
    }

    private static void collectConstantFiles(ProjectAnalysisResult analysis, String upper, Set<String> out) {
        String token = "_" + upper + "_";
        for (CodeSymbol symbol : (Collection<CodeSymbol>) analysis.getGlobalSymbolTable().getAll()) {
            if (symbol.getKind() != CodeSymbolKind.CONSTANT || symbol.getName() == null)
                continue;
            String n = symbol.getName().toUpperCase(Locale.ROOT);
            if (n.equals("PROP_" + upper) || n.startsWith("PROP_" + upper + "_")
                    || n.endsWith(token) || n.contains(token) || n.equals(upper))
                addSymbolFile(symbol, out);
        }
    }

    private static void collectOrmFiles(ProjectAnalysisResult analysis, List<CodeFileAnalysisResult> fileResults,
                                        CodeSemanticsApplicationReport report, Set<String> out) {
        for (CodeFileAnalysisResult file : fileResults) {
            if (file.getFilePath() != null && file.getFilePath().endsWith(".orm.xml"))
                out.add(file.getFilePath());
        }
        for (String u : report.getUnresolved()) {
            int i = u.indexOf(UNRESOLVED_FILE_ANCHOR);
            if (i >= 0 && u.endsWith(".orm.xml\"")) {
                int start = i + UNRESOLVED_FILE_ANCHOR.length();
                int end = u.lastIndexOf('"');
                if (end > start)
                    out.add(u.substring(start, end));
            }
        }
    }

    private static void collectEdgeSourceFiles(ProjectAnalysisResult analysis,
                                               List<CodeSemanticEdge> edges,
                                               List<CodeFileAnalysisResult> fileResults,
                                               String target, Set<String> out) {
        Set<String> sourceIds = new LinkedHashSet<>();
        // 目标 PROPERTY 符号（按属性名匹配）→ 其 id 上的 INFERRED 边
        Set<String> propIds = new LinkedHashSet<>();
        for (CodeSymbol symbol : (Collection<CodeSymbol>) analysis.getGlobalSymbolTable().getAll()) {
            if (symbol.getKind() == CodeSymbolKind.PROPERTY && target.equals(symbol.getName())
                    && symbol.getId() != null)
                propIds.add(symbol.getId());
        }
        for (CodeSemanticEdge e : edges) {
            if (e.getRelationType() == SemanticRelationType.REFERENCES_PROPERTY
                    && propIds.contains(e.getTargetSymbolId()))
                sourceIds.add(e.getSourceSymbolId());
        }
        for (CodeFileAnalysisResult file : fileResults) {
            if (file.getSymbols() == null)
                continue;
            for (CodeSymbol s : file.getSymbols()) {
                if (sourceIds.contains(s.getId()) || sourceIds.contains(s.getQualifiedName())) {
                    out.add(file.getFilePath());
                    break;
                }
            }
        }
    }

    private static void collectSelectionFiles(CodeSemanticsApplicationReport report, Set<String> out) {
        for (String u : report.getUnresolved()) {
            if (!u.contains("selection"))
                continue;
            int i = u.indexOf(UNRESOLVED_FILE_ANCHOR);
            if (i >= 0) {
                int start = i + UNRESOLVED_FILE_ANCHOR.length();
                int end = u.lastIndexOf('"');
                if (end > start)
                    out.add(u.substring(start, end));
            }
        }
    }

    private static void addSymbolFile(CodeSymbol symbol, Set<String> out) {
        if (symbol.getFilePath() != null)
            out.add(symbol.getFilePath());
    }

    /** 面文件集键规范化（防 Symbols 无 file 时的静默丢失）。 */
    static Set<String> normalize(Collection<String> paths) {
        Set<String> out = new LinkedHashSet<>();
        for (String p : paths) {
            if (!StringHelper.isEmpty(p))
                out.add(p);
        }
        return out;
    }
}
