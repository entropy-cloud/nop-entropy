/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import java.util.function.Supplier;

/**
 * Internal mutual-exclusion primitive of the migration engine: it serializes the ledger DDL
 * segment of {@link MigrationHistoryManager#ensureHistoryTableExists} and the per-version
 * write segment of {@link MigrationHistoryManager#recordMigration} across processes.
 *
 * <p>The only production implementation is the lease-backed guard table
 * ({@link GuardTableLockGuard}), which renders its SQL from the module-owned xlib templates
 * for the target dialect. There is no advisory-lock implementation and no dialect-name
 * branch any more; the resource names belong to the command-lock namespace
 * ({@code db-migration/<querySpace>:ledger-ddl}, {@code db-migration/<querySpace>:record/<version>}).</p>
 */
public interface IMigrationLockGuard {

    /**
     * Acquires the mutex (waits until the configured timeout; a timeout or failure is a typed
     * exception, never a silent continue).
     */
    void acquire(String lockName);

    /**
     * Releases the mutex (finally semantics; only the owner row is released). A lost lease is
     * reported by the implementation, a failing release never masks the section result.
     */
    void release(String lockName);

    /**
     * Mutual-exclusion envelope: acquire, run, release. A release failure is suppressed onto
     * the section failure; after a successful section a lost lease is propagated.
     */
    default <T> T withLock(String lockName, Supplier<T> section) {
        acquire(lockName);
        try {
            T result = section.get();
            release(lockName);
            return result;
        } catch (RuntimeException | Error e) {
            try {
                release(lockName);
            } catch (RuntimeException | Error releaseError) {
                e.addSuppressed(releaseError);
            }
            throw e;
        }
    }

    /**
     * Runnable form of {@link #withLock(String, Supplier)}.
     */
    default void withLock(String lockName, Runnable section) {
        withLock(lockName, () -> {
            section.run();
            return null;
        });
    }
}
