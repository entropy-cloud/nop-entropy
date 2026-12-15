package io.nop.code.core.model;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 覆盖 Phase 1 新增的一等符号属性字段（isExported/isAsync/typeParameters）与 usage kind 扩展。
 */
class CodeSymbolExtensionFieldsTest {

    @Test
    void newSymbolFieldsDefaultToNull() {
        CodeSymbol symbol = new CodeSymbol();
        assertNull(symbol.getIsExported());
        assertNull(symbol.getIsAsync());
        assertNull(symbol.getTypeParameters());
    }

    @Test
    void newSymbolFieldsRoundTrip() {
        CodeSymbol symbol = new CodeSymbol();
        symbol.setIsExported(Boolean.TRUE);
        symbol.setIsAsync(Boolean.FALSE);
        symbol.setTypeParameters("<T extends Comparable<T>>");
        assertEquals(Boolean.TRUE, symbol.getIsExported());
        assertEquals(Boolean.FALSE, symbol.getIsAsync());
        assertEquals("<T extends Comparable<T>>", symbol.getTypeParameters());
    }

    @Test
    void usageKindContainsExtendedKinds() {
        assertTrue(CodeUsageKind.valueOf("RETURNS") != null);
        assertTrue(CodeUsageKind.valueOf("NAVIGATES") != null);
        // 既有 kind 不受影响
        assertEquals(CodeUsageKind.OVERRIDES, CodeUsageKind.valueOf("OVERRIDES"));
    }

    @Test
    void unresolvedRefDefaultsToPending() {
        CodeUnresolvedRef ref = new CodeUnresolvedRef();
        assertEquals(CodeUnresolvedRef.UnresolvedRefStatus.PENDING, ref.getStatus());
        ref.setStatus(CodeUnresolvedRef.UnresolvedRefStatus.RESOLVED);
        ref.setResolvedTargetId("sym-1");
        assertEquals("sym-1", ref.getResolvedTargetId());
    }

    @Test
    void dataFlowKindsAndDefSiteKindsExist() {
        assertEquals(4, CodeDataFlow.FlowKind.values().length);
        assertEquals(4, CodeDataFlow.DefSiteKind.values().length);
    }
}
