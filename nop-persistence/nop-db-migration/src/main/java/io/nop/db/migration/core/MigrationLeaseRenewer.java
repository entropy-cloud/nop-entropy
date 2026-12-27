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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.atomic.AtomicInteger;

import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_HOLDER_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_LOCK_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_LOCK_PROVIDER;
import static io.nop.db.migration.DbMigrationErrors.ARG_QUERY_SPACE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_LOST;

/**
 * Lease renewal of one command (D6): a daemon thread renews every lease of the command's
 * {@link MigrationLeaseRegistry} once per third of the lease, so a command that runs longer
 * than the lease keeps the lock (the wait timeout only bounds acquisition, D7).
 *
 * <p>The thread runs inside {@link ReadWriteHint#runWithPrimary}: a new thread does not inherit
 * the command thread's ThreadLocal hint, and renewing through a replica would not see the lock
 * row.</p>
 *
 * <p>A failed renewal (a handle reports lost, or the renewal throws) records the lost cause
 * and ends the thread. The command thread then aborts at the next change boundary with
 * {@code LOCK_LOST}. {@link #stop()} joins the thread with a bound: a renewal stuck in a
 * database call is logged and abandoned instead of blocking the command.</p>
 */
public final class MigrationLeaseRenewer {

    private static final Logger LOG = LoggerFactory.getLogger(MigrationLeaseRenewer.class);

    /** Bound of the join on the renewal thread at command end. */
    public static final long DEFAULT_JOIN_TIMEOUT_MILLIS = 5_000L;

    /** Bound for acquiring the lease monitor during a boundary ownership check. */
    public static final long CHECK_MONITOR_TIMEOUT_MILLIS = 5_000L;

    static final String THREAD_NAME = "db-migration-lease-renewer";

    private final MigrationLeaseRegistry registry;
    private final long renewalPeriodMillis;
    private final long joinTimeoutMillis;
    private final long checkMonitorTimeoutMillis;

    private final Object stopMonitor = new Object();
    private boolean stopped;
    private Thread thread;

    private final AtomicInteger renewalCount = new AtomicInteger();
    private volatile LostLease lost;

    public MigrationLeaseRenewer(MigrationLeaseRegistry registry, long renewalPeriodMillis) {
        this(registry, renewalPeriodMillis, DEFAULT_JOIN_TIMEOUT_MILLIS);
    }

    public MigrationLeaseRenewer(MigrationLeaseRegistry registry, long renewalPeriodMillis,
                                 long joinTimeoutMillis) {
        this(registry, renewalPeriodMillis, joinTimeoutMillis, CHECK_MONITOR_TIMEOUT_MILLIS);
    }

    public MigrationLeaseRenewer(MigrationLeaseRegistry registry, long renewalPeriodMillis,
                                 long joinTimeoutMillis, long checkMonitorTimeoutMillis) {
        if (registry == null) {
            throw new IllegalArgumentException("the lease registry must not be null");
        }
        if (renewalPeriodMillis <= 0) {
            throw new IllegalArgumentException("the renewal period must be positive: " + renewalPeriodMillis);
        }
        if (joinTimeoutMillis < 0 || checkMonitorTimeoutMillis < 0) {
            throw new IllegalArgumentException("the join/check timeouts must not be negative");
        }
        this.registry = registry;
        this.renewalPeriodMillis = renewalPeriodMillis;
        this.joinTimeoutMillis = joinTimeoutMillis;
        this.checkMonitorTimeoutMillis = checkMonitorTimeoutMillis;
    }

    public long getRenewalPeriodMillis() {
        return renewalPeriodMillis;
    }

    public int getRenewalCount() {
        return renewalCount.get();
    }

    public LostLease getLost() {
        return lost;
    }

    public boolean isThreadAlive() {
        Thread t = thread;
        return t != null && t.isAlive();
    }

    public boolean isDaemonThread() {
        Thread t = thread;
        return t != null && t.isDaemon();
    }

    /**
     * Starts the daemon renewal thread. A renewer is started once per command.
     */
    public void start() {
        synchronized (stopMonitor) {
            if (thread != null) {
                throw new IllegalStateException("the lease renewer is already started");
            }
            Thread t = new Thread(this::runRenewal, THREAD_NAME);
            t.setDaemon(true);
            thread = t;
            t.start();
        }
    }

    private void runRenewal() {
        // D6/D14: a new thread does not inherit the command's primary hint
        ReadWriteHint.runWithPrimary(() -> {
            while (true) {
                synchronized (stopMonitor) {
                    if (stopped) {
                        return;
                    }
                    try {
                        stopMonitor.wait(renewalPeriodMillis);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    if (stopped) {
                        return;
                    }
                }
                try {
                    MigrationLeaseRegistry.RenewalOutcome outcome = registry.renewAllWithOutcome();
                    renewalCount.incrementAndGet();
                    if (!outcome.isAllHeld()) {
                        lost = LostLease.of(outcome);
                        LOG.warn("nop.db.migration.lease-renewal-lost: handle={}, cause={}",
                                outcome.getLostHandle(), String.valueOf(outcome.getCause()));
                        return;
                    }
                } catch (RuntimeException e) {
                    lost = LostLease.of(e);
                    LOG.warn("nop.db.migration.lease-renewal-failed: {}", String.valueOf(e));
                    return;
                }
            }
        });
    }

    /**
     * Change-boundary check (D6): aborts with {@code LOCK_LOST} when the renewal already lost a
     * lease, or when a lease no longer owns its lock (a single mismatch is confirmed a second
     * time by the registry before it is judged lost). A monitor that can not be acquired in
     * time is a typed {@code LOCK_FAILED}, never a silent pass.
     */
    public void checkHeld() {
        LostLease current = lost;
        if (current != null) {
            throw current.toError();
        }
        IMigrationLockHandle notHolding;
        try {
            notHolding = registry.findNotHolding(checkMonitorTimeoutMillis);
        } catch (RuntimeException e) {
            throw new NopException(ERR_DB_MIGRATION_LOCK_FAILED, e)
                    .param(ARG_LOCK_PROVIDER, "n/a")
                    .param(ARG_DETAIL, "the lock ownership could not be verified at a change boundary: " + e);
        }
        if (notHolding != null) {
            LostLease lostLease = LostLease.of(notHolding);
            lost = lostLease;
            throw lostLease.toError();
        }
    }

    /**
     * Stops the renewal thread with a bounded join.
     *
     * @return {@code true} when the thread terminated in time; {@code false} when it was
     *         abandoned (a warning is logged) and the caller must continue with the release
     */
    public boolean stop() {
        Thread t;
        synchronized (stopMonitor) {
            stopped = true;
            stopMonitor.notifyAll();
            t = thread;
        }
        if (t == null) {
            return true;
        }
        try {
            t.join(joinTimeoutMillis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (t.isAlive()) {
            LOG.warn("nop.db.migration.lease-renewer-join-timeout: the renewal thread is still running after "
                    + "{}ms (stuck in a lock operation); the command continues and releases its leases",
                    joinTimeoutMillis);
            return false;
        }
        return true;
    }

    /**
     * One lost lease: the handle that reported it (when known) and the cause (an exception or
     * a {@code LOCK_LOST} error built by the handle).
     */
    public static final class LostLease {
        private final IMigrationLockHandle handle;
        private final Throwable cause;

        private LostLease(IMigrationLockHandle handle, Throwable cause) {
            this.handle = handle;
            this.cause = cause;
        }

        static LostLease of(MigrationLeaseRegistry.RenewalOutcome outcome) {
            return new LostLease(outcome.getLostHandle(), outcome.getCause());
        }

        static LostLease of(IMigrationLockHandle handle) {
            Throwable cause = handle instanceof AbstractMigrationLockHandle
                    ? ((AbstractMigrationLockHandle) handle).getLostCause() : null;
            return new LostLease(handle, cause);
        }

        static LostLease of(Throwable cause) {
            return new LostLease(null, cause);
        }

        public IMigrationLockHandle getHandle() {
            return handle;
        }

        public Throwable getCause() {
            return cause;
        }

        /**
         * The typed error reported to the caller: always {@code LOCK_LOST}. A cause that is
         * already a {@code LOCK_LOST} error is reported as is; any other cause is kept as the
         * cause of the new error.
         */
        public NopException toError() {
            if (cause instanceof NopException
                    && ERR_DB_MIGRATION_LOCK_LOST.getErrorCode().equals(((NopException) cause).getErrorCode())) {
                return (NopException) cause;
            }
            NopException error = cause == null
                    ? new NopException(ERR_DB_MIGRATION_LOCK_LOST)
                    : new NopException(ERR_DB_MIGRATION_LOCK_LOST, cause);
            String resourceId = handle == null ? null : handle.getResourceId();
            return error.param(ARG_LOCK_NAME, resourceId)
                    .param(ARG_QUERY_SPACE, IMigrationLock.querySpaceOf(resourceId))
                    .param(ARG_HOLDER_ID, handle == null ? null : handle.getHolderId());
        }
    }
}
