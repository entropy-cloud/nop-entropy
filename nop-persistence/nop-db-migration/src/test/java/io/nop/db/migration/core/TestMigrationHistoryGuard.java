/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.db.migration.AbstractMigrationTestCase;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_TIMEOUT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Cross-process mutual exclusion of the ledger guard (D1/D5/D6/D12): concurrent
 * {@code ensureHistoryTableExists} and per-version writes are serialized by the lease-backed
 * guard table of the command-lock family, and the inner guards register/unregister their
 * leases in the renewal set around each section.
 */
public class TestMigrationHistoryGuard extends AbstractMigrationTestCase {

    @Test
    public void testConcurrentEnsureHistoryTable_DdlIdempotentUnderGuard() throws Exception {
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Throwable> errors = new CopyOnWriteArrayList<>();
        List<Future<Void>> futures = new CopyOnWriteArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit((Callable<Void>) () -> {
                go.await();
                try {
                    // each thread has its own manager (multi-node semantics) and thus its own guard
                    MigrationHistoryManager manager = new MigrationHistoryManager(jdbcTemplate, "default");
                    manager.ensureHistoryTableExists(dialect);
                } catch (Throwable e) {
                    errors.add(e);
                }
                return null;
            }));
        }
        go.countDown();
        for (Future<Void> future : futures) {
            future.get(30, TimeUnit.SECONDS);
        }
        pool.shutdown();

        assertEquals(List.of(), errors, "concurrent DDL guard must not fail");
        MigrationHistoryManager manager = new MigrationHistoryManager(jdbcTemplate, "default");
        manager.recordMigration(newRecord("1.0.0", true));
        assertTrue(manager.getExecutedVersions().contains("1.0.0"),
                "history table must be usable after concurrent guard");
    }

    @Test
    public void testConcurrentRecordMigration_NoDirtyRowOverwrite() throws Exception {
        MigrationHistoryManager bootstrap = new MigrationHistoryManager(jdbcTemplate, "default");
        bootstrap.ensureHistoryTableExists(dialect);

        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Throwable> errors = new CopyOnWriteArrayList<>();
        List<Future<Void>> futures = new CopyOnWriteArrayList<>();
        for (int i = 0; i < threads; i++) {
            final String desc = "writer-" + i;
            futures.add(pool.submit((Callable<Void>) () -> {
                go.await();
                try {
                    MigrationHistoryManager manager = new MigrationHistoryManager(jdbcTemplate, "default");
                    manager.recordMigration(newRecord("2.0.0", true, desc));
                } catch (Throwable e) {
                    errors.add(e);
                }
                return null;
            }));
        }
        go.countDown();
        for (Future<Void> future : futures) {
            future.get(30, TimeUnit.SECONDS);
        }
        pool.shutdown();

        assertEquals(List.of(), errors,
                "concurrent recordMigration must not explode on primary key conflict");
        assertEquals(1, countHistoryRows("2.0.0"), "exactly one history row per version");
        MigrationRecord record = bootstrap.getMigrationByVersion("2.0.0");
        assertEquals(true, record.isSuccess());
    }

    @Test
    public void testGuardTableLock_ExclusiveAndReleasable() {
        GuardTableLockGuard first = new GuardTableLockGuard(jdbcTemplate, "default", 200, 5000);
        GuardTableLockGuard second = new GuardTableLockGuard(jdbcTemplate, "default", 200, 5000);

        first.acquire("test-lock");
        NopException e = assertThrows(NopException.class, () -> second.acquire("test-lock"));
        assertEquals(ERR_DB_MIGRATION_LOCK_TIMEOUT.getErrorCode(), e.getErrorCode());

        first.release("test-lock");
        second.acquire("test-lock");
        second.release("test-lock");
    }

    @Test
    public void testInnerGuardsUseCommandLockFamilyNames() {
        RecordingGuard guard = new RecordingGuard();
        MigrationHistoryManager manager = new MigrationHistoryManager(jdbcTemplate, "default");
        manager.setLockGuard(guard);

        manager.ensureHistoryTableExists(dialect);
        manager.recordMigration(newRecord("3.0.0", true));

        assertEquals(List.of("db-migration/default:ledger-ddl",
                "db-migration/default:record/3.0.0"), guard.acquired);
        assertEquals(guard.acquired, guard.released);
    }

    @Test
    public void testInnerGuardLeaseRegistersOnAcquireAndUnregistersBeforeRelease() {
        MigrationLeaseRegistry registry = new MigrationLeaseRegistry();
        GuardTableLockGuard delegate = new GuardTableLockGuard(jdbcTemplate, "default",
                1000, 5000, 10, registry);
        ObservingGuard guard = new ObservingGuard(delegate, registry);

        MigrationHistoryManager manager = new MigrationHistoryManager(jdbcTemplate, "default");
        manager.setLockGuard(guard);

        manager.ensureHistoryTableExists(dialect);
        manager.recordMigration(newRecord("4.0.0", true));

        assertEquals(List.of(1, 1), guard.sizesAtAcquire,
                "each inner guard registers exactly one lease when acquired");
        assertEquals(List.of(1, 1), guard.sizesBeforeRelease,
                "the lease is still registered when the section ends and unregistered before release");
        assertEquals(List.of(true, true), guard.renewableAtAcquire,
                "the registered lease is part of the renewal set while held");
        assertEquals(0, registry.size(), "no lease may remain in the renewal set");
    }

    // ------------------------------------------------------------------

    private MigrationRecord newRecord(String version, boolean success) {
        return newRecord(version, success, "desc");
    }

    private MigrationRecord newRecord(String version, boolean success, String description) {
        MigrationRecord record = new MigrationRecord();
        record.setVersion(version);
        record.setDescription(description);
        record.setSuccess(success);
        record.setInstalledBy("test");
        return record;
    }

    private int countHistoryRows(String version) {
        Long count = jdbcTemplate.findLong(
                io.nop.core.lang.sql.SQL.begin()
                        .sql("SELECT COUNT(*) FROM " + MigrationHistoryManager.TABLE_NAME
                                + " WHERE version = ?", version)
                        .end(), 0L);
        return count == null ? 0 : count.intValue();
    }

    private static final class RecordingGuard implements IMigrationLockGuard {
        final List<String> acquired = Collections.synchronizedList(new ArrayList<>());
        final List<String> released = Collections.synchronizedList(new ArrayList<>());

        @Override
        public void acquire(String lockName) {
            acquired.add(lockName);
        }

        @Override
        public void release(String lockName) {
            released.add(lockName);
        }
    }

    /**
     * Wraps the real guard and observes the renewal set at the two wiring points: after
     * acquire (must contain the lease) and just before release (must still contain it, and it
     * must be gone afterwards).
     */
    private static final class ObservingGuard implements IMigrationLockGuard {
        private final GuardTableLockGuard delegate;
        private final MigrationLeaseRegistry registry;
        final List<Integer> sizesAtAcquire = Collections.synchronizedList(new ArrayList<>());
        final List<Integer> sizesBeforeRelease = Collections.synchronizedList(new ArrayList<>());
        final List<Boolean> renewableAtAcquire = Collections.synchronizedList(new ArrayList<>());

        ObservingGuard(GuardTableLockGuard delegate, MigrationLeaseRegistry registry) {
            this.delegate = delegate;
            this.registry = registry;
        }

        @Override
        public void acquire(String lockName) {
            delegate.acquire(lockName);
            sizesAtAcquire.add(registry.size());
            renewableAtAcquire.add(registry.renewAll());
        }

        @Override
        public void release(String lockName) {
            sizesBeforeRelease.add(registry.size());
            delegate.release(lockName);
            if (registry.size() != 0) {
                throw new IllegalStateException("the lease was not unregistered before release");
            }
        }
    }
}
