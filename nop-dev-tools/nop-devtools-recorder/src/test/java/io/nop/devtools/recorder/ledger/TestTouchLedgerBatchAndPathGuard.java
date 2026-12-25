/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder.ledger;

import io.nop.api.core.exceptions.NopException;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_TOUCH_LEDGER_INVALID_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P2 triage F-07/F-08/F-10 回归：并发 record 结构安全、批量 recordBatch 语义、
 * merge 保留完整来源会话并集、ledgerId 路径穿越白名单拒绝。
 */
public class TestTouchLedgerBatchAndPathGuard {

    @Test
    public void testRecordBatchAccumulatesCountAndUnionSessions() {
        TouchLedger ledger = new TouchLedger(100);
        ledger.recordBatch(TouchLedger.KIND_BIZ_ACTION, "A__x", List.of("s1", "s2"), 10_000L);
        // 已存在键：批量并入不丢来源
        ledger.recordBatch(TouchLedger.KIND_BIZ_ACTION, "A__x", List.of("s3"), 5L);

        TouchLedger.Entry e = ledger.query().get("bizAction:A__x");
        assertEquals(10_005L, e.count());
        assertEquals(3, e.sourceSessions().size());
        assertTrue(e.sourceSessions().contains("s1") && e.sourceSessions().contains("s3"));
        assertEquals(0, ledger.droppedCount());
    }

    @Test
    public void testMergeIntoKeepsFullSourceSessionUnion() {
        TouchLedger a = new TouchLedger(100);
        a.recordBatch(TouchLedger.KIND_BIZ_ACTION, "A__x", List.of("s1", "s2"), 100L);

        TouchLedger merged = new TouchLedger(100);
        a.mergeInto(merged);

        TouchLedger.Entry e = merged.query().get("bizAction:A__x");
        assertEquals(100L, e.count());
        assertEquals(2, e.sourceSessions().size());
    }

    @Test
    public void testConcurrentRecordKeepsStructureConsistent() throws Exception {
        TouchLedger ledger = new TouchLedger(100);
        int threads = 8;
        int perThread = 2_000;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        for (int t = 0; t < threads; t++) {
            pool.submit(() -> {
                try {
                    start.await();
                    for (int i = 0; i < perThread; i++)
                        ledger.record(TouchLedger.KIND_BIZ_ACTION, "hot__key", "s" + (i % 3));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
        }
        start.countDown();
        assertTrue(done.await(30, TimeUnit.SECONDS));
        pool.shutdownNow();

        TouchLedger.Entry e = ledger.query().get("bizAction:hot__key");
        assertEquals((long) threads * perThread, e.count());
    }

    @Test
    public void testInvalidLedgerIdRejected() {
        assertThrows(NopException.class,
                () -> TouchLedgerBlobWriter.requireValidLedgerId("../../secret"));
        assertThrows(NopException.class,
                () -> TouchLedgerBlobWriter.requireValidLedgerId("../x"));
        assertThrows(NopException.class, () -> TouchLedgerBlobWriter.requireValidLedgerId(null));
        NopException e = assertThrows(NopException.class,
                () -> new TouchLedgerQueryBizModel().getLedger("../../other"));
        assertEquals(ERR_DEVTOOLS_RECORDER_TOUCH_LEDGER_INVALID_ID.getErrorCode(), e.getErrorCode());
        // 合法 64 位 hex 通过
        String valid = "a".repeat(64);
        assertEquals(valid, TouchLedgerBlobWriter.requireValidLedgerId(valid));
    }
}
