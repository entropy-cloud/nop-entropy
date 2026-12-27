/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.concurrent.lock.IResourceLock;
import io.nop.commons.concurrent.lock.IResourceLockManager;
import io.nop.commons.concurrent.lock.IResourceLockState;
import io.nop.commons.concurrent.lock.impl.LocalResourceLockManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_EXPIRE_AT;
import static io.nop.db.migration.DbMigrationErrors.ARG_EXPIRE_AT_CLOCK;
import static io.nop.db.migration.DbMigrationErrors.ARG_EXPIRE_AT_UNIT;
import static io.nop.db.migration.DbMigrationErrors.ARG_HOLDER_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_LOCK_MANAGER;
import static io.nop.db.migration.DbMigrationErrors.ARG_LOCK_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_LOCK_REASON;
import static io.nop.db.migration.DbMigrationErrors.ARG_LOCK_TIME;
import static io.nop.db.migration.DbMigrationErrors.ARG_LOCK_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ARG_LOCK_PROVIDER;
import static io.nop.db.migration.DbMigrationErrors.ARG_QUERY_SPACE;
import static io.nop.db.migration.DbMigrationErrors.ARG_REQUESTER_HOLDER_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_WAIT_TIME;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_TIMEOUT;

/**
 * Main path: the command lock backed by the platform {@link IResourceLockManager} (D2).
 *
 * <p>Acquisition is explicit: {@code getLock(resourceId, holderId)} + {@code
 * setLockReason} + {@code tryLockWithLease(waitTime, leaseTime)}. {@code runWithLock} is
 * deliberately not used because it applies the manager defaults and ignores this engine's
 * configured timings.</p>
 *
 * <p>On timeout the holder information is read from {@link IResourceLockState}
 * (best-effort): a failing state read is attached as a suppressed exception and the
 * {@code LOCK_TIMEOUT} error is thrown anyway.</p>
 */
public final class ResourceLockMigrationLock implements IMigrationLock {

    private static final Logger LOG = LoggerFactory.getLogger(ResourceLockMigrationLock.class);

    /** Lock reason recorded in the lock state (visible to the next waiter). */
    public static final String LOCK_REASON = "db-migration";

    /** Time unit of {@code IResourceLockState} values for the in-process manager. */
    static final String UNIT_NANOS = "ns";
    static final String CLOCK_MONOTONIC = "monotonic";
    /** Best-effort description for DB-backed managers (IResourceLockState epoch semantics). */
    static final String UNIT_MILLIS = "ms";
    static final String CLOCK_EPOCH = "epoch-millis (wall or database clock)";

    private final IResourceLockManager lockManager;
    private final long waitTimeMillis;
    private final long leaseTimeMillis;
    private final String holderId;
    private final MigrationLeaseRegistry leaseRegistry = new MigrationLeaseRegistry();

    public ResourceLockMigrationLock(IResourceLockManager lockManager, long waitTimeMillis,
                                     long leaseTimeMillis) {
        this(lockManager, waitTimeMillis, leaseTimeMillis, MigrationLockFactory.newHolderId());
    }

    ResourceLockMigrationLock(IResourceLockManager lockManager, long waitTimeMillis,
                              long leaseTimeMillis, String holderId) {
        this.lockManager = lockManager;
        this.waitTimeMillis = waitTimeMillis;
        this.leaseTimeMillis = leaseTimeMillis;
        this.holderId = holderId;
    }

    @Override
    public MigrationLockProvider getProvider() {
        return MigrationLockProvider.RESOURCE_LOCK;
    }

    public String getHolderId() {
        return holderId;
    }

    @Override
    public MigrationLeaseRegistry getLeaseRegistry() {
        return leaseRegistry;
    }

    @Override
    public long getLeaseTimeMillis() {
        return leaseTimeMillis;
    }

    @Override
    public IMigrationLockHandle acquire(String querySpace) {
        String resourceId = IMigrationLock.resourceId(querySpace);
        IResourceLock lock;
        try {
            lock = lockManager.getLock(resourceId, holderId);
            lock.setLockReason(LOCK_REASON);
        } catch (Exception e) {
            throw lockFailed(resourceId, "getLock", e);
        }

        boolean acquired;
        try {
            acquired = lock.tryLockWithLease(waitTimeMillis, leaseTimeMillis);
        } catch (Exception e) {
            throw lockFailed(resourceId, "tryLockWithLease", e);
        }
        if (!acquired) {
            throw lockTimeout(resourceId, querySpace);
        }
        ResourceLockHandle handle = new ResourceLockHandle(resourceId, holderId, lock, leaseTimeMillis);
        leaseRegistry.register(handle);
        return handle;
    }

    private NopException lockTimeout(String resourceId, String querySpace) {
        NopException error = new NopException(ERR_DB_MIGRATION_LOCK_TIMEOUT)
                .param(ARG_LOCK_NAME, resourceId)
                .param(ARG_QUERY_SPACE, querySpace)
                .param(ARG_WAIT_TIME, waitTimeMillis)
                .param(ARG_REQUESTER_HOLDER_ID, holderId);
        try {
            IResourceLockState state = lockManager.getLockState(resourceId);
            if (state != null) {
                boolean local = lockManager instanceof LocalResourceLockManager;
                error.param(ARG_HOLDER_ID, state.getLockerId())
                        .param(ARG_LOCK_REASON, state.getLockReason())
                        .param(ARG_LOCK_TIME, state.getLockTime())
                        .param(ARG_EXPIRE_AT, state.getExpireTime())
                        .param(ARG_EXPIRE_AT_UNIT, local ? UNIT_NANOS : UNIT_MILLIS)
                        .param(ARG_EXPIRE_AT_CLOCK, local ? CLOCK_MONOTONIC : CLOCK_EPOCH)
                        .param(ARG_LOCK_VERSION, state.getVersion());
            }
        } catch (Exception stateError) {
            // best-effort diagnosis: never replace the timeout with the state error
            error.addSuppressed(stateError);
        }
        return error;
    }

    private NopException lockFailed(String resourceId, String action, Exception cause) {
        return new NopException(ERR_DB_MIGRATION_LOCK_FAILED, cause)
                .param(ARG_LOCK_PROVIDER, MigrationLockProvider.RESOURCE_LOCK.configName())
                .param(ARG_LOCK_NAME, resourceId)
                .param(ARG_LOCK_MANAGER, lockManager.getClass().getName())
                .param(ARG_DETAIL, action + " failed: " + cause);
    }

    /**
     * Handle over one platform {@link IResourceLock}. Renewal is the lease reset of the
     * platform lock; {@code false} means the lease was lost.
     */
    static final class ResourceLockHandle extends AbstractMigrationLockHandle {
        private final IResourceLock lock;
        private final long leaseTimeMillis;

        ResourceLockHandle(String resourceId, String holderId, IResourceLock lock, long leaseTimeMillis) {
            super(resourceId, holderId);
            this.lock = lock;
            this.leaseTimeMillis = leaseTimeMillis;
        }

        @Override
        protected boolean doRenew() {
            try {
                return lock.tryResetLease(leaseTimeMillis);
            } catch (Exception e) {
                throw new NopException(ERR_DB_MIGRATION_LOCK_FAILED, e)
                        .param(ARG_LOCK_PROVIDER, MigrationLockProvider.RESOURCE_LOCK.configName())
                        .param(ARG_LOCK_NAME, getResourceId())
                        .param(ARG_DETAIL, "tryResetLease failed: " + e);
            }
        }

        @Override
        protected boolean doIsHoldingLock() {
            try {
                return lock.isHoldingLock();
            } catch (Exception e) {
                throw new NopException(ERR_DB_MIGRATION_LOCK_FAILED, e)
                        .param(ARG_LOCK_PROVIDER, MigrationLockProvider.RESOURCE_LOCK.configName())
                        .param(ARG_LOCK_NAME, getResourceId())
                        .param(ARG_DETAIL, "isHoldingLock failed: " + e);
            }
        }

        @Override
        protected void doRelease() {
            try {
                lock.unlock();
            } catch (Exception e) {
                // D5: a release failure never masks the command result; the lease expires.
                LOG.warn("nop.db.migration.lock-release-failed: resourceId={}, holderId={}",
                        getResourceId(), getHolderId(), e);
            }
        }
    }
}
