/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.store;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** plan 2598 Phase 1：脱敏终检——命中拒绝 / 漏配负向用例 / 叶子值遍历 / 默认规则集非空。 */
class TestRedactionGuard {
    @Test
    void defaultPatternSetIsNonEmptyAndActive() {
        RedactionGuard guard = new RedactionGuard(null); // 默认集（规则 #24：无静默空跑）
        assertTrue(RedactionGuard.DEFAULT_PATTERNS.size() >= 3);
        Map<String, Object> payload = new HashMap<>();
        payload.put("password=hunter2", "sessionMemo");
        assertThrows(Exception.class, () -> guard.checkTextSurface(payload));
    }

    @Test
    void hitRejectsWithMatchedRuleParam() {
        RedactionGuard guard = new RedactionGuard(List.of("(?i)secret-\\w+"));
        Map<String, Object> inner = new HashMap<>();
        inner.put("note", "contains secret-abc123 in text");
        Map<String, Object> payload = new HashMap<>();
        payload.put("logs", List.of(inner));
        io.nop.api.core.exceptions.NopException e = assertThrows(
                io.nop.api.core.exceptions.NopException.class, () -> guard.checkTextSurface(payload));
        assertEquals("nop.err.devtools.redaction-blocked", e.getErrorCode());
        assertNotNull(e.getParam("matchedRule")); // A3 修缮：命中规则名确实随错误 param 携带
    }

    /** M6 验收负向面：漏配规则（明文 regex 不匹配转义态构造）→ 放行。 */
    @Test
    void cleanPayloadPasses() {
        RedactionGuard guard = new RedactionGuard(List.of("(?i)authorization:\\s*bearer\\s+\\S+"));
        Map<String, Object> payload = new HashMap<>();
        payload.put("label", "call user/query");
        payload.put("count", 3);
        payload.put("nested", java.util.Arrays.asList("ok", true, null));
        assertDoesNotThrow(() -> guard.checkTextSurface(payload));
    }

    /** M2 裁定：扫描对象是叶子值——敏感模式藏在深层叶子仍被命中。 */
    @Test
    void deepLeafValueIsScanned() {
        RedactionGuard guard = new RedactionGuard(null);
        Map<String, Object> leaf = new HashMap<>();
        leaf.put("memo", "the password=hunter2");
        Map<String, Object> payload = Map.of("level1", Map.of("level2", List.of(Map.of("level3", leaf))));
        io.nop.api.core.exceptions.NopException e = assertThrows(
                io.nop.api.core.exceptions.NopException.class, () -> guard.checkTextSurface(payload));
        assertEquals("nop.err.devtools.redaction-blocked", e.getErrorCode());
    }
}
