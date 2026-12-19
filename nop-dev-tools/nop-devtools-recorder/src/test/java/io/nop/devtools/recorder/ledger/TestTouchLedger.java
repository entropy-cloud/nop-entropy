/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder.ledger;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * observability-analysis-fusion WI3（Plan 2636）TouchLedger union 语义单测：
 * 同键去重、计数/首末时间、有界 droppedCount、merge 去重与来源会话并集。
 */
public class TestTouchLedger {

    @Test
    public void testUnionDedupAndCounters() throws Exception {
        TouchLedger ledger = new TouchLedger(100);
        ledger.record(TouchLedger.KIND_BIZ_ACTION, "MyObject__get", "s1");
        Thread.sleep(2);
        ledger.record(TouchLedger.KIND_BIZ_ACTION, "MyObject__get", "s2");
        ledger.record(TouchLedger.KIND_MODEL_RESOURCE, "/nop/x.xdef", "s1");

        assertEquals(2, ledger.size());
        Map<String, TouchLedger.Entry> all = ledger.query();
        TouchLedger.Entry e = all.get("bizAction:MyObject__get");
        assertEquals(2, e.count());
        assertEquals("MyObject__get", e.touchKey());
        assertTrue(e.sourceSessions().contains("s1") && e.sourceSessions().contains("s2"));
        assertTrue(e.lastSeen() >= e.firstSeen());
        assertEquals(0, ledger.droppedCount());
    }

    @Test
    public void testBoundedDroppedCount() {
        TouchLedger ledger = new TouchLedger(2);
        ledger.record(TouchLedger.KIND_BIZ_ACTION, "a", "s1");
        ledger.record(TouchLedger.KIND_BIZ_ACTION, "b", "s1");
        ledger.record(TouchLedger.KIND_BIZ_ACTION, "c", "s1");
        assertEquals(2, ledger.size());
        assertEquals(1, ledger.droppedCount());
    }

    @Test
    public void testMergeIntoUnionDedup() {
        TouchLedger a = new TouchLedger(100);
        a.record(TouchLedger.KIND_BIZ_ACTION, "A__x", "s1");
        a.record(TouchLedger.KIND_MODEL_RESOURCE, "/m1", "s1");

        TouchLedger b = new TouchLedger(100);
        b.record(TouchLedger.KIND_BIZ_ACTION, "A__x", "s2");
        b.record(TouchLedger.KIND_BIZ_ACTION, "B__y", "s2");

        TouchLedger merged = new TouchLedger(100);
        a.mergeInto(merged);
        b.mergeInto(merged);

        assertEquals(3, merged.size());
        assertEquals(2, merged.query().get("bizAction:A__x").count());
        assertTrue(merged.query().get("bizAction:A__x").sourceSessions().contains("s1"));
        assertTrue(merged.query().get("bizAction:A__x").sourceSessions().contains("s2"));
        assertTrue(merged.query().containsKey("bizAction:B__y"));
        assertTrue(merged.query().containsKey("modelResource:/m1"));
    }
}
