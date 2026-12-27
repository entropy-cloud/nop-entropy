/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.db.migration.SqlEscapeHatchPolicy;
import com.zaxxer.hikari.HikariDataSource;
import io.nop.api.core.exceptions.NopException;
import io.nop.commons.concurrent.lock.IResourceLock;
import io.nop.commons.concurrent.lock.IResourceLockManager;
import io.nop.commons.concurrent.lock.IResourceLockState;
import io.nop.commons.concurrent.lock.impl.LocalResourceLockManager;
import io.nop.commons.util.StringHelper;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dao.jdbc.impl.JdbcFactory;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.executor.SqlExecutor;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationLedgerModel;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.SqlChange;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_LOST;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_TIMEOUT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Engine-level renewal semantics (D6/D7/D13/D14): a lost lease aborts at the next change
 * boundary regardless of {@code failFast}/{@code failOnError} and leaves no ledger write
 * behind; a command lasting longer than its lease still succeeds thanks to renewal while the
 * wait timeout keeps bounding only the acquisition; the inner guards share the command's
 * renewal set; and renewal works with a two-connection pool.
 */
class TestMigrationLockRenewal extends AbstractMigrationTestCase {

    @Test
    void testRenewalFailureAbortsBeforeNextChangeAndLedgerWrite() {
        FailingRenewLockManager manager = new FailingRenewLockManager();
        AtomicInteger firstRuns = new AtomicInteger();
        AtomicInteger secondRuns = new AtomicInteger();

        MigrationEngine engine = new MigrationEngine() {
            @Override
            protected IMigrationLock newCommandLock(MigrationContext context) {
                // The lease must exceed any setup pause so real-time expiry can never
                // preempt the injected failure under load; the failure itself is armed from
                // inside the first change (see armRenewalFailureAndAwaitLoss).
                return new ResourceLockMigrationLock(manager, 1000, 1500);
            }
        };
        engine.registerExecutor("sql", (change, context, dialect) -> {
            DbChangeModel model = (DbChangeModel) change;
            if ("create-renew-probe-1".equals(model.getId())) {
                firstRuns.incrementAndGet();
                // D7 in-flight window: arm the renewal failure while this change is still
                // executing and wait until the renewer thread has recorded the loss.
                armRenewalFailureAndAwaitLoss(manager);
            } else {
                secondRuns.incrementAndGet();
            }
            new SqlExecutor().execute(change, context, dialect);
        });

        DbMigrationModel migration = twoChangeMigration();
        migration.setFailOnError(false);
        MigrationContext context = newContext(List.of(migration));
        context.setFailFast(false);

        NopException error = assertThrows(NopException.class, () -> engine.migrate(context));

        assertEquals(ERR_DB_MIGRATION_LOCK_LOST.getErrorCode(), error.getErrorCode(),
                "a lost lease is LOCK_LOST, never a skipped migration");
        assertEquals(1, firstRuns.get(), "the change that was already in flight completes");
        assertEquals(0, secondRuns.get(), "no later change may run after the lease was lost");
        assertTrue(tableExists("renew_probe_1"), "the in-flight change completed (D7 assumption window)");
        assertFalse(tableExists("renew_probe_2"), "the next change never ran");
        assertEquals(LedgerStates.RUNNING, historyState("1.0.0"),
                "no ledger state may be written after the loss (the attempt stays RUNNING)");
        assertEquals(1, countChangeRows("1.0.0"),
                "the second change has no intent row; the first one was not marked SUCCEEDED");
    }

    @Test
    void testCommandDurationLongerThanLeaseSucceedsWhileWaitTimeoutStillBoundsAcquisition() {
        LocalResourceLockManager manager = new LocalResourceLockManager();
        AtomicInteger runs = new AtomicInteger();

        MigrationEngine engine = new MigrationEngine();
        engine.registerExecutor("sql", (change, context, dialect) -> {
            runs.incrementAndGet();
            sleep(1200);
            new SqlExecutor().execute(change, context, dialect);
        });

        MigrationContext longCommand = newContext(List.of(applyMigration(
                "1.0.0", "create-duration-probe", "CREATE TABLE duration_probe (id INT)")));
        longCommand.setLockManager(manager);
        longCommand.setLockWaitTimeoutMillis(500L);
        longCommand.setLockLeaseTimeMillis(600L); // renewal every 200ms

        engine.migrate(longCommand);
        assertEquals(1, runs.get());
        assertTrue(tableExists("duration_probe"),
                "a command lasting twice its lease must succeed through renewal");

        IResourceLock manual = manager.getLock("db-migration/default", "manual-holder");
        assertTrue(manual.tryLockWithLease(0, 5000));
        try {
            MigrationContext shortWait = newContext(List.of(applyMigration(
                    "2.0.0", "create-wait-probe", "CREATE TABLE wait_probe (id INT)")));
            shortWait.setLockManager(manager);
            shortWait.setLockWaitTimeoutMillis(100L);
            shortWait.setLockLeaseTimeMillis(5000L);

            long start = System.nanoTime();
            NopException error = assertThrows(NopException.class, () -> engine.migrate(shortWait));
            assertEquals(ERR_DB_MIGRATION_LOCK_TIMEOUT.getErrorCode(), error.getErrorCode());
            assertTrue(millisSince(start) < 5000,
                    "the wait timeout bounds only the acquisition, it does not wait for the lease");
            assertFalse(tableExists("wait_probe"));
        } finally {
            manual.unlock();
        }
    }

    /**
     * Phase 5 exit #3: the renewal failure is re-run through the complete command entry
     * (provider selection from the context, factory, platform lock adapter, renewal thread)
     * instead of the {@code newCommandLock} seam of the test above. The lost lease must abort
     * the command with {@code LOCK_LOST} even with {@code failFast=false} /
     * {@code failOnError=false}, and it must not leave a successful ledger write behind.
     */
    @Test
    void testRenewalFailureAbortsCommand() {
        FailingRenewLockManager manager = new FailingRenewLockManager();
        AtomicInteger runs = new AtomicInteger();

        MigrationEngine engine = new MigrationEngine();
        engine.registerExecutor("sql", (change, context, dialect) -> {
            if (runs.incrementAndGet() == 1) {
                // same deterministic in-flight loss injection as the test above
                armRenewalFailureAndAwaitLoss(manager);
            }
            new SqlExecutor().execute(change, context, dialect);
        });

        DbMigrationModel migration = twoChangeMigration();
        migration.setFailOnError(false);
        MigrationContext context = newContext(List.of(migration));
        context.setFailFast(false);
        context.setLockManager(manager);
        context.setLockProvider(MigrationLockProvider.RESOURCE_LOCK);
        context.setLockWaitTimeoutMillis(1000L);
        // The lease must exceed any setup pause so real-time expiry can never preempt the
        // injected failure under load; the failure itself is armed from inside the first
        // change (see armRenewalFailureAndAwaitLoss).
        context.setLockLeaseTimeMillis(1500L);

        NopException error = assertThrows(NopException.class, () -> engine.migrate(context));

        assertEquals(ERR_DB_MIGRATION_LOCK_LOST.getErrorCode(), error.getErrorCode(),
                "the command entry must report the lost lease as LOCK_LOST");
        assertEquals(1, runs.get(), "no change after the lost lease may run");
        assertEquals(LedgerStates.RUNNING, historyState("1.0.0"),
                "the ledger is never marked SUCCEEDED after the lease was lost");
        assertEquals(1, countChangeRows("1.0.0"),
                "the second change has no intent row; the first one was not marked SUCCEEDED");
    }

    @Test
    void testInnerGuardsJoinTheCommandRenewalSet() {
        CapturingEngine engine = new CapturingEngine();
        engine.setLockProvider(MigrationLockProvider.GUARD_TABLE.configName());
        engine.init();

        MigrationContext context = newContext(List.of(applyMigration(
                "1.0.0", "create-shared-registry-probe", "CREATE TABLE shared_registry_probe (id INT)")));
        context.setLockWaitTimeoutMillis(1000L);
        context.setLockLeaseTimeMillis(1000L);

        engine.migrate(context);

        assertNotNull(engine.capturedLock);
        assertNotNull(engine.capturedHistoryManager);
        assertSame(engine.capturedLock.getLeaseRegistry(),
                engine.capturedHistoryManager.getLeaseRegistry(),
                "the inner guards must share the command's renewal set (one renewal thread)");
        assertEquals(0, engine.capturedLock.getLeaseRegistry().size(),
                "every lease is unregistered before the command ends");
    }

    @Test
    void testRenewalWorksWithTwoConnectionPool() throws Exception {
        HikariDataSource small = new HikariDataSource();
        small.setJdbcUrl("jdbc:h2:mem:" + StringHelper.generateUUID() + ";DB_CLOSE_DELAY=-1");
        small.setDriverClassName("org.h2.Driver");
        small.setUsername("sa");
        small.setPassword("");
        small.setMaximumPoolSize(2);
        try {
            assertTrue(small.getMaximumPoolSize() >= 2);
            JdbcFactory factory = new JdbcFactory();
            IJdbcTemplate smallJdbc = factory.newJdbcTemplate(factory.newTransactionTemplate(small));

            MigrationEngine engine = new MigrationEngine();
            engine.setLockProvider(MigrationLockProvider.GUARD_TABLE.configName());
            engine.init();

            AtomicInteger runs = new AtomicInteger();
            engine.registerExecutor("sql", (change, context, dialect) -> {
                runs.incrementAndGet();
                sleep(900);
                new SqlExecutor().execute(change, context, dialect);
            });

            MigrationContext context = new MigrationContext();
        // this test deliberately uses the <sql> escape hatch / legacy SQL
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
            context.setJdbcTemplate(smallJdbc);
            context.setDialect(dialect);
            context.setQuerySpace("default");
            context.setInstalledBy("test-user");
            context.setMigrationPaths(Collections.emptyList());
            context.setMigrations(List.of(applyMigration(
                    "1.0.0", "create-pool-probe", "CREATE TABLE pool_probe (id INT)")));
            context.setLockWaitTimeoutMillis(2000L);
            context.setLockLeaseTimeMillis(300L); // renewal every 100ms

            engine.migrate(context);

            assertEquals(1, runs.get());
            assertTrue(smallJdbc.existsTable("default", "pool_probe"),
                    "renewal and the command must share two connections without starving each other");
        } finally {
            small.close();
        }
    }

    // ------------------------------------------------------------------

    private MigrationContext newContext(List<DbMigrationModel> migrations) {
        MigrationContext context = new MigrationContext();
        // this test deliberately uses the <sql> escape hatch / legacy SQL
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace("default");
        context.setInstalledBy("test-user");
        context.setMigrationPaths(Collections.emptyList());
        context.setMigrations(new ArrayList<>(migrations));
        return context;
    }

    private DbMigrationModel twoChangeMigration() {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion("1.0.0");
        migration.setDescription("renewal abort probe");
        migration.setChangeset(List.of(
                sqlChange("create-renew-probe-1", "CREATE TABLE renew_probe_1 (id INT)"),
                sqlChange("create-renew-probe-2", "CREATE TABLE renew_probe_2 (id INT)")));
        return migration;
    }

    private DbMigrationModel applyMigration(String version, String changeId, String body) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("renewal probe " + version);
        migration.setChangeset(List.of(sqlChange(changeId, body)));
        return migration;
    }

    private static SqlChange sqlChange(String id, String body) {
        SqlChange change = new SqlChange();
        change.setId(id);
        change.setType("sql");
        change.setReason("phase 3 renewal probe");
        change.setBody(body);
        return change;
    }

    private String historyState(String version) {
        return jdbcTemplate.findString(SQL.begin()
                .sql("SELECT state FROM " + MigrationHistoryManager.TABLE_NAME + " WHERE version = ?", version)
                .end(), null);
    }

    private int countChangeRows(String version) {
        Long count = jdbcTemplate.findLong(SQL.begin()
                .sql("SELECT COUNT(*) FROM " + MigrationLedgerModel.CHANGE_TABLE_NAME + " WHERE version = ?", version)
                .end(), 0L);
        return count == null ? 0 : count.intValue();
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        }
    }

    private static long millisSince(long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }

    /**
     * Arms the renewal failure from inside an in-flight change and waits until the renewer
     * thread has recorded the loss on its own thread. The armed manager fails the next
     * {@code tryResetLease}; the renewer thread - the only writer of the {@code lost} field
     * that {@code checkHeld()} reads at the next boundary - records the {@code LostLease}
     * within one renewal period, and {@code getLost()} makes that observable. Waiting on the
     * observable signal (the timeout is a hang-guard, never a semantic deadline) removes every
     * dependency on thread scheduling. Two earlier designs failed here: the renewal-call
     * counter failed the first renewal attempt, which under load could land before the first
     * change started and abort with zero changes run; a command-thread
     * {@code renewAllWithOutcome} removes the lost handle from the registry, so the boundary
     * probe never sees it.
     */
    private static void armRenewalFailureAndAwaitLoss(FailingRenewLockManager manager) {
        manager.failRenewals.set(true);
        MigrationLeaseRenewer renewer = MigrationLockSession.currentRenewer();
        assertNotNull(renewer, "the executor must run inside the command lock session");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (renewer.getLost() == null) {
            if (System.nanoTime() >= deadline) {
                throw new IllegalStateException(
                        "the renewal loss was not recorded by the renewer thread within the hang-guard");
            }
            sleep(5);
        }
    }

    /**
     * A lock manager whose {@code tryResetLease} fails once {@link #failRenewals} is armed
     * from inside an in-flight change, so the next change boundary must abort. Acquisition,
     * release and ownership all delegate to a real {@link LocalResourceLockManager}; only the
     * lease reset is intercepted.
     */
    static final class FailingRenewLockManager implements IResourceLockManager {
        private final LocalResourceLockManager delegate = new LocalResourceLockManager();
        /** When set, every lease reset fails (armed from inside an in-flight change). */
        final AtomicBoolean failRenewals = new AtomicBoolean();

        @Override
        public long getDefaultWaitTime() {
            return delegate.getDefaultWaitTime();
        }

        @Override
        public long getDefaultLeaseTime() {
            return delegate.getDefaultLeaseTime();
        }

        @Override
        public IResourceLock getLock(String resourceId, String holderId) {
            IResourceLock real = delegate.getLock(resourceId, holderId);
            return (IResourceLock) Proxy.newProxyInstance(IResourceLock.class.getClassLoader(),
                    new Class<?>[]{IResourceLock.class}, (proxy, method, args) -> {
                        if ("tryResetLease".equals(method.getName())) {
                            if (failRenewals.get())
                                return false;
                        }
                        return invoke(real, method, args);
                    });
        }

        @Override
        public IResourceLockState getLockState(String resourceId) {
            return delegate.getLockState(resourceId);
        }

        @Override
        public boolean forceUnlock(String resourceId) {
            return delegate.forceUnlock(resourceId);
        }

        private static Object invoke(IResourceLock real, java.lang.reflect.Method method, Object[] args)
                throws Throwable {
            try {
                return method.invoke(real, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }
    }

    /**
     * Captures the command lock and the history manager the engine actually used, to prove
     * they share one renewal set.
     */
    static final class CapturingEngine extends MigrationEngine {
        IMigrationLock capturedLock;
        MigrationHistoryManager capturedHistoryManager;

        @Override
        protected IMigrationLock newCommandLock(MigrationContext context) {
            capturedLock = super.newCommandLock(context);
            return capturedLock;
        }

        @Override
        protected MigrationHistoryManager newHistoryManager(MigrationContext context) {
            capturedHistoryManager = super.newHistoryManager(context);
            return capturedHistoryManager;
        }
    }
}
