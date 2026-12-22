/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;

import java.util.concurrent.atomic.AtomicInteger;

import static io.nop.db.migration.DbMigrationErrors.ARG_HOLDER_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_LOCK_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_QUERY_SPACE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_LOST;

/**
 * Handle state machine shared by the lock carriers (D6).
 *
 * <p>States: {@code HELD -> RELEASING -> RELEASED}. {@link #release()} is the only
 * transition driver and is idempotent: only the first caller moves the handle out of
 * {@code HELD}. {@link #renew()} refuses to renew a handle that is no longer held, so a
 * concurrent release can never be mistaken for a lost lease.</p>
 *
 * <p>A failed renewal records the lost cause on the handle (the cause survives until the
 * command reports {@code LOCK_LOST}). The handle is unregistered from the renewal set before
 * its carrier row is released, so a renewal can never touch a handle that is being released;
 * that unregistration is bounded, because a renewal stuck in a database call must not block
 * the command forever.</p>
 */
abstract class AbstractMigrationLockHandle implements IMigrationLockHandle {

    private static final int HELD = 0;
    private static final int RELEASING = 1;
    private static final int RELEASED = 2;

    /** Bound for unregistering during release; a stuck renewal only delays the release this long. */
    static final long UNREGISTER_TIMEOUT_MILLIS = 1_000L;

    private final String resourceId;
    private final String holderId;
    private final AtomicInteger state = new AtomicInteger(HELD);
    private volatile Throwable lostCause;
    private volatile MigrationLeaseRegistry leaseRegistry;

    protected AbstractMigrationLockHandle(String resourceId, String holderId) {
        this.resourceId = resourceId;
        this.holderId = holderId;
    }

    @Override
    public final String getResourceId() {
        return resourceId;
    }

    @Override
    public final String getHolderId() {
        return holderId;
    }

    @Override
    public final boolean isHeld() {
        return state.get() == HELD;
    }

    @Override
    public final boolean renew() {
        if (state.get() != HELD) {
            return false;
        }
        try {
            boolean renewed = doRenew();
            if (!renewed) {
                lostCause = newLostError();
            }
            return renewed;
        } catch (RuntimeException e) {
            lostCause = e;
            throw e;
        }
    }

    @Override
    public final boolean isHoldingLock() {
        if (state.get() != HELD || lostCause != null) {
            return false;
        }
        return doIsHoldingLock();
    }

    @Override
    public final void release() {
        if (!state.compareAndSet(HELD, RELEASING)) {
            return;
        }
        try {
            MigrationLeaseRegistry registry = leaseRegistry;
            if (registry != null) {
                registry.unregisterBounded(this, UNREGISTER_TIMEOUT_MILLIS);
            }
            doRelease();
        } finally {
            state.set(RELEASED);
        }
    }

    /**
     * The renewal set this handle belongs to; attached when the handle is registered.
     */
    void attachRegistry(MigrationLeaseRegistry registry) {
        this.leaseRegistry = registry;
    }

    /**
     * Why the lease was lost (a failed renewal or its exception), or {@code null} while held.
     */
    public final Throwable getLostCause() {
        return lostCause;
    }

    /**
     * Carrier-specific lease extension / ownership check.
     *
     * @return false when the lease is lost
     */
    protected abstract boolean doRenew();

    /**
     * Carrier-specific ownership check (owner + fencing version for the guard table, the
     * platform lock state for the main path).
     */
    protected abstract boolean doIsHoldingLock();

    /**
     * Carrier-specific release; must not throw on a lost lease (log and continue).
     */
    protected abstract void doRelease();

    final NopException newLostError() {
        return newLostError(lostCause);
    }

    final NopException newLostError(Throwable cause) {
        NopException error = cause == null
                ? new NopException(ERR_DB_MIGRATION_LOCK_LOST)
                : new NopException(ERR_DB_MIGRATION_LOCK_LOST, cause);
        return error.param(ARG_LOCK_NAME, resourceId)
                .param(ARG_QUERY_SPACE, IMigrationLock.querySpaceOf(resourceId))
                .param(ARG_HOLDER_ID, holderId);
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + "[resourceId=" + resourceId
                + ",holderId=" + holderId + ",state=" + state.get() + "]";
    }
}
