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
 * Command-level migration lock: the cross-process mutex held for the whole duration of a
 * writing command ({@code migrate} / {@code rollback} / {@code upgrade-ledger}, D8/D10).
 *
 * <p>The resource is per querySpace, {@code db-migration/<querySpace>} (D1). One lock
 * instance serves one command; {@link #withLock} acquires, renews the lease while the command
 * runs, and always releases.</p>
 */
public interface IMigrationLock {

    /**
     * The carrier this lock was created for (never {@link MigrationLockProvider#AUTO}).
     */
    MigrationLockProvider getProvider();

    /**
     * The renewal set of this command (D6): the outer command lock and every inner guard
     * acquired while it runs register their leases here, so one renewal thread renews the
     * whole set.
     */
    MigrationLeaseRegistry getLeaseRegistry();

    /**
     * The lease of this command in milliseconds; the renewal period is one third of it.
     */
    long getLeaseTimeMillis();

    /**
     * Upper bound of the join on the renewal thread when the command ends. A thread stuck in
     * a database call is abandoned (and logged) instead of blocking the command forever.
     */
    default long getRenewalJoinTimeoutMillis() {
        return MigrationLeaseRenewer.DEFAULT_JOIN_TIMEOUT_MILLIS;
    }

    /**
     * The renewal period: one third of the lease (D6/D13).
     */
    default long getRenewalPeriodMillis() {
        return Math.max(1L, getLeaseTimeMillis() / 3);
    }

    /**
     * Acquires the lock of one querySpace, waiting at most the configured wait time.
     *
     * @throws io.nop.api.core.exceptions.NopException {@code LOCK_TIMEOUT} when the wait expires,
     *         {@code LOCK_FAILED} for any other lock failure
     */
    IMigrationLockHandle acquire(String querySpace);

    /**
     * Mutual-exclusion envelope: acquire, start the lease renewer, run, stop the renewer,
     * release (D6).
     *
     * <p>A lost lease is never hidden: after a successful task it is reported as
     * {@code LOCK_LOST} instead of success; after a failed task it is suppressed onto the task
     * failure. The wait timeout only bounds the acquisition, never the command duration.</p>
     */
    default <T> T withLock(String querySpace, Supplier<T> task) {
        IMigrationLockHandle handle = acquire(querySpace);
        MigrationLeaseRegistry registry = getLeaseRegistry();
        MigrationLeaseRenewer renewer = new MigrationLeaseRenewer(registry,
                getRenewalPeriodMillis(), getRenewalJoinTimeoutMillis());
        MigrationLockSession session = MigrationLockSession.open(handle, registry, renewer);
        boolean renewerStopped = false;
        try {
            renewer.start();
            T result = task.get();
            // last boundary: a lease lost during the task must not be reported as success
            renewer.checkHeld();
            renewerStopped = renewer.stop();
            handle.release();
            return result;
        } catch (RuntimeException | Error e) {
            if (!renewerStopped) {
                renewer.stop();
            }
            try {
                handle.release();
            } catch (RuntimeException | Error releaseError) {
                e.addSuppressed(releaseError);
            }
            MigrationLeaseRenewer.LostLease lost = renewer.getLost();
            if (lost != null && !MigrationLockSession.isLockLost(e)) {
                e.addSuppressed(lost.toError());
            }
            throw e;
        } finally {
            MigrationLockSession.close(session);
        }
    }

    /**
     * Runnable form of {@link #withLock(String, Supplier)}.
     */
    default void withLock(String querySpace, Runnable task) {
        withLock(querySpace, () -> {
            task.run();
            return null;
        });
    }

    /**
     * The resource name of one querySpace: {@code db-migration/<querySpace>}.
     */
    static String resourceId(String querySpace) {
        String qs = querySpace == null || querySpace.trim().isEmpty() ? "default" : querySpace;
        return "db-migration/" + qs;
    }

    /**
     * The querySpace of a command-lock resource name, or {@code null} when the name is not in
     * the {@code db-migration/<querySpace>[:suffix]} namespace.
     */
    static String querySpaceOf(String resourceId) {
        if (resourceId == null || !resourceId.startsWith("db-migration/")) {
            return null;
        }
        String rest = resourceId.substring("db-migration/".length());
        int colon = rest.indexOf(':');
        return colon >= 0 ? rest.substring(0, colon) : rest;
    }
}
