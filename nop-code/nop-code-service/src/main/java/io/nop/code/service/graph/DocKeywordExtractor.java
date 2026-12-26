package io.nop.code.service.graph;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.nop.code.core.graph.CallGraph;
import io.nop.code.core.graph.SymbolTable;
import io.nop.code.core.model.CodeSymbol;
import io.nop.code.core.semantic.CodeSemanticEdge;
import io.nop.code.core.semantic.EdgeConfidence;
import io.nop.code.core.semantic.ISemanticEdgeExtractor;
import io.nop.code.core.semantic.SemanticRelationType;
/**
 * Extracts semantic edges based on documentation keyword overlap.
 * Symbols with significant keyword overlap in their documentation get
 * a conceptually_related_to edge.
 */
public class DocKeywordExtractor implements ISemanticEdgeExtractor {

    private static final Logger LOG = LoggerFactory.getLogger(DocKeywordExtractor.class);

    private static final double OVERLAP_THRESHOLD = 0.5;
    private static final int MIN_KEYWORDS = 2;
    private static final int MAX_SYMBOLS = 5000;
    // W-13 (plan 2565, adjudication H / facility F2): output cap aligned with the
    // AnnotationPatternExtractor MAX_EDGES convention (same-unit oracle)
    private static final int DEFAULT_MAX_EDGES = 50000;

    private volatile int maxEdges = DEFAULT_MAX_EDGES;
    private volatile boolean lastRunTruncated;

    void setMaxEdgesForTest(int maxEdges) {
        this.maxEdges = maxEdges;
    }

    /** observable truncation flag of the most recent extract() run (F2 form #1) */
    boolean isLastRunTruncated() {
        return lastRunTruncated;
    }

    @Override
    public String getExtractorId() {
        return "doc-keyword";
    }

    @Override
    public List<CodeSemanticEdge> extract(SymbolTable symbolTable, CallGraph callGraph) {
        List<CodeSymbol> symbols = new ArrayList<>(symbolTable.getAll());
        List<CodeSemanticEdge> edges = new ArrayList<>();
        Set<String> seen = new HashSet<>();

        // Only consider symbols with documentation
        List<CodeSymbol> withDocs = new ArrayList<>();
        for (CodeSymbol sym : symbols) {
            if (sym.getDocumentation() != null && !sym.getDocumentation().isEmpty()) {
                withDocs.add(sym);
            }
        }

        if (withDocs.size() > MAX_SYMBOLS) {
            LOG.warn("DocKeywordExtractor: truncating from {} to {} symbols with docs to prevent O(N^2) explosion",
                    withDocs.size(), MAX_SYMBOLS);
            withDocs = withDocs.subList(0, MAX_SYMBOLS);
        }

        lastRunTruncated = false;
        // 每个符号的文档关键词集合仅提取一次（O(N)），避免 O(N^2) 内重复拆分与正则分配
        int count = withDocs.size();
        List<Set<String>> keywordSets = new ArrayList<>(count);
        for (int i = 0; i < count; i++)
            keywordSets.add(extractKeywords(withDocs.get(i).getDocumentation()));

        outer:
        for (int i = 0; i < count; i++) {
            Set<String> keywords1 = keywordSets.get(i);
            if (keywords1.size() < MIN_KEYWORDS) continue;
            String id1 = withDocs.get(i).getId();

            for (int j = i + 1; j < count; j++) {
                Set<String> keywords2 = keywordSets.get(j);
                if (keywords2.size() < MIN_KEYWORDS) continue;

                Set<String> smaller = keywords1.size() <= keywords2.size() ? keywords1 : keywords2;
                Set<String> larger = smaller == keywords1 ? keywords2 : keywords1;
                int intersectionSize = 0;
                for (String kw : smaller) {
                    if (larger.contains(kw))
                        intersectionSize++;
                }
                if (intersectionSize < MIN_KEYWORDS) continue;

                int unionSize = keywords1.size() + keywords2.size() - intersectionSize;
                double overlap = unionSize == 0 ? 0 : (double) intersectionSize / unionSize;
                if (overlap >= OVERLAP_THRESHOLD) {
                    if (edges.size() >= maxEdges) {
                        // W-13: O(N^2) output guard — truncate + WARN + flag
                        LOG.warn("nop.code.extractor-edges-capped:extractor={},cap={},symbolCount={}",
                                getExtractorId(), maxEdges, count);
                        lastRunTruncated = true;
                        break outer;
                    }
                    String id2 = withDocs.get(j).getId();
                    String edgeKey = id1 + "|" + id2;
                    if (seen.add(edgeKey)) {
                        Set<String> intersection = new HashSet<>(keywords1);
                        intersection.retainAll(keywords2);
                        CodeSemanticEdge edge = new CodeSemanticEdge();
                        edge.setId(UUID.randomUUID().toString());
                        edge.setSourceSymbolId(id1);
                        edge.setTargetSymbolId(id2);
                        edge.setDirected(false);
                        edge.setRelationType(SemanticRelationType.CONCEPTUALLY_RELATED_TO);
                        edge.setConfidence(EdgeConfidence.EXTRACTED);
                        edge.setConfidenceScore(overlap);
                        edge.setRationale("Shared doc keywords: " + String.join(", ", intersection));
                        edge.setExtractorId(getExtractorId());
                        edges.add(edge);
                    }
                }
            }
        }

        return edges;
    }

    @Override
    public boolean requiresLlm() {
        return false;
    }

    private Set<String> extractKeywords(String documentation) {
        if (documentation == null) return Collections.emptySet();
        Set<String> keywords = new HashSet<>();
        String[] words = documentation.toLowerCase().split("[\\s,.;:!?()\\[\\]{}\"']+");
        for (String word : words) {
            if (word.length() >= 3 && !isStopWord(word)) {
                keywords.add(word);
            }
        }
        return keywords;
    }

    private static final Set<String> STOP_WORDS = Set.of(
            "the", "and", "for", "this", "that", "with", "from", "are", "was",
            "were", "been", "have", "has", "had", "will", "would", "could",
            "should", "may", "might", "shall", "can", "not", "but", "also",
            "into", "over", "only", "than", "then", "when", "what", "how",
            "all", "each", "does", "get", "got", "use", "used", "using",
            "such", "here", "more", "some", "very", "just", "because",
            "about", "which", "their", "other", "after", "before"
    );

    private boolean isStopWord(String word) {
        return STOP_WORDS.contains(word);
    }
}
