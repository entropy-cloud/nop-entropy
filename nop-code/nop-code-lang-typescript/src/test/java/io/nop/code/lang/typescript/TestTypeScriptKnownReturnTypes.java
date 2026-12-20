package io.nop.code.lang.typescript;

import io.nop.code.core.model.CodeFileAnalysisResult;
import io.nop.code.core.model.CodeUnresolvedRef;
import io.nop.code.core.model.CodeUsageKind;
import io.nop.code.lang.typescript.analyzer.TypeScriptCodeFileAnalyzer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2649 Phase 3 / F-nop-code-dao-api-core-03（TS 侧）：
 * string/number/boolean/void/any/unknown 等语言内建返回类型不得登记 PENDING unresolvedRef；
 * 真正不可解析的自定义类型仍登记 PENDING。
 */
class TestTypeScriptKnownReturnTypes {

    private TypeScriptCodeFileAnalyzer analyzer;

    @BeforeEach
    void setUp() {
        analyzer = new TypeScriptCodeFileAnalyzer();
    }

    private static final String SOURCE =
            "export function a(): string { return \"x\"; }\n" +
            "export function b(): number { return 1; }\n" +
            "export function c(): boolean { return true; }\n" +
            "export function d(): void {}\n" +
            "export function e(): any { return null; }\n" +
            "export function f(): unknown { return null; }\n" +
            "export function g(): Mystery { return null; }\n";

    @Test
    void builtinReturnTypesNotRegisteredAsPending() {
        CodeFileAnalysisResult result = analyzer.analyze("m.ts", SOURCE);

        assertFalse(result.getUnresolvedRefs().stream().anyMatch(r ->
                        r.getReferenceKind() == CodeUsageKind.RETURNS
                                && ("string".equals(r.getReferenceName())
                                || "number".equals(r.getReferenceName())
                                || "boolean".equals(r.getReferenceName())
                                || "void".equals(r.getReferenceName())
                                || "any".equals(r.getReferenceName())
                                || "unknown".equals(r.getReferenceName()))),
                "TS builtin return types must not pollute the unresolved table, got: "
                        + result.getUnresolvedRefs().stream()
                        .map(r -> r.getReferenceKind() + ":" + r.getReferenceName()).toList());

        assertTrue(result.getUnresolvedRefs().stream().anyMatch(r ->
                        r.getReferenceKind() == CodeUsageKind.RETURNS
                                && "Mystery".equals(r.getReferenceName())
                                && r.getStatus() == CodeUnresolvedRef.UnresolvedRefStatus.PENDING),
                "genuinely unresolvable return types must still be registered as PENDING");
    }
}
