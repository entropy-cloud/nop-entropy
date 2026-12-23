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
import io.nop.commons.concurrent.lock.impl.LocalResourceLockManager;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.MigrationParseMode;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.RollbackDefinition;
import io.nop.db.migration.model.SqlChange;
import jakarta.annotation.Nonnull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static io.nop.db.migration.DbMigrationErrors.ARG_LATEST_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ARG_STATE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ROLLBACK_VERSION_AMBIGUOUS;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ROLLBACK_VERSION_NOT_APPLIED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ROLLBACK_VERSION_NOT_LATEST;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Version-addressed rollback (Phase 3, D3/M2/M8): only the latest applied version is
 * accepted, the latest check + model resolution + rollback share one command-lock critical
 * section, and the three negative cases are typed rejections that write nothing.
 */
class TestRollbackByVersion extends AbstractMigrationTestCase {

    private static final String QS = "default";

    private MigrationEngine engine;
    private MigrationLedgerStore store;

    @BeforeEach
    @Override
    protected void setUp() throws Exception {
        super.setUp();
        engine = new MigrationEngine();
        store = new MigrationLedgerStore(jdbcTemplate, QS);
    }

    // ------------------------------------------------------------------
    // negatives: duplicate, unapplied, not latest
    // ------------------------------------------------------------------

    @Test
    void testUnappliedVersionIsRejected() {
        engine.migrate(context(List.of(migration("1.0.0", "rb_unapplied_t"))));

        NopException error = assertThrows(NopException.class,
                () -> engine.rollback("9.9.9", context(List.of(migration("1.0.0", "rb_unapplied_t")))));

        assertEquals(ERR_DB_MIGRATION_ROLLBACK_VERSION_NOT_APPLIED.getErrorCode(), error.getErrorCode());
        assertEquals("none", error.getParam(ARG_STATE));
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());
        assertTrue(tableExists("rb_unapplied_t"), "a rejected rollback executes nothing");
    }

    @Test
    void testNonLatestAppliedVersionIsRejected() {
        List<DbMigrationModel> migrations = List.of(
                migration("1.0.0", "rb_old_t"), migration("2.0.0", "rb_new_t"));
        engine.migrate(context(migrations));

        NopException error = assertThrows(NopException.class,
                () -> engine.rollback("1.0.0", context(migrations)));

        assertEquals(ERR_DB_MIGRATION_ROLLBACK_VERSION_NOT_LATEST.getErrorCode(), error.getErrorCode());
        assertEquals("2.0.0", error.getParam(ARG_LATEST_VERSION));
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());
        assertTrue(tableExists("rb_old_t"), "the non-latest version is not rolled back");
    }

    @Test
    void testDuplicateVersionAcrossLocationsIsRejected() {
        // one applied 1.0.0, then resolve the merged scan of two locations that both
        // provide 1.0.0: the target is ambiguous
        engine.migrate(context(List.of(migration("1.0.0", "rb_dup_t"))));

        MigrationContext rollbackContext = context(List.of());
        rollbackContext.setMigrationPaths(List.of(
                "/nop/db-migration/it-migrations", "/nop/db-migration/migrations"));
        rollbackContext.setLocationModes(Map.of(
                "/nop/db-migration/migrations", MigrationParseMode.LEGACY));

        NopException error = assertThrows(NopException.class,
                () -> engine.rollback("1.0.0", rollbackContext));

        assertEquals(ERR_DB_MIGRATION_ROLLBACK_VERSION_AMBIGUOUS.getErrorCode(), error.getErrorCode());
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());
    }

    // ------------------------------------------------------------------
    // critical section: latest check + resolution + rollback under one lock
    // ------------------------------------------------------------------

    @Test
    void testLatestCheckResolutionAndRollbackShareOneLock() {
        List<DbMigrationModel> migrations = List.of(
                migration("1.0.0", "rb_cs_one_t"), migration("2.0.0", "rb_cs_two_t"));
        engine.migrate(context(migrations));

        List<String> events = Collections.synchronizedList(new ArrayList<>());
        ProbeEngine probe = new ProbeEngine(events);
        probe.probeLock = new OrderedProbeLock(events,
                () -> store.loadHistory("2.0.0").getState());

        MigrationResult result = probe.rollback("2.0.0", context(migrations));

        assertTrue(result.isSuccess());
        assertEquals(List.of("lock-acquire", "latest-check", "resolve", "latest-check",
                "lock-release:ROLLED_BACK"), events,
                "the latest check, the model resolution and the rollback all happen between "
                        + "acquire and release");
        assertEquals(LedgerStates.ROLLED_BACK, store.loadHistory("2.0.0").getState());
    }

    @Test
    void testRogueApplyAfterResolutionIsRejectedByTheSecondCheck() {
        List<DbMigrationModel> migrations = List.of(
                migration("1.0.0", "rb_rogue_one_t"), migration("2.0.0", "rb_rogue_two_t"));
        engine.migrate(context(migrations));

        ProbeEngine probe = new ProbeEngine(Collections.synchronizedList(new ArrayList<>()));
        probe.probeLock = new OrderedProbeLock(probe.events, null);
        probe.afterResolve = () -> {
            // a writer that bypassed the command lock applies a newer version after the
            // first latest check and the resolution
            NopDbMigrationHistory row = store.loadHistory("2.0.0");
            row.setVersion("3.0.0");
            store.insertHistoryIfAbsent(row);
        };

        NopException error = assertThrows(NopException.class,
                () -> probe.rollback("2.0.0", context(migrations)));

        assertEquals(ERR_DB_MIGRATION_ROLLBACK_VERSION_NOT_LATEST.getErrorCode(), error.getErrorCode(),
                "the second check rejects the now non-latest version");
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("2.0.0").getState(),
                "the non-latest version is not rolled back");
        assertTrue(tableExists("rb_rogue_two_t"));
    }

    @Test
    void testConcurrentMigrateWaitsForTheRollbackCriticalSection() throws Exception {
        LocalResourceLockManager shared = new LocalResourceLockManager();
        MigrationEngine setup = new MigrationEngine();
        setup.setResourceLockManager(shared);
        List<DbMigrationModel> applied = List.of(
                migration("1.0.0", "rb_conc_one_t"), migration("2.0.0", "rb_conc_two_t"));
        setup.migrate(context(applied));

        ProbeEngine rollbackEngine = new ProbeEngine(Collections.synchronizedList(new ArrayList<>()));
        rollbackEngine.setResourceLockManager(shared);
        rollbackEngine.resolved = new CountDownLatch(1);
        rollbackEngine.resume = new CountDownLatch(1);

        CountDownLatch migrateAskedForLock = new CountDownLatch(1);
        MigrationEngine migrateEngine = new MigrationEngine();
        migrateEngine.setResourceLockManager(new SignalingLockManager(shared, migrateAskedForLock));

        FutureTask<MigrationResult> rollbackTask = new FutureTask<>(
                () -> rollbackEngine.rollback("2.0.0", context(applied)));
        FutureTask<MigrationResult> migrateTask = new FutureTask<>(
                () -> migrateEngine.migrate(context(List.of(migration("3.0.0", "rb_conc_three_t")))));

        new Thread(rollbackTask, "rollback-holder").start();
        assertTrue(rollbackEngine.resolved.await(10, TimeUnit.SECONDS),
                "the rollback reached the resolution while holding the lock");
        new Thread(migrateTask, "concurrent-migrate").start();
        assertTrue(migrateAskedForLock.await(10, TimeUnit.SECONDS),
                "the concurrent migrate asked for the same lock resource");
        assertFalse(migrateTask.isDone(),
                "the concurrent migrate must be blocked while the rollback critical section runs");

        rollbackEngine.resume.countDown();

        assertTrue(rollbackTask.get(30, TimeUnit.SECONDS).isSuccess());
        assertTrue(migrateTask.get(30, TimeUnit.SECONDS).isSuccess());
        assertEquals(LedgerStates.ROLLED_BACK, store.loadHistory("2.0.0").getState());
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("3.0.0").getState());
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private MigrationContext context(List<DbMigrationModel> migrations) {
        MigrationContext context = new MigrationContext();
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace(QS);
        context.setInstalledBy("test-user");
        context.setMigrationPaths(new ArrayList<>());
        context.setMigrations(new ArrayList<>(migrations));
        // the fixtures use <sql> forward changes with explicit <sql> rollback entries:
        // a handler-level IMPOSSIBLE inverse needs the explicit destructive permission
        context.setAllowDestructiveRollback(true);
        return context;
    }

    private DbMigrationModel migration(String version, String tableName) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("rollback by version " + version);
        migration.setChangeset(List.of(sqlChange("c-" + version,
                "CREATE TABLE " + tableName + " (id INT)")));
        RollbackDefinition rollback = new RollbackDefinition();
        rollback.setChanges(List.of(sqlChange("r-" + version, "DROP TABLE " + tableName)));
        migration.setRollback(rollback);
        return migration;
    }

    private static SqlChange sqlChange(String id, String body) {
        SqlChange change = new SqlChange();
        change.setId(id);
        change.setType("sql");
        change.setReason("phase 3 rollback probe");
        change.setBody(body);
        return change;
    }

    /** Engine whose latest check / resolution are observable and can pause or inject work. */
    static final class ProbeEngine extends MigrationEngine {
        final List<String> events;
        IMigrationLock probeLock;
        Runnable afterResolve;
        CountDownLatch resolved;
        CountDownLatch resume;

        ProbeEngine(List<String> events) {
            this.events = events;
        }

        @Override
        protected String latestAppliedVersion(MigrationLedgerStore store) {
            events.add("latest-check");
            return super.latestAppliedVersion(store);
        }

        @Override
        List<DbMigrationModel> resolveMigrations(MigrationContext context) {
            events.add("resolve");
            List<DbMigrationModel> migrations = super.resolveMigrations(context);
            if (resolved != null) {
                resolved.countDown();
                await(resume);
            }
            if (afterResolve != null) {
                afterResolve.run();
            }
            return migrations;
        }

        @Override
        protected IMigrationLock newCommandLock(MigrationContext context) {
            return probeLock == null ? super.newCommandLock(context) : probeLock;
        }

        private static void await(CountDownLatch latch) {
            try {
                if (!latch.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("timed out waiting for the test latch");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while waiting for the test latch", e);
            }
        }
    }

    /** Lock that records acquire / release in the shared event list. */
    static final class OrderedProbeLock implements IMigrationLock {
        private final List<String> events;
        private final Supplier<Object> releaseProbe;
        private final MigrationLeaseRegistry leaseRegistry = new MigrationLeaseRegistry();
        private volatile boolean held;

        OrderedProbeLock(List<String> events, Supplier<Object> releaseProbe) {
            this.events = events;
            this.releaseProbe = releaseProbe;
        }

        @Override
        public MigrationLockProvider getProvider() {
            return MigrationLockProvider.RESOURCE_LOCK;
        }

        @Override
        public MigrationLeaseRegistry getLeaseRegistry() {
            return leaseRegistry;
        }

        @Override
        public long getLeaseTimeMillis() {
            return MigrationLockConfig.DEFAULT_LEASE_TIME_MILLIS;
        }

        @Override
        public IMigrationLockHandle acquire(String querySpace) {
            events.add("lock-acquire");
            held = true;
            IMigrationLockHandle handle = new IMigrationLockHandle() {
                @Override
                public String getResourceId() {
                    return IMigrationLock.resourceId(querySpace);
                }

                @Override
                public String getHolderId() {
                    return "probe-holder";
                }

                @Override
                public boolean isHeld() {
                    return held;
                }

                @Override
                public boolean isHoldingLock() {
                    return held;
                }

                @Override
                public boolean renew() {
                    return held;
                }

                @Override
                public void release() {
                    Object probe = releaseProbe == null ? null : releaseProbe.get();
                    events.add(probe == null ? "lock-release" : "lock-release:" + probe);
                    held = false;
                }
            };
            leaseRegistry.register(handle);
            return handle;
        }
    }

    /** Delegating lock manager that signals when a lock is requested. */
    static final class SignalingLockManager implements IResourceLockManager {
        private final IResourceLockManager delegate;
        private final CountDownLatch requested;

        SignalingLockManager(IResourceLockManager delegate, CountDownLatch requested) {
            this.delegate = delegate;
            this.requested = requested;
        }

        @Override
        public long getDefaultWaitTime() {
            return delegate.getDefaultWaitTime();
        }

        @Override
        public long getDefaultLeaseTime() {
            return delegate.getDefaultLeaseTime();
        }

        @Override
        public IResourceLock getLock(@Nonnull String resourceId, String holderId) {
            requested.countDown();
            return delegate.getLock(resourceId, holderId);
        }

        @Override
        public IResourceLockState getLockState(@Nonnull String resourceId) {
            return delegate.getLockState(resourceId);
        }

        @Override
        public boolean forceUnlock(String resourceId) {
            return delegate.forceUnlock(resourceId);
        }
    }
}
