/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;

import java.util.Locale;

import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_LOCK_CONFIG_VALUE;
import static io.nop.db.migration.DbMigrationErrors.ARG_LOCK_PROVIDER;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_FAILED;

/**
 * Carrier of the command-level migration lock, selected once per engine from
 * {@code nop.db.migration.lock-provider} (D17).
 *
 * <p>{@link #AUTO} is a <em>configuration</em> value only: it is resolved at engine
 * initialization to exactly one of {@link #RESOURCE_LOCK} or {@link #GUARD_TABLE} and
 * never re-resolved. A runtime failure of the selected carrier is a typed failure; it
 * never switches the carrier (two carriers on one database do not exclude each other).</p>
 */
public enum MigrationLockProvider {
    /**
     * Configuration value: use the platform lock manager when one is available, otherwise
     * the guard-table fallback.
     */
    AUTO,

    /**
     * Main path: the platform {@code IResourceLockManager} (default bean
     * {@code nopSysDaoResourceLockManager}).
     */
    RESOURCE_LOCK,

    /**
     * Fallback: a guard table in the migration target querySpace, for processes that can
     * not complete platform initialization.
     */
    GUARD_TABLE;

    /**
     * The configuration spelling of this provider ({@code auto} / {@code resource-lock} /
     * {@code guard-table}).
     */
    public String configName() {
        return name().toLowerCase(Locale.ROOT).replace('_', '-');
    }

    /**
     * Whether this is a concrete carrier (the selection result) rather than the
     * {@link #AUTO} configuration value.
     */
    public boolean isResolved() {
        return this != AUTO;
    }

    /**
     * Parses the configuration value. A blank value is {@link #AUTO}; unknown values are a
     * typed failure (never a silent fallback to auto).
     */
    public static MigrationLockProvider parse(String value) {
        if (value == null || value.trim().isEmpty()) {
            return AUTO;
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        switch (normalized) {
            case "auto":
                return AUTO;
            case "resource-lock":
                return RESOURCE_LOCK;
            case "guard-table":
                return GUARD_TABLE;
            default:
                throw new NopException(ERR_DB_MIGRATION_LOCK_FAILED)
                        .param(ARG_LOCK_PROVIDER, value)
                        .param(ARG_LOCK_CONFIG_VALUE, value)
                        .param(ARG_DETAIL, "unknown lock provider; expected auto, resource-lock or guard-table");
        }
    }
}
