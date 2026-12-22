/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.concurrent.lock.IResourceLockManager;
import io.nop.dao.jdbc.IJdbcTemplate;

import java.util.UUID;

import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_LOCK_PROVIDER;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_FAILED;

/**
 * Creates the command-level lock of one command from an already-resolved
 * {@link MigrationLockConfig} (D17). {@code migrate}, {@code rollback} and
 * {@code upgrade-ledger} all obtain their lock here, so a command can not bypass the
 * carrier selection.
 *
 * <p>The factory holds the resources each carrier needs: the platform
 * {@link IResourceLockManager} for the main path and the {@link IJdbcTemplate} of the
 * target querySpace for the guard-table fallback.</p>
 */
public final class MigrationLockFactory implements IMigrationLockFactory {

    /** {@code NopSysLock.holderId} column precision; a longer holder is truncated by the DB. */
    public static final int MAX_HOLDER_LENGTH = 100;

    private static final String HOLDER_PREFIX = "db-migration:";

    private final MigrationLockConfig config;
    private final IResourceLockManager lockManager;
    private final IJdbcTemplate jdbcTemplate;

    public MigrationLockFactory(MigrationLockConfig config, IResourceLockManager lockManager,
                                IJdbcTemplate jdbcTemplate) {
        if (config == null) {
            throw lockUnavailable(MigrationLockProvider.AUTO,
                    "the lock configuration must be resolved before creating the factory");
        }
        this.config = config;
        this.lockManager = lockManager;
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Factory for the guard-table fallback of a programmatic entry that has no lock
     * manager: {@code auto} resolves to {@code guard-table}.
     */
    public static MigrationLockFactory forGuardTable(IJdbcTemplate jdbcTemplate) {
        return new MigrationLockFactory(MigrationLockConfig.forGuardTable(), null, jdbcTemplate);
    }

    public MigrationLockConfig getConfig() {
        return config;
    }

    public IResourceLockManager getLockManager() {
        return lockManager;
    }

    /**
     * The stage-boundary ownership check of a command running under a lock of this
     * factory: a callback that throws {@code LOCK_LOST} when the command lease is no
     * longer held (D6). Multi-stage commands (upgrade-ledger) pass it into their stage
     * loop so a lost lease aborts before the next write instead of only at command end.
     */
    public Runnable boundaryCheck() {
        return MigrationLockSession::checkBoundary;
    }

    /**
     * Creates the lock for one command. The provider was resolved once, so this method
     * never selects or switches the carrier.
     */
    public IMigrationLock newCommandLock() {
        MigrationLockProvider provider = config.getProvider();
        if (provider == MigrationLockProvider.RESOURCE_LOCK) {
            if (lockManager == null) {
                throw lockUnavailable(provider, "no IResourceLockManager is available");
            }
            return new ResourceLockMigrationLock(lockManager, config.getWaitTimeMillis(),
                    config.getLeaseTimeMillis());
        }
        if (provider == MigrationLockProvider.GUARD_TABLE) {
            if (jdbcTemplate == null) {
                throw lockUnavailable(provider, "no IJdbcTemplate is available for the guard table");
            }
            return new GuardTableMigrationLock(jdbcTemplate, config.getWaitTimeMillis(),
                    config.getLeaseTimeMillis());
        }
        throw lockUnavailable(provider, "the lock provider is not resolved; auto must be resolved before use");
    }

    private static NopException lockUnavailable(MigrationLockProvider provider, String detail) {
        return new NopException(ERR_DB_MIGRATION_LOCK_FAILED)
                .param(ARG_LOCK_PROVIDER, provider == null ? null : provider.configName())
                .param(ARG_DETAIL, detail);
    }

    /**
     * A process-instance holder identity: {@code db-migration:<pid>#<uuid8>}, at most
     * {@value #MAX_HOLDER_LENGTH} characters. The host/app name stays in the logs, not in
     * the holder (the column is limited and the value must stay unique).
     */
    public static String newHolderId() {
        String uuid = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        String holder = HOLDER_PREFIX + ProcessHandle.current().pid() + "#" + uuid;
        if (holder.length() > MAX_HOLDER_LENGTH) {
            throw new NopException(ERR_DB_MIGRATION_LOCK_FAILED)
                    .param(ARG_LOCK_PROVIDER, "n/a")
                    .param(ARG_DETAIL, "holder id exceeds " + MAX_HOLDER_LENGTH + " characters: " + holder);
        }
        return holder;
    }
}
