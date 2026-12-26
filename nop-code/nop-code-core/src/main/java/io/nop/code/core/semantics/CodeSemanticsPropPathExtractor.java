package io.nop.code.core.semantics;

import java.util.List;

import io.nop.code.core.graph.CallGraph;
import io.nop.code.core.graph.SymbolTable;
import io.nop.code.core.model.CodeFileAnalysisResult;
import io.nop.code.core.semantic.CodeSemanticEdge;
import io.nop.code.core.semantic.ISemanticEdgeExtractor;

/**
 * N10.1 集成点 ①：将 {@link CodeSemanticsEngine#extractStringPropEdges} 接入
 * {@code ProjectAnalyzer} 既有的 extractor 注册通道（{@code registerSemanticExtractor}
 * → 全量/流式两条路径的 {@code runFileResultExtractors}）。
 *
 * <p>产出 INFERRED {@code REFERENCES_PROPERTY} 边；无法确定性解析的上下文经
 * {@link CodeSemanticsApplicationReport} 登记 unresolved（由 ProjectAnalyzer 以
 * WARN 汇总输出，不静默丢弃）。</p>
 */
public class CodeSemanticsPropPathExtractor implements ISemanticEdgeExtractor {

    public static final String EXTRACTOR_ID = "code-semantics-prop-path";

    private final CodeSemanticsEngine engine;

    public CodeSemanticsPropPathExtractor(CodeSemanticsEngine engine) {
        this.engine = engine;
    }

    @Override
    public String getExtractorId() {
        return EXTRACTOR_ID;
    }

    @Override
    public List<CodeSemanticEdge> extract(SymbolTable symbolTable, CallGraph callGraph) {
        return List.of();
    }

    @Override
    public List<CodeSemanticEdge> extractFromFileResults(List<CodeFileAnalysisResult> fileResults,
                                                         SymbolTable symbolTable) {
        CodeSemanticsApplicationReport report = new CodeSemanticsApplicationReport();
        List<CodeSemanticEdge> edges = engine.extractStringPropEdges(fileResults, symbolTable, report);
        for (String unresolved : report.getUnresolved()) {
            org.slf4j.LoggerFactory.getLogger(CodeSemanticsPropPathExtractor.class)
                    .debug("code-semantics unresolved: {}", unresolved);
        }
        return edges;
    }

    @Override
    public boolean requiresLlm() {
        return false;
    }
}
