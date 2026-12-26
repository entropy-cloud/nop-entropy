package io.nop.code.service.graph;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.nop.code.core.graph.CallGraph;
import io.nop.code.core.graph.SymbolTable;
import io.nop.code.core.model.CodeSymbol;
import io.nop.code.core.model.CodeSymbolKind;
import io.nop.code.core.semantic.CodeSemanticEdge;
import io.nop.code.core.semantic.EdgeConfidence;
import io.nop.code.core.semantic.ISemanticEdgeExtractor;
import io.nop.code.core.semantic.SemanticRelationType;
/**
 * Extracts semantic edges based on symbol name similarity.
 * Symbols with similar names (normalized, Levenshtein/Jaccard) that are not
 * connected via calls/inheritance get a semantically_similar_to edge.
 *
 * W-13 (plan 2565, adjudication H / facility F2): output edges are capped at
 * {@link #DEFAULT_MAX_EDGES} (aligned with the AnnotationPatternExtractor MAX_EDGES
 * convention — the same-unit asymmetric-guard oracle). Reaching the cap truncates +
 * structured WARN + observable flag. The cap is an instance field with a package setter
 * (default = the compile-time constant, production zero diff).
 */
public class NameSimilarityExtractor implements ISemanticEdgeExtractor {

    private static final Logger LOG = LoggerFactory.getLogger(NameSimilarityExtractor.class);

    private static final double SIMILARITY_THRESHOLD = 0.7;
    private static final int MAX_SYMBOLS = 5000;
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
        return "name-sim";
    }

    @Override
    public List<CodeSemanticEdge> extract(SymbolTable symbolTable, CallGraph callGraph) {
        List<CodeSymbol> symbols = new ArrayList<>(symbolTable.getAll());
        if (symbols.size() > MAX_SYMBOLS) {
            symbols = symbols.subList(0, MAX_SYMBOLS);
        }
        lastRunTruncated = false;

        Set<String> existingEdges = buildExistingEdgeSet(callGraph);
        List<CodeSemanticEdge> edges = new ArrayList<>();
        Set<String> seen = new HashSet<>();

        // 每个符号的规范化名与 token 集合仅计算一次（O(N)），避免 O(N^2) 内重复正则与集合分配
        int size = symbols.size();
        String[] normalized = new String[size];
        @SuppressWarnings("unchecked")
        Set<String>[] tokenSets = new Set[size];
        for (int i = 0; i < size; i++) {
            String n = normalizeName(symbols.get(i).getName());
            normalized[i] = n;
            if (n != null && n.length() >= 3)
                tokenSets[i] = new HashSet<>(Arrays.asList(n.split(" ")));
        }

        outer:
        for (int i = 0; i < size; i++) {
            String name1 = normalized[i];
            Set<String> tokens1 = tokenSets[i];
            if (tokens1 == null) continue;
            CodeSymbol sym1 = symbols.get(i);
            String parent1 = sym1.getParentId();
            String id1 = sym1.getId();

            for (int j = i + 1; j < size; j++) {
                Set<String> tokens2 = tokenSets[j];
                if (tokens2 == null) continue;
                String name2 = normalized[j];

                // Skip symbols from the same type (parent match)
                String parent2 = symbols.get(j).getParentId();
                if (parent1 != null && parent1.equals(parent2)) continue;

                double similarity = jaccardSimilarity(tokens1, tokens2);
                if (similarity >= SIMILARITY_THRESHOLD) {
                    // Skip if already connected via call graph (仅高相似候选才构造边键)
                    String id2 = symbols.get(j).getId();
                    String edgeKey = id1 + "|" + id2;
                    if (existingEdges.contains(edgeKey) || !seen.add(edgeKey)) continue;

                    if (edges.size() >= maxEdges) {
                        // W-13: O(N^2) output guard — truncate + WARN + flag (asymmetric
                        // vs AnnotationPatternExtractor closed)
                        LOG.warn("nop.code.extractor-edges-capped:extractor={},cap={},symbolCount={}",
                                getExtractorId(), maxEdges, size);
                        lastRunTruncated = true;
                        break outer;
                    }

                    CodeSemanticEdge edge = new CodeSemanticEdge();
                    edge.setId(UUID.randomUUID().toString());
                    edge.setSourceSymbolId(id1);
                    edge.setTargetSymbolId(id2);
                    edge.setDirected(false);
                    edge.setRelationType(SemanticRelationType.SEMANTICALLY_SIMILAR_TO);
                    edge.setConfidence(EdgeConfidence.EXTRACTED);
                    edge.setConfidenceScore(similarity);
                    edge.setRationale("Name similarity: " + name1 + " / " + name2);
                    edge.setExtractorId(getExtractorId());
                    edges.add(edge);
                }
            }
        }

        return edges;
    }

    @Override
    public boolean requiresLlm() {
        return false;
    }

    private Set<String> buildExistingEdgeSet(CallGraph callGraph) {
        Set<String> edges = new HashSet<>();
        for (String node : callGraph.getAllNodeIds()) {
            for (String callee : callGraph.getCallees(node)) {
                edges.add(node + "|" + callee);
            }
        }
        return edges;
    }

    private String normalizeName(String name) {
        if (name == null) return null;
        // 与 replaceAll("([a-z])([A-Z])", "$1 $2").replaceAll("_", " ") 等价的单遍扫描，
        // 消除每个符号对重复编译正则与构造 Pattern/Matcher 的开销
        StringBuilder sb = new StringBuilder(name.length() + 8);
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (i > 0 && isAsciiLower(name.charAt(i - 1)) && isAsciiUpper(c))
                sb.append(' ');
            sb.append(c == '_' ? ' ' : c);
        }
        return sb.toString().toLowerCase().trim();
    }

    private static boolean isAsciiLower(char c) {
        return c >= 'a' && c <= 'z';
    }

    private static boolean isAsciiUpper(char c) {
        return c >= 'A' && c <= 'Z';
    }

    private double jaccardSimilarity(Set<String> setA, Set<String> setB) {
        Set<String> smaller = setA.size() <= setB.size() ? setA : setB;
        Set<String> larger = smaller == setA ? setB : setA;
        int intersection = 0;
        for (String token : smaller) {
            if (larger.contains(token))
                intersection++;
        }
        int union = setA.size() + setB.size() - intersection;
        return union == 0 ? 0.0 : (double) intersection / union;
    }
}
