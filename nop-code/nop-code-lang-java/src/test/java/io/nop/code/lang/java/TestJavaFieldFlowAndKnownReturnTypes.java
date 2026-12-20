package io.nop.code.lang.java;

import io.nop.code.core.model.CodeDataFlow;
import io.nop.code.core.model.CodeFileAnalysisResult;
import io.nop.code.core.model.CodeUnresolvedRef;
import io.nop.code.core.model.CodeUsageKind;
import io.nop.code.lang.java.analyzer.JavaFileAnalyzer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2649 Phase 3 / F-nop-code-dao-api-core-02 + F-03（Java 侧）：
 * (a) resetFlowState 不得清空类级 fieldNames —— 方法内给字段赋值必须产生
 *     DefSiteKind.FIELD / FlowKind.FIELD_ACCESS 数据流；
 * (b) void/基本类型/已知 JDK 返回类型不得登记 PENDING unresolvedRef（白名单裁定）。
 */
class TestJavaFieldFlowAndKnownReturnTypes {

    private JavaFileAnalyzer analyzer;

    @BeforeEach
    void setUp() {
        analyzer = new JavaFileAnalyzer();
    }

    private static final String FIELD_SOURCE =
            "package io.nop.test;\n" +
            "public class Counter {\n" +
            "    private int total;\n" +
            "    private String name;\n" +
            "    public void add(int delta) { total = total + delta; }\n" +
            "    public void rename(String next) { String old = name; name = next; }\n" +
            "}\n";

    private static final String RETURNS_SOURCE =
            "package io.nop.test;\n" +
            "public class Api {\n" +
            "    public String getName() { return \"x\"; }\n" +
            "    public int getCount() { return 1; }\n" +
            "    public boolean isReady() { return true; }\n" +
            "    public void run() {}\n" +
            "    public <T> T pick(T value) { return value; }\n" +
            "    public Mystery missing() { return null; }\n" +
            "}\n";

    @Test
    void fieldAssignmentProducesFieldAccessFlow() {
        CodeFileAnalysisResult result = analyzer.analyze("Counter.java", FIELD_SOURCE);

        assertTrue(result.getDataFlows().stream().anyMatch(f ->
                        f.getDefSiteKind() == CodeDataFlow.DefSiteKind.FIELD
                                && "total".equals(f.getVarName())),
                "assignment to field 'total' must produce a FIELD def site, got: "
                        + result.getDataFlows().stream()
                        .map(f -> f.getVarName() + "/" + f.getDefSiteKind() + "/" + f.getFlowKind())
                        .toList());

        assertTrue(result.getDataFlows().stream().anyMatch(f ->
                        f.getFlowKind() == CodeDataFlow.FlowKind.FIELD_ACCESS
                                && "total".equals(f.getVarName())),
                "field def-use must produce a FIELD_ACCESS flow kind");

        assertTrue(result.getDataFlows().stream().anyMatch(f ->
                        f.getDefSiteKind() == CodeDataFlow.DefSiteKind.FIELD
                                && "name".equals(f.getVarName())),
                "assignment to field 'name' must produce a FIELD def site");
    }

    @Test
    void localAssignmentStillLocal() {
        CodeFileAnalysisResult result = analyzer.analyze("Counter.java", FIELD_SOURCE);
        assertTrue(result.getDataFlows().stream().anyMatch(f ->
                        f.getDefSiteKind() == CodeDataFlow.DefSiteKind.PARAMETER
                                && "delta".equals(f.getVarName())),
                "parameter flows must be unaffected by the field-scope fix");
    }

    @Test
    void knownReturnTypesNotRegisteredAsPending() {
        CodeFileAnalysisResult result = analyzer.analyze("Api.java", RETURNS_SOURCE);

        assertFalse(result.getUnresolvedRefs().stream().anyMatch(r ->
                        r.getReferenceKind() == CodeUsageKind.RETURNS
                                && ("String".equals(r.getReferenceName())
                                || "int".equals(r.getReferenceName())
                                || "boolean".equals(r.getReferenceName())
                                || "void".equals(r.getReferenceName())
                                || "T".equals(r.getReferenceName()))),
                "void/primitive/known JDK types/type variables must not pollute the unresolved table, got: "
                        + result.getUnresolvedRefs().stream()
                        .map(r -> r.getReferenceKind() + ":" + r.getReferenceName()).toList());

        assertTrue(result.getUnresolvedRefs().stream().anyMatch(r ->
                        r.getReferenceKind() == CodeUsageKind.RETURNS
                                && "Mystery".equals(r.getReferenceName())
                                && r.getStatus() == CodeUnresolvedRef.UnresolvedRefStatus.PENDING),
                "genuinely unresolvable return types must still be registered as PENDING");
    }
}
