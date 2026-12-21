package io.nop.code.service.identity;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.nop.code.core.identity.EdgeKey;
import io.nop.code.core.identity.EdgeKeyBuilder;
import io.nop.code.core.identity.SymbolIds;
import io.nop.code.core.util.ExtDataHelper;
import io.nop.code.core.model.CodeAnnotationUsage;
import io.nop.code.core.model.CodeDataFlow;
import io.nop.code.core.model.CodeFileAnalysisResult;
import io.nop.code.core.model.CodeInheritance;
import io.nop.code.core.model.CodeMethodCall;
import io.nop.code.core.model.CodeSymbol;
import io.nop.code.core.model.CodeUnresolvedRef;
import io.nop.code.core.model.CodeUsage;
import io.nop.code.core.semantic.CodeSemanticEdge;

/**
 * Rewrites the ids of derived entities (calls, usages, inheritance, annotations, data flows,
 * unresolved refs, semantic edges) from their natural edge key before persistence.
 *
 * <p>The analyzers still build these entities with local ids; this normalizer is the single
 * place that turns them into deterministic ids, so every language benefits at once and a
 * second full rebuild produces the same id set. Endpoints are expressed through the symbol's
 * natural key ({@code symbolKey}, falling back to its deterministic id for model/external
 * symbols), never through a random symbol UUID. The occurrence ordinal only separates
 * parallel edges with the same endpoints and semantic role, in source order.
 */
public class SymbolIdentityNormalizer {
    public static final String EDGE_CALL = "CALL";
    public static final String EDGE_USAGE = "USAGE";
    public static final String EDGE_INHERITANCE = "INHERITANCE";
    public static final String EDGE_ANNOTATION = "ANNOTATION";
    public static final String EDGE_FLOW = "FLOW";
    public static final String EDGE_UNRESOLVED = "UNRESOLVED";
    public static final String EDGE_SEMANTIC = "SEMANTIC";

    /** Normalize one file result in place; safe to call once per result before persistence. */
    public void normalize(String indexId, CodeFileAnalysisResult result) {
        Map<String, String> keyById = new HashMap<>();
        for (CodeSymbol symbol : safe(result.getSymbols())) {
            keyById.put(symbol.getId(), symbol.getSymbolKey() != null && !symbol.getSymbolKey().isEmpty()
                    ? symbol.getSymbolKey()
                    : symbol.getId());
            // body fingerprint rides in extData so the rename matcher can compare an old
            // DB row with a new declaration without a schema change
            String fingerprint = SymbolFingerprint.of(result.getSourceCode(), symbol);
            if (fingerprint != null) {
                symbol.setBodyFingerprint(fingerprint);
                symbol.setExtData(ExtDataHelper.setBodyFingerprint(symbol.getExtData(), fingerprint));
            }
        }
        Map<String, Integer> occurrences = new HashMap<>();

        for (CodeMethodCall call : safe(result.getCalls())) {
            String from = endpoint(keyById, call.getCallerId());
            String to = call.getCalleeId() != null ? endpoint(keyById, call.getCalleeId())
                    : nullToEmpty(call.getCalleeQualifiedName());
            call.setId(edgeId(indexId, EDGE_CALL, from, to, call.getMethodName(), occurrences));
        }
        for (CodeUsage usage : safe(result.getUsages())) {
            String from = endpoint(keyById, usage.getSourceSymbolId());
            String to = usage.getResolvedTargetId() != null ? endpoint(keyById, usage.getResolvedTargetId())
                    : nullToEmpty(usage.getTargetQualifiedName());
            usage.setId(edgeId(indexId, EDGE_USAGE, from, to, usageKind(usage), occurrences));
        }
        for (CodeInheritance inheritance : safe(result.getInheritances())) {
            String from = endpoint(keyById, inheritance.getSubTypeId());
            String to = nullToEmpty(inheritance.getSuperTypeQualifiedName());
            String role = inheritance.getRelationType() == null ? null : inheritance.getRelationType().name();
            inheritance.setId(edgeId(indexId, EDGE_INHERITANCE, from, to, role, occurrences));
        }
        for (CodeAnnotationUsage annotation : safe(result.getAnnotationUsages())) {
            String from = endpoint(keyById, annotation.getAnnotatedSymbolId());
            String to = nullToEmpty(annotation.getAnnotationTypeQualifiedName());
            annotation.setId(edgeId(indexId, EDGE_ANNOTATION, from, to, null, occurrences));
        }
        for (CodeDataFlow flow : safe(result.getDataFlows())) {
            String from = endpoint(keyById, flow.getEnclosingSymbolId());
            String to = nullToEmpty(flow.getVarName()) + ":" + flow.getFlowKind() + ":" + flow.getDefSiteKind();
            flow.setId(edgeId(indexId, EDGE_FLOW, from, to, null, occurrences));
        }
        for (CodeUnresolvedRef ref : safe(result.getUnresolvedRefs())) {
            String from = endpoint(keyById, ref.getFromSymbolId());
            String to = nullToEmpty(ref.getReferenceName());
            String role = ref.getReferenceKind() == null ? null : ref.getReferenceKind().name();
            ref.setId(edgeId(indexId, EDGE_UNRESOLVED, from, to, role, occurrences));
        }
        normalizeSemanticEdges(indexId, safe(result.getSemanticEdges()), keyById);
    }

    /**
     * Project-level semantic edges are produced after the file results, by several extractors
     * iterating shared tables, so their encounter order is not stable. Ordinals are assigned
     * after sorting each base group by its content: the id set no longer depends on iteration
     * order, only on which edges exist.
     */
    public void normalizeSemanticEdges(String indexId, List<CodeSemanticEdge> edges, Map<String, String> keyById) {
        Map<String, List<CodeSemanticEdge>> groups = new LinkedHashMap<>();
        Map<CodeSemanticEdge, String> baseOf = new LinkedHashMap<>();
        for (CodeSemanticEdge edge : edges) {
            String from = endpoint(keyById, edge.getSourceSymbolId());
            String to = endpoint(keyById, edge.getTargetSymbolId());
            String role = edge.getRelationType() == null ? null : edge.getRelationType().name();
            String base = EDGE_SEMANTIC + '\u0000' + from + '\u0000' + to + '\u0000' + (role == null ? "" : role);
            baseOf.put(edge, base);
            groups.computeIfAbsent(base, k -> new ArrayList<>()).add(edge);
        }
        for (Map.Entry<String, List<CodeSemanticEdge>> group : groups.entrySet()) {
            List<CodeSemanticEdge> sorted = group.getValue();
            sorted.sort(Comparator.comparing(SymbolIdentityNormalizer::semanticTie));
            String base = group.getKey();
            String[] parts = base.split("\u0000", -1);
            for (int ordinal = 0; ordinal < sorted.size(); ordinal++) {
                EdgeKey key = EdgeKeyBuilder.create().edgeKind(parts[0]).from(parts[1]).to(parts[2])
                        .occurrenceOrdinal(ordinal).build();
                sorted.get(ordinal).setId(SymbolIds.edgeId(indexId, key));
            }
        }
    }

    private static String semanticTie(CodeSemanticEdge edge) {
        return nullToEmpty(edge.getExtractorId()) + '|'
                + (edge.getRelationType() == null ? "" : edge.getRelationType().name()) + '|'
                + nullToEmpty(edge.getRationale()) + '|' + edge.getConfidenceScore();
    }

    private static String endpoint(Map<String, String> keyById, String symbolId) {
        if (symbolId == null)
            return "";
        return keyById.getOrDefault(symbolId, symbolId);
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static String usageKind(CodeUsage usage) {
        return usage.getKind() == null ? null : usage.getKind().name();
    }

    private static String edgeId(String indexId, String edgeKind, String from, String to, String role,
                                 Map<String, Integer> occurrences) {
        String base = edgeKind + '\u0000' + from + '\u0000' + to + '\u0000' + nullToEmpty(role);
        int ordinal = occurrences.merge(base, 1, Integer::sum) - 1;
        EdgeKey key = EdgeKeyBuilder.create().edgeKind(edgeKind).from(from).to(to)
                .occurrenceOrdinal(ordinal).build();
        return SymbolIds.edgeId(indexId, key);
    }

    private static <T> List<T> safe(List<T> list) {
        return list == null ? List.of() : list;
    }
}
