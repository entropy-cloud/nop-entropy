/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.time.CoreMetrics;
import io.nop.api.core.time.IEstimatedClock;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.DaoErrors;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dataset.IDataRow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_EXPIRE_AT;
import static io.nop.db.migration.DbMigrationErrors.ARG_EXPIRE_AT_CLOCK;
import static io.nop.db.migration.DbMigrationErrors.ARG_EXPIRE_AT_UNIT;
import static io.nop.db.migration.DbMigrationErrors.ARG_HOLDER_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_LOCK_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_LOCK_PROVIDER;
import static io.nop.db.migration.DbMigrationErrors.ARG_LOCK_REASON;
import static io.nop.db.migration.DbMigrationErrors.ARG_LOCK_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ARG_QUERY_SPACE;
import static io.nop.db.migration.DbMigrationErrors.ARG_REQUESTER_HOLDER_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_WAIT_TIME;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_LOST;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_TIMEOUT;

/**
 * The lease-backed guard-table carrier (D3/D4/D5/D14): a single row per resource in
 * {@value #GUARD_TABLE_NAME}, acquired by a conditional INSERT, taken over from an expired
 * holder by a conditional UPDATE, renewed and released by owner + version conditions.
 *
 * <p>All statements are rendered by {@link LockSqlTemplates} for the dialect of the target
 * querySpace and executed through {@link IJdbcTemplate}; this class never opens a
 * {@code Connection} and never branches on a dialect name.</p>
 *
 * <p>The table is created by a plain {@code CREATE TABLE} after an existence probe (never by
 * a conditional-create clause): on failure probe again - a concurrent creator winning the
 * race is fine, any other failure is rethrown unchanged. Expiry is always decided inside the
 * conditional statement by {@code CURRENT_TIMESTAMP} (the database clock), while a new lease
 * is written as {@code max(dbNow) + lease}.</p>
 *
 * <p>The legacy table {@value #LEGACY_GUARD_TABLE_NAME} is neither read nor written: it has
 * no lease columns and its rows would never expire.</p>
 */
public class GuardTableLockGuard implements IMigrationLockGuard {
    private static final Logger LOG = LoggerFactory.getLogger(GuardTableLockGuard.class);

    public static final String GUARD_TABLE_NAME = "nop_db_migration_lock_lease";

    /**
     * The pre-lease guard table of the advisory-lock generation. Kept only as an operational
     * reference: the new code never reads, migrates or drops it (D15).
     */
    public static final String LEGACY_GUARD_TABLE_NAME = "nop_db_migration_lock_guard";

    public static final long DEFAULT_RETRY_INTERVAL_MILLIS = 100L;

    /** {@code lock_name} column precision; a longer resource name is a typed failure (D4). */
    public static final int MAX_LOCK_NAME_LENGTH = 200;

    public static final String LOCK_REASON_INTERNAL = "db-migration-internal";

    /** Time semantics of the holder information reported on a timeout. */
    static final String EXPIRE_AT_UNIT = "ms";
    static final String EXPIRE_AT_CLOCK = "database clock (lease_expire_at compared with CURRENT_TIMESTAMP)";

    private final IJdbcTemplate jdbcTemplate;
    private final String querySpace;
    private final long waitTimeMillis;
    private final long leaseTimeMillis;
    private final long retryIntervalMillis;
    private final String owner;
    private final MigrationLeaseRegistry leaseRegistry;
    private final LockSqlTemplates sqlTemplates;
    private final Map<String, IMigrationLockHandle> held = new ConcurrentHashMap<>();

    private volatile boolean guardTableReady;

    public GuardTableLockGuard(IJdbcTemplate jdbcTemplate, String querySpace,
                               long waitTimeMillis, long leaseTimeMillis) {
        this(jdbcTemplate, querySpace, waitTimeMillis, leaseTimeMillis,
                DEFAULT_RETRY_INTERVAL_MILLIS, new MigrationLeaseRegistry());
    }

    public GuardTableLockGuard(IJdbcTemplate jdbcTemplate, String querySpace,
                               long waitTimeMillis, long leaseTimeMillis, long retryIntervalMillis,
                               MigrationLeaseRegistry leaseRegistry) {
        this(jdbcTemplate, querySpace, waitTimeMillis, leaseTimeMillis, retryIntervalMillis,
                leaseRegistry, MigrationLockFactory.newHolderId());
    }

    GuardTableLockGuard(IJdbcTemplate jdbcTemplate, String querySpace,
                        long waitTimeMillis, long leaseTimeMillis, long retryIntervalMillis,
                        MigrationLeaseRegistry leaseRegistry, String owner) {
        this.jdbcTemplate = jdbcTemplate;
        this.querySpace = querySpace == null || querySpace.trim().isEmpty() ? "default" : querySpace;
        this.waitTimeMillis = waitTimeMillis;
        this.leaseTimeMillis = leaseTimeMillis;
        this.retryIntervalMillis = retryIntervalMillis;
        this.leaseRegistry = leaseRegistry == null ? new MigrationLeaseRegistry() : leaseRegistry;
        this.owner = owner;
        this.sqlTemplates = new LockSqlTemplates(jdbcTemplate.getDialectForQuerySpace(this.querySpace),
                GUARD_TABLE_NAME);
    }

    public String getOwner() {
        return owner;
    }

    public MigrationLeaseRegistry getLeaseRegistry() {
        return leaseRegistry;
    }

    public String getQuerySpace() {
        return querySpace;
    }

    // ------------------------------------------------------------------
    // IMigrationLockGuard: inner guard primitive of the ledger
    // ------------------------------------------------------------------

    @Override
    public void acquire(String lockName) {
        if (held.containsKey(lockName)) {
            throw lockFailed(lockName, "acquire",
                    new IllegalStateException("the inner lock is already held by this guard"));
        }
        IMigrationLockHandle handle = acquireLease(lockName, LOCK_REASON_INTERNAL);
        IMigrationLockHandle previous = held.putIfAbsent(lockName, handle);
        if (previous != null) {
            try {
                handle.release();
            } catch (RuntimeException e) {
                LOG.warn("nop.db.migration.lock-release-failed: lockName={}", lockName, e);
            }
            throw lockFailed(lockName, "acquire",
                    new IllegalStateException("the inner lock was acquired concurrently by this guard"));
        }
    }

    @Override
    public void release(String lockName) {
        IMigrationLockHandle handle = held.remove(lockName);
        if (handle != null) {
            handle.release();
        }
    }

    // ------------------------------------------------------------------
    // lease primitive
    // ------------------------------------------------------------------

    /**
     * Acquires one lease row, waiting at most the configured wait time. A held INSERT is the
     * fast path; on failure the row is read and an expired holder is taken over by a
     * conditional UPDATE. Only "another unexpired holder" is a retryable competition.
     */
    public IMigrationLockHandle acquireLease(String lockName, String reason) {
        validateLockName(lockName);
        ensureGuardTable();

        long deadlineNanos = CoreMetrics.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitTimeMillis);
        RuntimeException lastInsertError = null;

        while (true) {
            long leaseExpireAt = newLeaseExpireAt();
            lastInsertError = null;
            try {
                long inserted = insertRow(lockName, leaseExpireAt, reason);
                if (inserted == 1) {
                    return registerHandle(lockName, reason, 1L);
                }
            } catch (RuntimeException e) {
                // keep the last INSERT failure: a timeout must report it together with the holder
                lastInsertError = e;
            }

            LockRow observed = readRow(lockName);
            if (observed != null) {
                long preempted = preemptRow(lockName, leaseExpireAt, reason, observed);
                if (preempted == 1) {
                    return registerHandle(lockName, reason, observed.version + 1);
                }
            } else if (lastInsertError != null) {
                // A duplicate key whose row vanished means the holder released between the
                // failed INSERT and the read: that is a bounded wait, not a DB failure. Any
                // other INSERT failure with no competing row is the real cause and is
                // rethrown unchanged (never retried as "holder is present").
                if (!isDuplicateKey(lastInsertError)) {
                    throw lastInsertError;
                }
            } else {
                throw lockFailed(lockName, "acquire",
                        new IllegalStateException("the conditional insert affected no row and no lock row exists"));
            }

            if (CoreMetrics.nanoTime() - deadlineNanos >= 0) {
                throw lockTimeout(lockName, observed, lastInsertError);
            }
            sleepBeforeRetry(lockName);
        }
    }

    private void validateLockName(String lockName) {
        if (lockName == null || lockName.isEmpty()) {
            throw lockFailed(String.valueOf(lockName), "acquire",
                    new IllegalArgumentException("the lock name must not be empty"));
        }
        if (lockName.length() > MAX_LOCK_NAME_LENGTH) {
            throw lockFailed(lockName, "acquire",
                    new IllegalArgumentException("the lock name is " + lockName.length()
                            + " characters, the guard column only holds " + MAX_LOCK_NAME_LENGTH
                            + "; it is rejected instead of truncated (a truncated name would collide)"));
        }
    }

    /**
     * D4: plain CREATE TABLE guarded by a preceding existence probe. A concurrent creator may
     * win the race; that is detected by re-probing after the failure and is the only accepted
     * failure - everything else is rethrown unchanged (no SQLState / message classification).
     */
    private void ensureGuardTable() {
        if (guardTableReady) {
            return;
        }
        synchronized (this) {
            if (guardTableReady) {
                return;
            }
            if (!jdbcTemplate.existsTable(querySpace, GUARD_TABLE_NAME)) {
                try {
                    execute("create-migration-lock-lease-table", sqlTemplates.createTable());
                } catch (RuntimeException createError) {
                    boolean exists;
                    try {
                        exists = jdbcTemplate.existsTable(querySpace, GUARD_TABLE_NAME);
                    } catch (RuntimeException probeError) {
                        probeError.addSuppressed(createError);
                        throw probeError;
                    }
                    if (!exists) {
                        throw createError;
                    }
                    LOG.info("nop.db.migration.lock-table-created-concurrently: table={}, querySpace={}",
                            GUARD_TABLE_NAME, querySpace);
                }
            }
            guardTableReady = true;
        }
    }

    private long insertRow(String lockName, long leaseExpireAt, String reason) {
        return jdbcTemplate.executeUpdate(SQL.begin().querySpace(querySpace)
                .name("migration-lock-lease-insert")
                .sql(sqlTemplates.insertRow(), lockName, owner, toLocalDateTime(leaseExpireAt), reason)
                .end());
    }

    private LockRow readRow(String lockName) {
        LockRow[] result = new LockRow[1];
        jdbcTemplate.executeQuery(SQL.begin().querySpace(querySpace)
                .name("migration-lock-lease-read")
                .sql(sqlTemplates.readRow(), lockName)
                .end(), dataSet -> {
            for (IDataRow row : dataSet) {
                Instant expireAt = row.getInstant(1);
                result[0] = new LockRow(row.getString(0),
                        expireAt == null ? 0L : expireAt.toEpochMilli(),
                        row.getLong(2), row.getString(3));
                break;
            }
            return null;
        });
        return result[0];
    }

    private long preemptRow(String lockName, long leaseExpireAt, String reason, LockRow observed) {
        return jdbcTemplate.executeUpdate(SQL.begin().querySpace(querySpace)
                .name("migration-lock-lease-preempt")
                .sql(sqlTemplates.preemptRow(), owner, toLocalDateTime(leaseExpireAt), reason,
                        lockName, observed.owner, observed.version)
                .end());
    }

    private boolean renewLease(String lockName, String holderId, long version) {
        long updated = jdbcTemplate.executeUpdate(SQL.begin().querySpace(querySpace)
                .name("migration-lock-lease-renew")
                .sql(sqlTemplates.renewRow(), toLocalDateTime(newLeaseExpireAt()),
                        lockName, holderId, version)
                .end());
        return updated == 1;
    }

    private long deleteRow(String lockName, String holderId, long version) {
        return jdbcTemplate.executeUpdate(SQL.begin().querySpace(querySpace)
                .name("migration-lock-lease-release")
                .sql(sqlTemplates.releaseRow(), lockName, holderId, version)
                .end());
    }

    /**
     * D14: a new lease is {@code max(dbNow) + lease}; the estimated clock returns an interval
     * and only its upper bound is safe for writing (the lower bound would underestimate the
     * lease).
     */
    private long newLeaseExpireAt() {
        IEstimatedClock clock = jdbcTemplate.getDbEstimatedClock(querySpace);
        return clock.getMaxCurrentTimeMillis() + leaseTimeMillis;
    }

    private void execute(String name, String sql) {
        jdbcTemplate.executeUpdate(SQL.begin().querySpace(querySpace).name(name).sql(sql).end());
    }

    private void sleepBeforeRetry(String lockName) {
        try {
            Thread.sleep(retryIntervalMillis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw lockFailed(lockName, "acquire-wait", e);
        }
    }

    private IMigrationLockHandle registerHandle(String lockName, String reason, long version) {
        LeaseHandle handle = new LeaseHandle(lockName, owner, version);
        leaseRegistry.register(handle);
        return handle;
    }

    private NopException lockTimeout(String lockName, LockRow observed, RuntimeException insertError) {
        NopException error = new NopException(ERR_DB_MIGRATION_LOCK_TIMEOUT)
                .param(ARG_LOCK_NAME, lockName)
                .param(ARG_QUERY_SPACE, querySpace)
                .param(ARG_WAIT_TIME, waitTimeMillis)
                .param(ARG_REQUESTER_HOLDER_ID, owner);
        if (observed != null) {
            error.param(ARG_HOLDER_ID, observed.owner)
                    .param(ARG_LOCK_REASON, observed.reason)
                    .param(ARG_EXPIRE_AT, observed.leaseExpireAt)
                    .param(ARG_EXPIRE_AT_UNIT, EXPIRE_AT_UNIT)
                    .param(ARG_EXPIRE_AT_CLOCK, EXPIRE_AT_CLOCK)
                    .param(ARG_LOCK_VERSION, observed.version);
        }
        if (insertError != null) {
            error.addSuppressed(insertError);
        }
        return error;
    }

    /**
     * Whether the failure is the platform's already-translated duplicate-key error. This is a
     * typed error code, not a SQLState / message classification, and is the same signal the
     * platform {@code SysDaoResourceLockManager} uses for lock contention.
     */
    private static boolean isDuplicateKey(Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof NopException
                    && DaoErrors.ERR_SQL_DUPLICATE_KEY.getErrorCode()
                    .equals(((NopException) current).getErrorCode())) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private NopException lockFailed(String lockName, String action, Throwable cause) {
        return new NopException(ERR_DB_MIGRATION_LOCK_FAILED, cause)
                .param(ARG_LOCK_PROVIDER, MigrationLockProvider.GUARD_TABLE.configName())
                .param(ARG_LOCK_NAME, lockName)
                .param(ARG_DETAIL, action + " failed: " + cause);
    }

    private NopException lockLost(String lockName, String holderId) {
        return new NopException(ERR_DB_MIGRATION_LOCK_LOST)
                .param(ARG_LOCK_NAME, lockName)
                .param(ARG_QUERY_SPACE, querySpace)
                .param(ARG_HOLDER_ID, holderId);
    }

    static LocalDateTime toLocalDateTime(long epochMillis) {
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), ZoneId.systemDefault());
    }

    private record LockRow(String owner, long leaseExpireAt, long version, String reason) {
    }

    /**
     * One held lease. The handle is unregistered from the renewal set before the row is
     * released, so a concurrent renewal can never touch a handle that is being released (D6).
     */
    final class LeaseHandle extends AbstractMigrationLockHandle {
        private final long version;

        LeaseHandle(String resourceId, String holderId, long version) {
            super(resourceId, holderId);
            this.version = version;
        }

        long getVersion() {
            return version;
        }

        @Override
        protected boolean doRenew() {
            try {
                return renewLease(getResourceId(), getHolderId(), version);
            } catch (RuntimeException e) {
                throw lockFailed(getResourceId(), "renew", e);
            }
        }

        @Override
        protected boolean doIsHoldingLock() {
            LockRow row;
            try {
                row = readRow(getResourceId());
            } catch (RuntimeException e) {
                throw lockFailed(getResourceId(), "isHoldingLock", e);
            }
            // owner + fencing version: the preempted holder never matches the new row
            return row != null && getHolderId().equals(row.owner()) && version == row.version();
        }

        @Override
        protected void doRelease() {
            try {
                long deleted = deleteRow(getResourceId(), getHolderId(), version);
                if (deleted == 0) {
                    throw lockLost(getResourceId(), getHolderId());
                }
            } catch (NopException e) {
                if (ERR_DB_MIGRATION_LOCK_LOST.getErrorCode().equals(e.getErrorCode())) {
                    throw e;
                }
                LOG.warn("nop.db.migration.lock-release-failed: resourceId={}, holderId={}",
                        getResourceId(), getHolderId(), e);
            } catch (RuntimeException e) {
                // D5: a release failure never masks the command result; the lease expires
                LOG.warn("nop.db.migration.lock-release-failed: resourceId={}, holderId={}",
                        getResourceId(), getHolderId(), e);
            }
        }
    }

}
