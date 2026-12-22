/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.util.DateHelper;

import java.time.Duration;

import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_LOCK_CONFIG_KEY;
import static io.nop.db.migration.DbMigrationErrors.ARG_LOCK_CONFIG_VALUE;
import static io.nop.db.migration.DbMigrationErrors.ARG_LOCK_PROVIDER;
import static io.nop.db.migration.DbMigrationErrors.ARG_LEASE_TIME;
import static io.nop.db.migration.DbMigrationErrors.ARG_WAIT_TIME;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_FAILED;

/**
 * Immutable, already-resolved lock configuration of one engine instance: the selected
 * carrier plus the wait/lease timings (D13/D17).
 *
 * <p>{@link #resolve} is the only place that turns the {@code auto} configuration value into
 * a concrete carrier. Once resolved, the carrier is frozen: {@link #withTimings} can only
 * change the wait/lease durations, never the provider.</p>
 */
public final class MigrationLockConfig {

    public static final String CONFIG_LOCK_PROVIDER = "nop.db.migration.lock-provider";
    public static final String CONFIG_LOCK_WAIT_TIMEOUT = "nop.db.migration.lock-wait-timeout";
    public static final String CONFIG_LOCK_LEASE_TIME = "nop.db.migration.lock-lease-time";

    /** Default wait for acquiring the lock; it does not limit the command duration. */
    public static final long DEFAULT_WAIT_TIME_MILLIS = 30_000L;
    /** Default lease; the renewal period is one third of it (D6/D13). */
    public static final long DEFAULT_LEASE_TIME_MILLIS = 60_000L;

    private final MigrationLockProvider provider;
    private final long waitTimeMillis;
    private final long leaseTimeMillis;

    private MigrationLockConfig(MigrationLockProvider provider, long waitTimeMillis, long leaseTimeMillis) {
        this.provider = provider;
        this.waitTimeMillis = waitTimeMillis;
        this.leaseTimeMillis = leaseTimeMillis;
    }

    public MigrationLockProvider getProvider() {
        return provider;
    }

    public long getWaitTimeMillis() {
        return waitTimeMillis;
    }

    public long getLeaseTimeMillis() {
        return leaseTimeMillis;
    }

    /**
     * The renewal period of the lease: one third of it (D6/D13). The lease is validated to be at
     * least 3ms, so this is always at least 1ms.
     */
    public long getRenewalPeriodMillis() {
        return Math.max(1L, leaseTimeMillis / 3);
    }

    /**
     * Resolves the configured provider with the default timings.
     */
    public static MigrationLockConfig resolve(MigrationLockProvider configured, boolean lockManagerAvailable) {
        return resolve(configured, lockManagerAvailable,
                DEFAULT_WAIT_TIME_MILLIS, DEFAULT_LEASE_TIME_MILLIS);
    }

    /**
     * Resolves the configured provider exactly once.
     *
     * @param configured           the configured value ({@code null} means {@link MigrationLockProvider#AUTO})
     * @param lockManagerAvailable whether an {@code IResourceLockManager} is available to this engine
     * @throws NopException {@code LOCK_FAILED} when {@code resource-lock} is requested without a manager
     *                      or when the timings are outside their legal range
     */
    public static MigrationLockConfig resolve(MigrationLockProvider configured, boolean lockManagerAvailable,
                                              long waitTimeMillis, long leaseTimeMillis) {
        MigrationLockProvider provider = configured == null ? MigrationLockProvider.AUTO : configured;
        if (provider == MigrationLockProvider.AUTO) {
            provider = lockManagerAvailable
                    ? MigrationLockProvider.RESOURCE_LOCK : MigrationLockProvider.GUARD_TABLE;
        }
        if (provider == MigrationLockProvider.RESOURCE_LOCK && !lockManagerAvailable) {
            throw new NopException(ERR_DB_MIGRATION_LOCK_FAILED)
                    .param(ARG_LOCK_PROVIDER, provider.configName())
                    .param(ARG_DETAIL, "lock provider resource-lock requires an IResourceLockManager, "
                            + "but none is available; configure a lock manager bean or select guard-table");
        }
        validateTimings(waitTimeMillis, leaseTimeMillis);
        return new MigrationLockConfig(provider, waitTimeMillis, leaseTimeMillis);
    }

    /**
     * The configuration used when no engine-level selection is available: the guard-table
     * fallback (no lock manager is assumed).
     */
    public static MigrationLockConfig forGuardTable() {
        return resolve(MigrationLockProvider.GUARD_TABLE, false);
    }

    /**
     * Overrides the wait/lease timings of a command without touching the resolved carrier.
     * {@code null} keeps the current value.
     */
    public MigrationLockConfig withTimings(Long waitTimeMillis, Long leaseTimeMillis) {
        long wait = waitTimeMillis == null ? this.waitTimeMillis : waitTimeMillis;
        long lease = leaseTimeMillis == null ? this.leaseTimeMillis : leaseTimeMillis;
        if (wait == this.waitTimeMillis && lease == this.leaseTimeMillis) {
            return this;
        }
        validateTimings(wait, lease);
        return new MigrationLockConfig(provider, wait, lease);
    }

    /**
     * Parses a platform duration value ({@code 500ms}, {@code 30s}, {@code 2m}, {@code PT30S}, or a
     * plain millisecond number) into milliseconds. Invalid values are a typed failure.
     */
    public static long parseMillis(String value, String configKey) {
        try {
            Duration duration = DateHelper.parseDuration(value);
            if (duration == null) {
                throw new IllegalArgumentException("empty duration");
            }
            return duration.toMillis();
        } catch (Exception e) {
            throw new NopException(ERR_DB_MIGRATION_LOCK_FAILED, e)
                    .param(ARG_LOCK_PROVIDER, "n/a")
                    .param(ARG_LOCK_CONFIG_KEY, configKey)
                    .param(ARG_LOCK_CONFIG_VALUE, value)
                    .param(ARG_DETAIL, "invalid duration value; use the platform duration syntax "
                            + "(for example 500ms, 30s, 2m)");
        }
    }

    private static void validateTimings(long waitTimeMillis, long leaseTimeMillis) {
        if (waitTimeMillis < 0) {
            throw invalidTimings(waitTimeMillis, leaseTimeMillis, "wait time must be >= 0");
        }
        if (leaseTimeMillis <= 0) {
            throw invalidTimings(waitTimeMillis, leaseTimeMillis, "lease time must be > 0");
        }
        if (leaseTimeMillis / 3 < 1) {
            throw invalidTimings(waitTimeMillis, leaseTimeMillis,
                    "lease time must be at least 3ms so the renewal period (lease/3) is >= 1ms");
        }
    }

    private static NopException invalidTimings(long waitTimeMillis, long leaseTimeMillis, String detail) {
        return new NopException(ERR_DB_MIGRATION_LOCK_FAILED)
                .param(ARG_LOCK_PROVIDER, "n/a")
                .param(ARG_WAIT_TIME, waitTimeMillis)
                .param(ARG_LEASE_TIME, leaseTimeMillis)
                .param(ARG_DETAIL, detail);
    }

    @Override
    public String toString() {
        return "MigrationLockConfig[provider=" + provider.configName()
                + ",waitTimeMillis=" + waitTimeMillis + ",leaseTimeMillis=" + leaseTimeMillis + "]";
    }
}
