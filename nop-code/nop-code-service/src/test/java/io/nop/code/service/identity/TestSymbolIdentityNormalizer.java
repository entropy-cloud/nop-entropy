package io.nop.code.service.identity;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import io.nop.code.core.model.CodeAnnotationUsage;
import io.nop.code.core.model.CodeDataFlow;
import io.nop.code.core.model.CodeFileAnalysisResult;
import io.nop.code.core.model.CodeInheritance;
import io.nop.code.core.model.CodeMethodCall;
import io.nop.code.core.model.CodeRelationType;
import io.nop.code.core.model.CodeSymbol;
import io.nop.code.core.model.CodeSymbolKind;
import io.nop.code.core.model.CodeUnresolvedRef;
import io.nop.code.core.model.CodeUsage;
import io.nop.code.core.model.CodeUsageKind;
import io.nop.code.core.semantic.CodeSemanticEdge;
import io.nop.code.core.semantic.SemanticRelationType;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Derived-entity normalization: ids come from the edge key (endpoint natural keys + source
 * order), so two rebuilds agree while parallel edges stay distinct.
 */
class TestSymbolIdentityNormalizer {

    private final SymbolIdentityNormalizer normalizer = new SymbolIdentityNormalizer();

    private static CodeSymbol symbol(String id, String key) {
        CodeSymbol symbol = new CodeSymbol();
        symbol.setId(id);
        symbol.setSymbolKey(key);
        symbol.setKind(CodeSymbolKind.METHOD);
        symbol.setName(id);
        return symbol;
    }

    private static CodeFileAnalysisResult fixture() {
        CodeFileAnalysisResult result = new CodeFileAnalysisResult();
        result.setFilePath("A.java");
        result.getSymbols().add(symbol("sym-type", "K-TYPE"));
        result.getSymbols().add(symbol("sym-m1", "K-M1"));

        CodeMethodCall call = new CodeMethodCall();
        call.setId("random-call-1");
        call.setCallerId("sym-m1");
        call.setCalleeId("sym-type");
        call.setMethodName("run");
        result.getCalls().add(call);

        CodeMethodCall parallel = new CodeMethodCall();
        parallel.setId("random-call-2");
        parallel.setCallerId("sym-m1");
        parallel.setCalleeId("sym-type");
        parallel.setMethodName("run");
        result.getCalls().add(parallel);

        CodeMethodCall unresolved = new CodeMethodCall();
        unresolved.setId("random-call-3");
        unresolved.setCallerId("sym-m1");
        unresolved.setCalleeQualifiedName("a.Missing.run");
        unresolved.setMethodName("run");
        result.getCalls().add(unresolved);

        CodeUsage usage = new CodeUsage();
        usage.setId("random-usage");
        usage.setSourceSymbolId("sym-m1");
        usage.setKind(CodeUsageKind.RETURNS);
        usage.setTargetQualifiedName("a.A");
        result.getUsages().add(usage);

        CodeInheritance inheritance = new CodeInheritance();
        inheritance.setId("random-inh");
        inheritance.setSubTypeId("sym-type");
        inheritance.setSuperTypeQualifiedName("a.Base");
        inheritance.setRelationType(CodeRelationType.EXTENDS);
        result.getInheritances().add(inheritance);

        CodeAnnotationUsage annotation = new CodeAnnotationUsage();
        annotation.setId("random-ann");
        annotation.setAnnotatedSymbolId("sym-type");
        annotation.setAnnotationTypeQualifiedName("a.Audited");
        result.getAnnotationUsages().add(annotation);

        CodeDataFlow flow = new CodeDataFlow();
        flow.setId("random-flow");
        flow.setEnclosingSymbolId("sym-m1");
        flow.setVarName("x");
        flow.setFlowKind(CodeDataFlow.FlowKind.ASSIGN);
        flow.setDefSiteKind(CodeDataFlow.DefSiteKind.PARAMETER);
        result.getDataFlows().add(flow);

        CodeUnresolvedRef ref = new CodeUnresolvedRef();
        ref.setId("random-ref");
        ref.setFromSymbolId("sym-m1");
        ref.setReferenceName("a.Unknown");
        ref.setReferenceKind(CodeUsageKind.TYPE_OF);
        result.getUnresolvedRefs().add(ref);
        return result;
    }

    private static Set<String> allIds(CodeFileAnalysisResult result) {
        Set<String> ids = new LinkedHashSet<>();
        result.getCalls().forEach((entity) -> assertTrue(ids.add(entity.getId())));
        result.getUsages().forEach((entity) -> assertTrue(ids.add(entity.getId())));
        result.getInheritances().forEach((entity) -> assertTrue(ids.add(entity.getId())));
        result.getAnnotationUsages().forEach((entity) -> assertTrue(ids.add(entity.getId())));
        result.getDataFlows().forEach((entity) -> assertTrue(ids.add(entity.getId())));
        result.getUnresolvedRefs().forEach((entity) -> assertTrue(ids.add(entity.getId())));
        return ids;
    }

    @Test
    void twoRebuildsProduceTheSameDerivedIdSet() {
        CodeFileAnalysisResult first = fixture();
        CodeFileAnalysisResult second = fixture();
        normalizer.normalize("code-0123456789abcdef", first);
        normalizer.normalize("code-0123456789abcdef", second);
        assertEquals(allIds(first), allIds(second));
        assertEquals(first.getCalls().get(0).getId(), second.getCalls().get(0).getId());
        assertEquals(first.getDataFlows().get(0).getId(), second.getDataFlows().get(0).getId());
    }

    @Test
    void parallelEdgesGetDistinctIds() {
        CodeFileAnalysisResult result = fixture();
        normalizer.normalize("code-0123456789abcdef", result);
        assertNotEquals(result.getCalls().get(0).getId(), result.getCalls().get(1).getId());
        assertNotEquals(result.getCalls().get(0).getId(), result.getCalls().get(2).getId());
    }

    @Test
    void indexScopeSeparatesIdSpaces() {
        CodeFileAnalysisResult a = fixture();
        CodeFileAnalysisResult b = fixture();
        normalizer.normalize("code-aaaaaaaaaaaaaaaa", a);
        normalizer.normalize("code-bbbbbbbbbbbbbbbb", b);
        Set<String> idsB = allIds(b);
        for (String id : allIds(a)) assertTrue(!idsB.contains(id));
    }

    private static CodeSemanticEdge semanticEdge(String source, String target, SemanticRelationType relation,
                                                 String extractor, String rationale, double score) {
        CodeSemanticEdge edge = new CodeSemanticEdge();
        edge.setId(java.util.UUID.randomUUID().toString());
        edge.setSourceSymbolId(source);
        edge.setTargetSymbolId(target);
        edge.setRelationType(relation);
        edge.setExtractorId(extractor);
        edge.setRationale(rationale);
        edge.setConfidenceScore(score);
        return edge;
    }

    @Test
    void semanticEdgeIdsAreIndependentOfExtractionOrder() {
        Map<String, String> keys = new HashMap<>();
        keys.put("s1", "K-S1");
        keys.put("s2", "K-S2");
        keys.put("s3", "K-S3");

        List<CodeSemanticEdge> first = new java.util.ArrayList<>(List.of(
                semanticEdge("s1", "s2", SemanticRelationType.SEMANTICALLY_SIMILAR_TO, "name-sim", "similar a", 0.5),
                semanticEdge("s1", "s2", SemanticRelationType.SEMANTICALLY_SIMILAR_TO, "name-sim", "similar b", 0.5),
                semanticEdge("s1", "s3", SemanticRelationType.CONCEPTUALLY_RELATED_TO, "doc-keyword", "related", 0.2)));
        List<CodeSemanticEdge> second = new java.util.ArrayList<>(List.of(
                semanticEdge("s1", "s3", SemanticRelationType.CONCEPTUALLY_RELATED_TO, "doc-keyword", "related", 0.2),
                semanticEdge("s1", "s2", SemanticRelationType.SEMANTICALLY_SIMILAR_TO, "name-sim", "similar b", 0.5),
                semanticEdge("s1", "s2", SemanticRelationType.SEMANTICALLY_SIMILAR_TO, "name-sim", "similar a", 0.5)));

        normalizer.normalizeSemanticEdges("code-0123456789abcdef", first, keys);
        normalizer.normalizeSemanticEdges("code-0123456789abcdef", second, keys);
        Set<String> firstIds = new LinkedHashSet<>();
        for (CodeSemanticEdge edge : first) firstIds.add(edge.getId());
        Set<String> secondIds = new LinkedHashSet<>();
        for (CodeSemanticEdge edge : second) secondIds.add(edge.getId());
        assertEquals(firstIds, secondIds);
        // the same content keeps the same id regardless of its input position
        Map<String, String> idByRationale = new HashMap<>();
        for (CodeSemanticEdge edge : first) idByRationale.put(edge.getRationale(), edge.getId());
        for (CodeSemanticEdge edge : second) assertEquals(idByRationale.get(edge.getRationale()), edge.getId());
    }

    @Test
    void everyDerivedEntityGetsAUniqueId() {
        CodeFileAnalysisResult result = fixture();
        normalizer.normalize("code-0123456789abcdef", result);
        // 3 calls + usage + inheritance + annotation + flow + unresolved ref
        assertEquals(8, allIds(result).size());
    }
}
