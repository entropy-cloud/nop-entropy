/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.intercept;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** plan 2597 Phase 2：审计环容量 / 丢弃计数 / 快照面。 */
class TestInterceptAuditRing {
    @Test
    void capacityAndDropCounting() {
        InterceptAuditRing ring = new InterceptAuditRing(3);
        for (int i = 0; i < 5; i++)
            ring.record(Map.of("service", "svc-" + i));
        assertEquals(3, ring.size());
        assertEquals(2L, ring.droppedCount());
        Map<String, Object> snapshot = ring.snapshot();
        assertEquals(2L, snapshot.get("droppedAuditCount"));
        assertEquals(3, ((java.util.List<?>) snapshot.get("entries")).size());
    }
}
