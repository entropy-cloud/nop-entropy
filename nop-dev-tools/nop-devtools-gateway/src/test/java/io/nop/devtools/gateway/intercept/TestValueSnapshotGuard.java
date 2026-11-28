/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.intercept;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** plan 2597 Phase 1：快照守卫——深度/字符串/集合上限 + 截断标记内嵌 + 纯函数性。 */
class TestValueSnapshotGuard {
    private final ValueSnapshotGuard guard = new ValueSnapshotGuard(3, 20, 2);

    @Test
    void passthroughScalars() {
        assertEquals("x", guard.snapshot("x"));
        assertEquals(42, guard.snapshot(42));
        assertEquals(Boolean.TRUE, guard.snapshot(Boolean.TRUE));
        assertNull(guard.snapshot(null));
    }

    private void assertNull(Object value) {
        assertTrue(value == null);
    }

    @Test
    void depthLimitMarksTruncation() {
        Map<String, Object> root = new LinkedHashMap<>();
        Map<String, Object> l1 = new LinkedHashMap<>();
        Map<String, Object> l2 = new LinkedHashMap<>();
        Map<String, Object> l3 = new LinkedHashMap<>();
        l3.put("leaf", "v");
        l2.put("l3", l3);
        l1.put("l2", l2);
        root.put("l1", l1);

        Object snapshot = guard.snapshot(root);
        assertTrue(guard.isTruncated(snapshot));
        // 原对象不被修改（纯函数性）
        assertFalse(guard.isTruncated(root));
        assertEquals("v", ((Map<?, ?>) ((Map<?, ?>) ((Map<?, ?>) root.get("l1")).get("l2")).get("l3")).get("leaf"));

        Map<?, ?> snap = (Map<?, ?>) snapshot;
        Map<?, ?> s1 = (Map<?, ?>) snap.get("l1");
        Map<?, ?> s2 = (Map<?, ?>) s1.get("l2");
        Object s3 = s2.get("l3");
        assertTrue(s3 instanceof Map<?, ?> && ((Map<?, ?>) s3).containsKey(ValueSnapshotGuard.TRUNCATED_MARKER_KEY));
    }

    @Test
    void stringLimitTruncates() {
        String longText = "a".repeat(100);
        Object snapshot = guard.snapshot(longText);
        assertEquals(21, ((String) snapshot).length());
        assertEquals("…" , ((String) snapshot).substring(20));
        assertFalse(guard.isTruncated(snapshot)); // 字符串截断不改结构，无 marker
    }

    @Test
    void collectionEntryLimitMarksTruncation() {
        List<String> list = new ArrayList<>(List.of("a", "b", "c"));
        Object snapshot = guard.snapshot(list);
        assertTrue(guard.isTruncated(snapshot));
        List<?> snap = (List<?>) snapshot;
        assertEquals(3, snap.size());
        assertTrue(((Map<?, ?>) snap.get(2)).containsKey(ValueSnapshotGuard.TRUNCATED_MARKER_KEY));
    }

    @Test
    void cycleReferenceTerminates() {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("self", a);
        Object snapshot = guard.snapshot(a); // 不得栈溢出
        assertTrue(guard.isTruncated(snapshot));
        Map<?, ?> self = (Map<?, ?>) ((Map<?, ?>) snapshot).get("self");
        assertTrue(self.containsKey(ValueSnapshotGuard.TRUNCATED_MARKER_KEY));
    }
}
