/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_LOST;

/**
 * The command-scoped lock session (D6): it ties the acquired command handle, the renewal set
 * shared with the inner guards, and the renewal thread together, and makes them reachable
 * from the engine's change boundaries.
 *
 * <p>It is bound to the executing thread for the duration of {@link IMigrationLock#withLock}
 * and removed in a {@code finally}. The engine calls {@link #checkBoundary()} before every
 * change and before the final ledger write; a direct low-level call outside a command lock has
 * no session and therefore nothing to check.</p>
 */
final class MigrationLockSession {

    private static final ThreadLocal<MigrationLockSession> CURRENT = new ThreadLocal<>();

    private final IMigrationLockHandle commandHandle;
    private final MigrationLeaseRegistry leaseRegistry;
    private final MigrationLeaseRenewer renewer;

    private MigrationLockSession(IMigrationLockHandle commandHandle,
                                 MigrationLeaseRegistry leaseRegistry,
                                 MigrationLeaseRenewer renewer) {
        this.commandHandle = commandHandle;
        this.leaseRegistry = leaseRegistry;
        this.renewer = renewer;
    }

    static MigrationLockSession open(IMigrationLockHandle commandHandle,
                                     MigrationLeaseRegistry leaseRegistry,
                                     MigrationLeaseRenewer renewer) {
        MigrationLockSession session = new MigrationLockSession(commandHandle, leaseRegistry, renewer);
        CURRENT.set(session);
        return session;
    }

    static void close(MigrationLockSession session) {
        if (CURRENT.get() == session) {
            CURRENT.remove();
        }
    }

    /**
     * The renewal set of the running command, or {@code null} outside a command lock. The
     * history manager uses it so its inner guards join the same renewal set (D6).
     */
    static MigrationLeaseRegistry currentRegistry() {
        MigrationLockSession session = CURRENT.get();
        return session == null ? null : session.leaseRegistry;
    }

    static MigrationLeaseRenewer currentRenewer() {
        MigrationLockSession session = CURRENT.get();
        return session == null ? null : session.renewer;
    }

    /**
     * Change/statement boundary check: throws {@code LOCK_LOST} when the command lease is no
     * longer held. Outside a command lock there is no session and nothing to check.
     */
    static void checkBoundary() {
        MigrationLockSession session = CURRENT.get();
        if (session != null) {
            session.renewer.checkHeld();
        }
    }

    IMigrationLockHandle getCommandHandle() {
        return commandHandle;
    }

    MigrationLeaseRegistry getLeaseRegistry() {
        return leaseRegistry;
    }

    MigrationLeaseRenewer getRenewer() {
        return renewer;
    }

    /**
     * Whether the error (or any of its causes) is the typed {@code LOCK_LOST}. Such an error is
     * blocking: {@code failFast} / {@code failOnError} never turn it into a skip.
     */
    static boolean isLockLost(Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof NopException
                    && ERR_DB_MIGRATION_LOCK_LOST.getErrorCode()
                    .equals(((NopException) current).getErrorCode())) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }
}
