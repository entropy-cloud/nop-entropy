/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.concurrent.lock.impl.LocalResourceLockManager;
import org.junit.jupiter.api.Test;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_TIMEOUT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Main path over {@link LocalResourceLockManager}: acquire / renew / release semantics of the
 * lease handle (D2/D6). Automatic renewal scheduling belongs to the renewal phase.
 */
class TestMigrationLockMainPath {

    @Test
    void testAcquireRenewReleaseAndReacquire() {
        LocalResourceLockManager manager = new LocalResourceLockManager();
        ResourceLockMigrationLock first = new ResourceLockMigrationLock(manager, 200, 5_000);
        ResourceLockMigrationLock second = new ResourceLockMigrationLock(manager, 50, 5_000);

        IMigrationLockHandle handle = first.acquire("default");
        assertEquals("db-migration/default", handle.getResourceId());
        assertTrue(handle.isHeld());
        assertTrue(handle.getHolderId().startsWith("db-migration:"), handle.getHolderId());
        assertTrue(handle.getHolderId().contains("#"), handle.getHolderId());
        assertTrue(handle.getHolderId().length() <= MigrationLockFactory.MAX_HOLDER_LENGTH,
                handle.getHolderId());

        // direct renewal succeeds while the lease is held
        assertTrue(handle.renew());

        NopException timeout = assertThrows(NopException.class, () -> second.acquire("default"));
        assertEquals(ERR_DB_MIGRATION_LOCK_TIMEOUT.getErrorCode(), timeout.getErrorCode());

        handle.release();
        assertFalse(handle.isHeld());
        assertFalse(handle.renew(), "a released handle can not be renewed");
        handle.release(); // idempotent

        IMigrationLockHandle reacquired = second.acquire("default");
        assertTrue(reacquired.isHeld());
        reacquired.release();
    }

    @Test
    void testRenewAfterLeaseExpiredReportsLost() throws Exception {
        LocalResourceLockManager manager = new LocalResourceLockManager();
        ResourceLockMigrationLock lock = new ResourceLockMigrationLock(manager, 200, 50);

        IMigrationLockHandle handle = lock.acquire("default");
        Thread.sleep(500);
        assertFalse(handle.renew(), "an expired lease must report lost, not silently succeed");
        handle.release();
    }

    @Test
    void testHolderIsShortAndInstanceSpecific() {
        String first = MigrationLockFactory.newHolderId();
        String second = MigrationLockFactory.newHolderId();

        assertTrue(first.startsWith("db-migration:"), first);
        assertTrue(first.length() <= MigrationLockFactory.MAX_HOLDER_LENGTH, first);
        assertTrue(first.contains("#"), first);
        String suffix = first.substring(first.indexOf('#') + 1);
        assertEquals(8, suffix.length(), first);
        assertTrue(suffix.matches("[0-9a-f]{8}"), first);
        assertFalse(first.equals(second), "each lock instance gets a distinct holder");
    }
}
