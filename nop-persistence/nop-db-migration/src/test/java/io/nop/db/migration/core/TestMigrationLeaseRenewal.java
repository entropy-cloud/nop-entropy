/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.dao.jdbc.datasource.ReadWriteHint;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static io.nop.db.migration.DbMigrationErrors.ARG_HOLDER_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_LOCK_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_QUERY_SPACE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_LOST;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Renewal semantics (D6/D14): the command lock starts one daemon renewal thread at lease/3,
 * renews with the primary read/write hint, records a lost lease with its cause, aborts at the
 * next boundary, and stops with a bounded join even when a renewal is stuck.
 */
class TestMigrationLeaseRenewal {

    @Test
    void testCommandLockStartsDaemonRenewerAndStopsItBeforeRelease() {
        RecordingMigrationLock lock = new RecordingMigrationLock(
                MigrationLockProvider.RESOURCE_LOCK, null, null, 300);
        MigrationLeaseRenewer[] captured = new MigrationLeaseRenewer[1];

        lock.withLock("default", () -> {
            captured[0] = MigrationLockSession.currentRenewer();
            sleep(500);
        });

        MigrationLeaseRenewer renewer = captured[0];
        assertNotNull(renewer, "the command lock must start the renewal thread");
        assertEquals(100L, renewer.getRenewalPeriodMillis(), "the renewal period is one third of the lease");
        assertTrue(renewer.isDaemonThread(), "the renewal thread is a daemon");
        assertTrue(renewer.getRenewalCount() >= 1, "the renewal must actually run");
        assertNull(renewer.getLost());
        assertFalse(renewer.isThreadAlive(), "the renewal thread must be stopped before the lock is released");

        List<RecordingMigrationLock.Event> events = lock.events();
        assertEquals("acquire", events.get(0).action);
        assertEquals("release", events.get(events.size() - 1).action, "release is the last event");
        int lastRenew = -1;
        int release = -1;
        for (int i = 0; i < events.size(); i++) {
            if ("renew".equals(events.get(i).action)) {
                lastRenew = i;
            } else if ("release".equals(events.get(i).action)) {
                release = i;
            }
        }
        assertTrue(lastRenew >= 0, "at least one renewal event");
        assertTrue(lastRenew < release, "no renewal may happen after the release");
        for (RecordingMigrationLock.Event event : events) {
            if ("renew".equals(event.action)) {
                assertEquals(MigrationLeaseRenewer.THREAD_NAME, event.thread,
                        "renewal must run on the renewal thread, not on the command thread");
            }
        }

        assertFalse(lock.renewHints.isEmpty());
        assertTrue(lock.renewHints.stream().allMatch(hint -> hint == ReadWriteHint.Hint.PRIMARY),
                "the renewal thread must run inside ReadWriteHint.runWithPrimary (ThreadLocal is not inherited)");
    }

    @Test
    void testLostRenewalIsReportedAtBoundaryWithCauseAndParams() {
        MigrationLeaseRegistry registry = new MigrationLeaseRegistry();
        TestLease lease = new TestLease("db-migration/default", "holder-1");
        lease.failRenewOnce = true;
        registry.register(lease);

        MigrationLeaseRenewer renewer = new MigrationLeaseRenewer(registry, 10, 500);
        renewer.start();
        try {
            awaitTrue(() -> renewer.getLost() != null, 3000);
            NopException error = assertThrows(NopException.class, renewer::checkHeld);

            assertEquals(ERR_DB_MIGRATION_LOCK_LOST.getErrorCode(), error.getErrorCode());
            assertEquals("db-migration/default", error.getParam(ARG_LOCK_NAME));
            assertEquals("default", error.getParam(ARG_QUERY_SPACE));
            assertEquals("holder-1", error.getParam(ARG_HOLDER_ID));
            assertNotNull(renewer.getLost().getCause(), "the renewal cause is preserved on the lost record");
            assertSame(renewer.getLost().getCause(), error,
                    "the reported error is the carried LOCK_LOST cause");
        } finally {
            assertTrue(renewer.stop(), "the renewal thread terminates on the lost path");
        }
        assertFalse(renewer.isThreadAlive());
    }

    @Test
    void testSingleIdentityMismatchIsConfirmedBeforeJudgingLost() {
        MigrationLeaseRegistry registry = new MigrationLeaseRegistry();
        TestLease flaky = new TestLease("db-migration/default", "h-flaky");
        flaky.mismatchOnce = true;
        registry.register(flaky);

        new MigrationLeaseRenewer(registry, 1000, 100).checkHeld();
        assertEquals(2, flaky.holdingChecks.get(),
                "one false is not enough: the identity check is repeated before it is judged lost");

        TestLease lost = new TestLease("db-migration/default", "h-lost");
        lost.alwaysMismatch = true;
        registry.register(lost);

        NopException error = assertThrows(NopException.class,
                () -> new MigrationLeaseRenewer(registry, 1000, 100).checkHeld());
        assertEquals(ERR_DB_MIGRATION_LOCK_LOST.getErrorCode(), error.getErrorCode());
        assertEquals("h-lost", error.getParam(ARG_HOLDER_ID));
        assertEquals(2, lost.holdingChecks.get(), "a repeated false is a lost lease");
    }

    @Test
    void testStuckRenewalJoinTimesOutAndReleaseStillCompletes() throws Exception {
        MigrationLeaseRegistry registry = new MigrationLeaseRegistry();
        TestLease stuck = new TestLease("db-migration/default", "h-stuck");
        stuck.blockRenew = new CountDownLatch(1);
        stuck.renewEntered = new CountDownLatch(1);
        registry.register(stuck);
        TestLease other = new TestLease("db-migration/default:other", "h-other");
        registry.register(other);

        MigrationLeaseRenewer renewer = new MigrationLeaseRenewer(registry, 5, 100);
        renewer.start();
        assertTrue(stuck.renewEntered.await(3, TimeUnit.SECONDS));

        long stopStart = System.nanoTime();
        assertFalse(renewer.stop(), "a stuck renewal must be abandoned, not joined forever");
        assertTrue(millisSince(stopStart) < 2000, "the join is bounded by the configured timeout");
        assertTrue(renewer.isThreadAlive());

        long releaseStart = System.nanoTime();
        other.release();
        assertTrue(millisSince(releaseStart) < 3000,
                "the release is bounded even while the renewal still holds the lease monitor");

        stuck.blockRenew.countDown();
        awaitTrue(() -> !renewer.isThreadAlive(), 3000);
    }

    @Test
    void testRenewalExceptionStopsThreadAndKeepsCause() {
        MigrationLeaseRegistry registry = new MigrationLeaseRegistry();
        TestLease boom = new TestLease("db-migration/default", "h-boom");
        boom.throwOnRenew = true;
        registry.register(boom);

        MigrationLeaseRenewer renewer = new MigrationLeaseRenewer(registry, 5, 500);
        renewer.start();
        awaitTrue(() -> renewer.getLost() != null, 3000);

        assertTrue(renewer.stop(), "the renewal thread terminates on the exception path");
        assertFalse(renewer.isThreadAlive());
        assertEquals("renew boom", renewer.getLost().getCause().getMessage());
    }

    // ------------------------------------------------------------------

    static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        }
    }

    static void awaitTrue(BooleanSupplier condition, long timeoutMillis) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            sleep(5);
        }
        fail("the condition was not met within " + timeoutMillis + "ms");
    }

    static long millisSince(long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }

    /**
     * A lease whose renewal / identity check can be made to fail, throw, mismatch once, or
     * block (to simulate a database call that never returns).
     */
    static final class TestLease extends AbstractMigrationLockHandle {
        final AtomicInteger renewCalls = new AtomicInteger();
        final AtomicInteger holdingChecks = new AtomicInteger();

        volatile boolean failRenewOnce;
        volatile boolean throwOnRenew;
        volatile boolean mismatchOnce;
        volatile boolean alwaysMismatch;
        volatile CountDownLatch renewEntered;
        volatile CountDownLatch blockRenew;

        TestLease(String resourceId, String holderId) {
            super(resourceId, holderId);
        }

        @Override
        protected boolean doRenew() {
            renewCalls.incrementAndGet();
            if (renewEntered != null) {
                renewEntered.countDown();
            }
            if (blockRenew != null) {
                try {
                    blockRenew.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            if (throwOnRenew) {
                throw new IllegalStateException("renew boom");
            }
            return !failRenewOnce;
        }

        @Override
        protected boolean doIsHoldingLock() {
            int count = holdingChecks.incrementAndGet();
            if (mismatchOnce) {
                return count > 1;
            }
            if (alwaysMismatch) {
                return false;
            }
            return true;
        }

        @Override
        protected void doRelease() {
            // nothing to release in the test lease
        }
    }
}
