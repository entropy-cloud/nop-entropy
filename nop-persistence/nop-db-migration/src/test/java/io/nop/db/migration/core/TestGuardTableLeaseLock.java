/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.beans.LongRangeBean;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.time.IEstimatedClock;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dataset.IDataRow;
import io.nop.db.migration.AbstractMigrationTestCase;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static io.nop.db.migration.DbMigrationErrors.ARG_HOLDER_ID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_LOST;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_TIMEOUT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Lease semantics of the guard-table carrier (D4/D5/D14): concurrent first creation,
 * exactly-one holder, expired takeover, fencing of the old holder, crash recovery without a
 * manual DELETE, and clock-skew evidence that expiry is decided by the database clock while
 * a new lease is written from the upper clock bound.
 */
class TestGuardTableLeaseLock extends AbstractMigrationTestCase {

    private static final String QS = "default";
    private static final String RESOURCE = "db-migration/default:lease-test";

    // ------------------------------------------------------------------
    // creation and mutual exclusion
    // ------------------------------------------------------------------

    @Test
    void testConcurrentFirstCreateCreatesTableOnce() throws Exception {
        assertFalse(jdbcTemplate.existsTable(QS, GuardTableLockGuard.GUARD_TABLE_NAME));

        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Throwable> errors = new CopyOnWriteArrayList<>();
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            final int index = i;
            futures.add(pool.submit(() -> {
                try {
                    go.await();
                    GuardTableLockGuard guard = newGuard(2000, 5000);
                    String lockName = RESOURCE + "-" + index;
                    guard.acquire(lockName);
                    guard.release(lockName);
                } catch (Throwable e) {
                    errors.add(e);
                }
            }));
        }
        go.countDown();
        for (Future<?> future : futures) {
            future.get(60, TimeUnit.SECONDS);
        }
        pool.shutdown();

        assertEquals(List.of(), errors, "a lost CREATE race must be absorbed by the existence recheck");
        assertTrue(jdbcTemplate.existsTable(QS, GuardTableLockGuard.GUARD_TABLE_NAME));
        assertEquals(0, countLeaseRows(), "all leases were released");
    }

    @Test
    void testTwoThreadsExactlyOneHolderAtATime() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch go = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(2);
        AtomicInteger concurrentHolders = new AtomicInteger();
        AtomicInteger maxConcurrent = new AtomicInteger();
        List<Throwable> errors = new CopyOnWriteArrayList<>();

        for (int i = 0; i < 2; i++) {
            pool.submit(() -> {
                try {
                    go.await();
                    GuardTableLockGuard guard = newGuard(3000, 5000);
                    guard.acquire(RESOURCE);
                    try {
                        int now = concurrentHolders.incrementAndGet();
                        maxConcurrent.accumulateAndGet(now, Math::max);
                        Thread.sleep(150);
                    } finally {
                        concurrentHolders.decrementAndGet();
                        guard.release(RESOURCE);
                    }
                } catch (Throwable e) {
                    errors.add(e);
                } finally {
                    done.countDown();
                }
            });
        }
        go.countDown();
        assertTrue(done.await(60, TimeUnit.SECONDS));
        pool.shutdown();

        assertEquals(List.of(), errors);
        assertEquals(1, maxConcurrent.get(), "two holders must never overlap");
    }

    // ------------------------------------------------------------------
    // expired takeover and fencing
    // ------------------------------------------------------------------

    @Test
    void testExpiredLeaseIsPreemptedExactlyOnce() {
        createLockTable();
        insertLockRow(RESOURCE, "old-holder", System.currentTimeMillis() - 60_000, 1);

        GuardTableLockGuard winner = newGuard(1000, 5000);
        winner.acquire(RESOURCE);
        LockRow afterWin = readLockRow(RESOURCE);
        assertEquals(2L, afterWin.version, "the takeover must bump the fencing version");
        assertNotEquals("old-holder", afterWin.owner);

        GuardTableLockGuard loser = newGuard(150, 5000);
        NopException timeout = assertThrows(NopException.class, () -> loser.acquire(RESOURCE));
        assertEquals(ERR_DB_MIGRATION_LOCK_TIMEOUT.getErrorCode(), timeout.getErrorCode());
        assertEquals(afterWin.owner, timeout.getParam(ARG_HOLDER_ID),
                "the timeout reports the holder of the unexpired lease");

        winner.release(RESOURCE);
        assertNull(readLockRow(RESOURCE));
    }

    @Test
    void testOldHolderCannotRenewOrReleaseTheNewHoldersRow() {
        GuardTableMigrationLock lockA = new GuardTableMigrationLock(jdbcTemplate, 1000, 5000);
        IMigrationLockHandle handleA = lockA.acquire(QS);
        String resource = handleA.getResourceId();

        // force A's lease to be expired: B must be able to take the row over
        expireRow(resource);

        GuardTableMigrationLock lockB = new GuardTableMigrationLock(jdbcTemplate, 500, 5000);
        IMigrationLockHandle handleB = lockB.acquire(QS);

        assertFalse(handleA.renew(), "the preempted holder must not renew");
        NopException lost = assertThrows(NopException.class, handleA::release);
        assertEquals(ERR_DB_MIGRATION_LOCK_LOST.getErrorCode(), lost.getErrorCode());

        assertTrue(handleB.renew(), "the new holder still owns the row");
        assertEquals(handleB.getHolderId(), readLockRow(resource).owner);
        handleB.release();
        assertNull(readLockRow(resource));
    }

    @Test
    void testCrashResidueRecoversAfterLeaseExpiryWithoutManualDelete() throws Exception {
        GuardTableMigrationLock crashed = new GuardTableMigrationLock(jdbcTemplate, 500, 200);
        IMigrationLockHandle crashedHandle = crashed.acquire(QS);
        // no release: a killed process leaves the row behind
        Thread.sleep(500);

        GuardTableMigrationLock next = new GuardTableMigrationLock(jdbcTemplate, 1000, 5000);
        IMigrationLockHandle nextHandle = next.acquire(QS);

        assertFalse(crashedHandle.renew(), "an expired lease is lost, not silently renewed");
        nextHandle.release();
        assertNull(readLockRow(IMigrationLock.resourceId(QS)));
    }

    // ------------------------------------------------------------------
    // clock discipline (D14)
    // ------------------------------------------------------------------

    @Test
    void testExpiredRowIsPreemptedEvenWhenMinClockSaysNotExpired() {
        long now = System.currentTimeMillis();
        createLockTable();
        insertLockRow(RESOURCE, "old-holder", now - 3_600_000, 1);

        // both bounds are in the future: only the database CURRENT_TIMESTAMP sees the expiry
        IJdbcTemplate skewed = withClock(fixedClock(now + 3_600_000, now + 3_600_000));
        GuardTableLockGuard guard = new GuardTableLockGuard(skewed, QS, 300, 10_000, 20,
                new MigrationLeaseRegistry());
        guard.acquire(RESOURCE);

        LockRow row = readLockRow(RESOURCE);
        assertEquals(2L, row.version);
        assertNotEquals("old-holder", row.owner);
        guard.release(RESOURCE);
    }

    @Test
    void testUnexpiredRowIsNotPreemptedEvenWhenMaxClockSaysExpired() {
        long now = System.currentTimeMillis();
        createLockTable();
        insertLockRow(RESOURCE, "old-holder", now + 3_600_000, 1);

        // max is far in the future: a max-based expiry check would wrongly take the row over
        IJdbcTemplate skewed = withClock(fixedClock(now, now + 7_200_000));
        GuardTableLockGuard guard = new GuardTableLockGuard(skewed, QS, 150, 10_000, 20,
                new MigrationLeaseRegistry());
        NopException timeout = assertThrows(NopException.class, () -> guard.acquire(RESOURCE));
        assertEquals(ERR_DB_MIGRATION_LOCK_TIMEOUT.getErrorCode(), timeout.getErrorCode());

        LockRow row = readLockRow(RESOURCE);
        assertEquals("old-holder", row.owner);
        assertEquals(1L, row.version);
    }

    @Test
    void testNewLeaseUsesMaxClockPlusLeaseTime() {
        long now = System.currentTimeMillis();
        long max = now + 3_600_000;
        long lease = 300_000;

        IJdbcTemplate skewed = withClock(fixedClock(now, max));
        GuardTableLockGuard guard = new GuardTableLockGuard(skewed, QS, 1000, lease, 20,
                new MigrationLeaseRegistry());
        guard.acquire(RESOURCE);

        long expireAt = readLockRow(RESOURCE).expireAt;
        assertTrue(Math.abs(expireAt - (max + lease)) < 5000,
                "expected max(dbNow)+lease ~ " + (max + lease) + " but was " + expireAt);
        guard.release(RESOURCE);
    }

    // ------------------------------------------------------------------
    // failures and legacy table
    // ------------------------------------------------------------------

    @Test
    void testInsertFailureWithoutCompetingRowIsRethrown() {
        executeSql("CREATE TABLE " + GuardTableLockGuard.GUARD_TABLE_NAME + " ("
                + "lock_name VARCHAR(200) PRIMARY KEY, owner VARCHAR(100) NOT NULL, "
                + "lease_expire_at TIMESTAMP NOT NULL, version BIGINT NOT NULL, lock_reason VARCHAR(200), "
                + "create_time TIMESTAMP NOT NULL, update_time TIMESTAMP NOT NULL, "
                + "required_extra VARCHAR(10) NOT NULL)");

        GuardTableLockGuard guard = newGuard(500, 5000);
        NopException error = assertThrows(NopException.class, () -> guard.acquire(RESOURCE));

        assertNotEquals(ERR_DB_MIGRATION_LOCK_TIMEOUT.getErrorCode(), error.getErrorCode(),
                "a non-unique INSERT failure must not be treated as 'holder is present'");
        assertTrue(causeChainContains(error, "REQUIRED_EXTRA"), describe(error));
        assertEquals(0, countLeaseRows());
    }

    @Test
    void testOverlongLockNameIsTypedFailure() {
        GuardTableLockGuard guard = newGuard(100, 5000);
        String tooLong = "x".repeat(GuardTableLockGuard.MAX_LOCK_NAME_LENGTH + 1);

        NopException error = assertThrows(NopException.class, () -> guard.acquire(tooLong));
        assertEquals(ERR_DB_MIGRATION_LOCK_FAILED.getErrorCode(), error.getErrorCode());
        assertTrue(String.valueOf(error.getMessage()).contains("truncated"), error.getMessage());
        assertFalse(jdbcTemplate.existsTable(QS, GuardTableLockGuard.GUARD_TABLE_NAME),
                "a rejected lock name must not create the table or a row");
    }

    @Test
    void testLegacyGuardTableIsNeverReadOrWritten() {
        executeSql("CREATE TABLE " + GuardTableLockGuard.LEGACY_GUARD_TABLE_NAME
                + " (lock_name VARCHAR(200) PRIMARY KEY, owner VARCHAR(100), lock_time TIMESTAMP)");
        executeSql("INSERT INTO " + GuardTableLockGuard.LEGACY_GUARD_TABLE_NAME
                + " (lock_name, owner, lock_time) VALUES ('legacy-row', 'crashed-owner', CURRENT_TIMESTAMP)");

        GuardTableLockGuard guard = newGuard(1000, 5000);
        guard.acquire(RESOURCE);
        guard.release(RESOURCE);

        assertEquals(1, countRows(GuardTableLockGuard.LEGACY_GUARD_TABLE_NAME),
                "the legacy table is neither read nor migrated nor deleted");
        assertEquals(0, countLeaseRows());
    }

    // ------------------------------------------------------------------
    // release / lost lease
    // ------------------------------------------------------------------

    @Test
    void testReleaseReportsLockLostWhenRowWasRemoved() {
        GuardTableMigrationLock lock = new GuardTableMigrationLock(jdbcTemplate, 500, 5000);
        IMigrationLockHandle handle = lock.acquire(QS);
        deleteRow(handle.getResourceId());

        NopException lost = assertThrows(NopException.class, handle::release);
        assertEquals(ERR_DB_MIGRATION_LOCK_LOST.getErrorCode(), lost.getErrorCode());
    }

    @Test
    void testWithLockReportsLockLostAfterSuccessfulTask() {
        GuardTableMigrationLock lock = new GuardTableMigrationLock(jdbcTemplate, 500, 5000);
        NopException lost = assertThrows(NopException.class, () -> lock.withLock(QS, () -> {
            deleteRow(IMigrationLock.resourceId(QS));
            return "done";
        }));
        assertEquals(ERR_DB_MIGRATION_LOCK_LOST.getErrorCode(), lost.getErrorCode());
    }

    @Test
    void testWithLockKeepsTaskFailureAndSuppressesLockLost() {
        GuardTableMigrationLock lock = new GuardTableMigrationLock(jdbcTemplate, 500, 5000);
        IllegalStateException taskError = assertThrows(IllegalStateException.class,
                () -> lock.withLock(QS, () -> {
                    deleteRow(IMigrationLock.resourceId(QS));
                    throw new IllegalStateException("task failed");
                }));

        assertEquals("task failed", taskError.getMessage());
        assertEquals(1, taskError.getSuppressed().length);
        NopException suppressed = (NopException) taskError.getSuppressed()[0];
        assertEquals(ERR_DB_MIGRATION_LOCK_LOST.getErrorCode(), suppressed.getErrorCode());
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private GuardTableLockGuard newGuard(long waitMillis, long leaseMillis) {
        return new GuardTableLockGuard(jdbcTemplate, QS, waitMillis, leaseMillis, 20,
                new MigrationLeaseRegistry());
    }

    /**
     * Creates the lease table directly from the rendered template: the pre-insert tests need
     * the table before any guard acquires, and this also proves the DDL segment executes on H2.
     */
    private void createLockTable() {
        LockSqlTemplates templates = new LockSqlTemplates(dialect, GuardTableLockGuard.GUARD_TABLE_NAME);
        executeSql(templates.createTable());
    }

    private String lockTable() {
        return dialect.normalizeTableName(GuardTableLockGuard.GUARD_TABLE_NAME);
    }

    private String column(String name) {
        return dialect.normalizeColumnName(name);
    }

    private void insertLockRow(String lockName, String owner, long expireAtMillis, long version) {
        jdbcTemplate.executeUpdate(SQL.begin().querySpace(QS).name("test-insert-lock-row")
                .sql("INSERT INTO " + lockTable() + " (" + column("lock_name") + ", " + column("owner")
                                + ", " + column("lease_expire_at") + ", " + column("version") + ", "
                                + column("lock_reason") + ", " + column("create_time") + ", "
                                + column("update_time") + ") VALUES (?, ?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                        lockName, owner, toLocalDateTime(expireAtMillis), version, "test")
                .end());
    }

    private void expireRow(String lockName) {
        jdbcTemplate.executeUpdate(SQL.begin().querySpace(QS).name("test-expire-lock-row")
                .sql("UPDATE " + lockTable() + " SET " + column("lease_expire_at")
                                + " = ? WHERE " + column("lock_name") + " = ?",
                        toLocalDateTime(System.currentTimeMillis() - 60_000), lockName)
                .end());
    }

    private void deleteRow(String lockName) {
        jdbcTemplate.executeUpdate(SQL.begin().querySpace(QS).name("test-delete-lock-row")
                .sql("DELETE FROM " + lockTable() + " WHERE " + column("lock_name") + " = ?", lockName)
                .end());
    }

    private LockRow readLockRow(String lockName) {
        LockRow[] result = new LockRow[1];
        jdbcTemplate.executeQuery(SQL.begin().querySpace(QS).name("test-read-lock-row")
                .sql("SELECT " + column("owner") + ", " + column("lease_expire_at") + ", "
                        + column("version") + " FROM " + lockTable() + " WHERE " + column("lock_name") + " = ?",
                        lockName)
                .end(), dataSet -> {
            for (IDataRow row : dataSet) {
                Instant expireAt = row.getInstant(1);
                result[0] = new LockRow(row.getString(0),
                        expireAt == null ? 0 : expireAt.toEpochMilli(), row.getLong(2));
                break;
            }
            return null;
        });
        return result[0];
    }

    private long countLeaseRows() {
        Long count = jdbcTemplate.findLong(SQL.begin().querySpace(QS)
                .sql("SELECT COUNT(*) FROM " + lockTable()).end(), 0L);
        return count == null ? 0 : count;
    }

    private IJdbcTemplate withClock(IEstimatedClock clock) {
        return (IJdbcTemplate) Proxy.newProxyInstance(IJdbcTemplate.class.getClassLoader(),
                new Class<?>[]{IJdbcTemplate.class}, (proxy, method, args) -> {
                    if ("getDbEstimatedClock".equals(method.getName())) {
                        return clock;
                    }
                    try {
                        return method.invoke(jdbcTemplate, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    private static IEstimatedClock fixedClock(long min, long max) {
        return new IEstimatedClock() {
            @Override
            public long getMinCurrentTimeMillis() {
                return min;
            }

            @Override
            public long getMaxCurrentTimeMillis() {
                return max;
            }

            @Override
            public LongRangeBean getCurrentTimeRange() {
                return new LongRangeBean(min, max);
            }
        };
    }

    private static LocalDateTime toLocalDateTime(long epochMillis) {
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), ZoneId.systemDefault());
    }

    private static boolean causeChainContains(Throwable error, String text) {
        Throwable current = error;
        while (current != null) {
            if (String.valueOf(current.getMessage()).toUpperCase().contains(text)) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private static String describe(Throwable error) {
        StringBuilder sb = new StringBuilder();
        Throwable current = error;
        while (current != null) {
            sb.append(current.getClass().getSimpleName()).append(": ")
                    .append(current.getMessage()).append('\n');
            current = current.getCause();
        }
        return sb.toString();
    }

    private record LockRow(String owner, long expireAt, long version) {
    }
}
