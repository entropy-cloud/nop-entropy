package io.nop.report.service.cache;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 2650 Phase 2 (audit format-misc F-02) regression pins:
 *
 * <ul>
 *   <li>Lock-table boundedness: caches are keyed by rptId + SHA-256(params) +
 *       renderType + bizDate, where the params digest is user-controllable —
 *       an unbounded {@code keyLocks} map grows without limit and is never
 *       cleaned. Post-fix the lock table is bounded by construction.</li>
 *   <li>Same-key mutual exclusion: the per-cache-key dedup lock semantics are
 *       unchanged (concurrent getOrGenerate on the same key must serialize).</li>
 * </ul>
 */
public class TestReportResultCacheLockBounds_2650 {

    private static final int DISTINCT_KEYS = 5_000;
    private static final int LOCK_TABLE_BOUND = 64;

    /**
     * Red pin: many distinct cache keys must not grow the lock table without
     * bound. Pre-fix {@code keyLocks} holds one monitor per distinct key
     * forever; post-fix the lock table is a fixed set of segments.
     */
    @Test
    void lockTableStaysBoundedAcrossManyDistinctKeys() {
        NopReportResultCache cache = new NopReportResultCache();
        for (int i = 0; i < DISTINCT_KEYS; i++) {
            cache.lockFor("rpt-1:" + i + ":html:" + i);
        }
        int size = cache.lockTableSizeForTest();
        assertTrue(size <= LOCK_TABLE_BOUND,
                "lock table must be bounded (got " + size + " entries for "
                        + DISTINCT_KEYS + " distinct keys — user-controllable keys "
                        + "must not grow an internal map without limit)");
    }

    /**
     * Concurrency pin: the same key must keep its mutual exclusion semantics —
     * concurrent critical sections on one key serialize exactly.
     */
    @Test
    void sameKeyMutualExclusionIsPreserved() throws Exception {
        NopReportResultCache cache = new NopReportResultCache();
        String key = "rpt-1:digest:html:2026-12-20";
        int threads = 8;
        int perThread = 200;
        AtomicLong counter = new AtomicLong();
        List<Thread> workers = new ArrayList<>();
        CountDownLatch start = new CountDownLatch(1);
        for (int t = 0; t < threads; t++) {
            workers.add(new Thread(() -> {
                try {
                    start.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                for (int i = 0; i < perThread; i++) {
                    Object lock = cache.lockFor(key);
                    synchronized (lock) {
                        // Non-atomic read-modify-write: any concurrent entry on
                        // the same key loses an update and the total falls short.
                        long v = counter.get();
                        Thread.yield();
                        counter.set(v + 1);
                    }
                }
            }));
        }
        for (Thread t : workers) t.start();
        start.countDown();
        for (Thread t : workers) t.join(20_000);

        assertEquals((long) threads * perThread, counter.get(),
                "same-key critical sections must serialize (mutual exclusion unchanged)");
    }
}
