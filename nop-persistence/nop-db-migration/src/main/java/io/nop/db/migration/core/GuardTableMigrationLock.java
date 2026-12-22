/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.dao.jdbc.IJdbcTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Guard-table carrier of the command lock (D3/D5/D17): the fallback for processes that can
 * not complete platform initialization and therefore have no {@code IResourceLockManager}.
 *
 * <p>It is a thin adapter over {@link GuardTableLockGuard}: the guard owns the lease row
 * (conditional insert / expired takeover / owner + version renewal and release) and this
 * class exposes it as the command-level {@link IMigrationLock}. Every handle obtained here
 * is registered in one {@link MigrationLeaseRegistry} so the renewal phase can renew all
 * leases of the command.</p>
 */
public final class GuardTableMigrationLock implements IMigrationLock {

    private static final Logger LOG = LoggerFactory.getLogger(GuardTableMigrationLock.class);

    /** Lock reason recorded in the guard row (visible to the next waiter). */
    public static final String LOCK_REASON = "db-migration";

    private final IJdbcTemplate jdbcTemplate;
    private final long waitTimeMillis;
    private final long leaseTimeMillis;
    private final MigrationLeaseRegistry leaseRegistry = new MigrationLeaseRegistry();

    public GuardTableMigrationLock(IJdbcTemplate jdbcTemplate, long waitTimeMillis, long leaseTimeMillis) {
        this.jdbcTemplate = jdbcTemplate;
        this.waitTimeMillis = waitTimeMillis;
        this.leaseTimeMillis = leaseTimeMillis;
    }

    /**
     * The renewal set of this command; the renewal phase consumes it.
     */
    @Override
    public MigrationLeaseRegistry getLeaseRegistry() {
        return leaseRegistry;
    }

    @Override
    public long getLeaseTimeMillis() {
        return leaseTimeMillis;
    }

    @Override
    public MigrationLockProvider getProvider() {
        return MigrationLockProvider.GUARD_TABLE;
    }

    @Override
    public IMigrationLockHandle acquire(String querySpace) {
        GuardTableLockGuard guard = new GuardTableLockGuard(jdbcTemplate, querySpace,
                waitTimeMillis, leaseTimeMillis, GuardTableLockGuard.DEFAULT_RETRY_INTERVAL_MILLIS,
                leaseRegistry);
        IMigrationLockHandle handle = guard.acquireLease(IMigrationLock.resourceId(querySpace), LOCK_REASON);
        LOG.info("nop.db.migration.guard-table-lock-acquired: querySpace={}, provider={}, resource={}, holderId={}",
                querySpace, getProvider().configName(), handle.getResourceId(), handle.getHolderId());
        return handle;
    }
}
