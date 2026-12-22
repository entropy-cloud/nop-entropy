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
import io.nop.commons.concurrent.lock.impl.IResourceLockManagerImplementor;
import io.nop.commons.concurrent.lock.impl.LocalResourceLockManager;
import io.nop.commons.concurrent.lock.impl.ResourceLock;
import jakarta.annotation.Nonnull;
import org.junit.jupiter.api.Test;

import static io.nop.db.migration.DbMigrationErrors.ARG_EXPIRE_AT;
import static io.nop.db.migration.DbMigrationErrors.ARG_EXPIRE_AT_CLOCK;
import static io.nop.db.migration.DbMigrationErrors.ARG_EXPIRE_AT_UNIT;
import static io.nop.db.migration.DbMigrationErrors.ARG_HOLDER_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_LOCK_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_LOCK_REASON;
import static io.nop.db.migration.DbMigrationErrors.ARG_LOCK_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ARG_QUERY_SPACE;
import static io.nop.db.migration.DbMigrationErrors.ARG_REQUESTER_HOLDER_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_WAIT_TIME;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_TIMEOUT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Wait-timeout semantics (D2/D13): the timeout is typed and carries the holder information read
 * from {@code IResourceLockState}; a failing state read is suppressed, never substituted for the
 * timeout.
 */
class TestMigrationLockTimeout {

    @Test
    void testWaitTimeoutCarriesHolder() {
        LocalResourceLockManager manager = new LocalResourceLockManager();
        String holderA = "db-migration:111#aaaaaaaa";
        String holderB = "db-migration:222#bbbbbbbb";

        IMigrationLockHandle first = new ResourceLockMigrationLock(manager, 200, 5_000, holderA)
                .acquire("default");
        try {
            NopException e = assertThrows(NopException.class,
                    () -> new ResourceLockMigrationLock(manager, 50, 5_000, holderB).acquire("default"));

            assertEquals(ERR_DB_MIGRATION_LOCK_TIMEOUT.getErrorCode(), e.getErrorCode());
            assertEquals("db-migration/default", e.getParam(ARG_LOCK_NAME));
            assertEquals("default", e.getParam(ARG_QUERY_SPACE));
            assertEquals(50L, e.getParam(ARG_WAIT_TIME));
            assertEquals(holderA, e.getParam(ARG_HOLDER_ID), "holder of the blocking lock");
            assertEquals(holderB, e.getParam(ARG_REQUESTER_HOLDER_ID), "holder of the waiting command");
            assertEquals(ResourceLockMigrationLock.LOCK_REASON, e.getParam(ARG_LOCK_REASON));
            assertNotNull(e.getParam(ARG_EXPIRE_AT));
            assertEquals("ns", e.getParam(ARG_EXPIRE_AT_UNIT));
            assertEquals("monotonic", e.getParam(ARG_EXPIRE_AT_CLOCK));
            assertEquals(0L, e.getParam(ARG_LOCK_VERSION));
        } finally {
            first.release();
        }
    }

    @Test
    void testLockStateReadFailureKeepsTimeout() {
        FailingStateLockManager manager = new FailingStateLockManager();

        NopException e = assertThrows(NopException.class,
                () -> new ResourceLockMigrationLock(manager, 10, 5_000, "db-migration:333#cccccccc")
                        .acquire("default"));

        assertEquals(ERR_DB_MIGRATION_LOCK_TIMEOUT.getErrorCode(), e.getErrorCode(),
                "a state read failure must never replace the timeout");
        assertEquals(1, e.getSuppressed().length);
        assertEquals("state store unavailable", e.getSuppressed()[0].getMessage());
        assertEquals("db-migration/default", e.getParam(ARG_LOCK_NAME));
        assertNull(e.getParam(ARG_HOLDER_ID), "the holder is unknown when the state can not be read");
    }

    /**
     * Lock manager whose acquisition always fails and whose state store is broken.
     */
    static final class FailingStateLockManager
            implements IResourceLockManager, IResourceLockManagerImplementor {

        @Override
        public long getDefaultWaitTime() {
            return 0;
        }

        @Override
        public long getDefaultLeaseTime() {
            return 0;
        }

        @Override
        public IResourceLock getLock(@Nonnull String resourceId, String holderId) {
            return new ResourceLock(this, resourceId, holderId, 0, 0);
        }

        @Override
        public IResourceLockState getLockState(@Nonnull String resourceId) {
            throw new IllegalStateException("state store unavailable");
        }

        @Override
        public boolean forceUnlock(String resourceId) {
            return false;
        }

        @Override
        public IResourceLockState tryLockWithLease(String resourceId, String lockerId,
                                                  long waitTime, long leaseTime, String lockReason) {
            return null;
        }

        @Override
        public boolean tryResetLease(IResourceLockState lock, long leaseTime) {
            return false;
        }

        @Override
        public boolean isHoldingLock(IResourceLockState lock) {
            return false;
        }

        @Override
        public void releaseLock(IResourceLockState lock) {
        }
    }
}
