/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import com.zaxxer.hikari.HikariDataSource;
import io.nop.api.core.exceptions.NopException;
import io.nop.commons.util.StringHelper;
import io.nop.commons.concurrent.lock.IResourceLock;
import io.nop.commons.concurrent.lock.IResourceLockManager;
import io.nop.commons.concurrent.lock.IResourceLockState;
import io.nop.commons.concurrent.lock.impl.LocalResourceLockManager;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.dialect.DialectManager;
import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.impl.JdbcFactory;
import io.nop.dao.jdbc.txn.JdbcTransactionFactory;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dao.txn.impl.DefaultTransactionManager;
import io.nop.dao.txn.impl.TransactionTemplateImpl;
import io.nop.dao.utils.DaoHelper;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.api.IMigrationEventListener;
import io.nop.db.migration.api.MigrationEvent;
import io.nop.db.migration.api.MigrationEventType;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.SqlChange;
import jakarta.annotation.Nonnull;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_TIMEOUT;
import static io.nop.db.migration.DbMigrationErrors.ARG_LOCK_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_QUERY_SPACE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Two querySpaces migrate concurrently, each against its own H2 database (the database name
 * contains the querySpace plus a random suffix, so forking the test VM cannot collide), while
 * sharing one {@link LocalResourceLockManager}. Plan 2684 WI22 Phase 3:
 * <ul>
 * <li>(a) wiring: the commands really pass through the resource lock, and the resource id of
 * each command carries its own querySpace ({@code db-migration/<querySpace>});</li>
 * <li>(b) ledger isolation: each querySpace writes its ledger only in its own database —
 * no row, no probe table leaks across;</li>
 * <li>(c) event querySpace labels: every event of an engine carries that engine's querySpace,
 * never {@code "-"} and never the other querySpace.</li>
 * </ul>
 * The negative case proves mutual exclusion inside one querySpace: while the querySpace lock is
 * held, a second engine fails with the typed {@code LOCK_TIMEOUT} error and writes nothing.
 */
class TestMigrationQuerySpaceIsolation extends AbstractMigrationTestCase {

    private static final long LOCK_WAIT_MILLIS = 30_000L;
    private static final long LOCK_LEASE_MILLIS = 30_000L;

    @Test
    void testTwoQuerySpacesMigrateConcurrentlyInIsolation() throws Exception {
        QuerySpaceRecordingLockManager lockManager = new QuerySpaceRecordingLockManager();
        QsEnv defaultEnv = new QsEnv("default", "default_probe_qsiso");
        QsEnv otherEnv = new QsEnv("qs2", "qs2_probe_qsiso");
        try {
            ExecutorService pool = Executors.newFixedThreadPool(2);
            CountDownLatch start = new CountDownLatch(1);
            try {
                List<Future<MigrationResult>> futures = new ArrayList<>();
                for (QsEnv env : List.of(defaultEnv, otherEnv)) {
                    futures.add(pool.submit(() -> {
                        start.await();
                        return env.migrate(lockManager);
                    }));
                }
                start.countDown();

                for (Future<MigrationResult> future : futures) {
                    future.get(60, TimeUnit.SECONDS);
                }
            } finally {
                pool.shutdownNow();
            }

            // (a) wiring: the engine really used the shared lock manager with the
            // querySpace-bearing resource id.
            assertEquals(Set.of("db-migration/default", "db-migration/qs2"), lockManager.resourceIds(),
                    "each command locks exactly its own querySpace resource");

            // (b) ledger isolation: each database holds exactly its own row and probe table.
            for (QsEnv env : List.of(defaultEnv, otherEnv)) {
                assertEquals(1, env.countHistoryRows("1.0.0"), "exactly one ledger row in " + env.querySpace);
                assertEquals(env.ownRowDescription(), env.historyDescription("1.0.0"),
                        "the row in the database of " + env.querySpace + " is its own migration");
                assertTrue(env.tableExists(env.probeTable), "the probe table of " + env.querySpace
                        + " exists in its own database");
                for (QsEnv other : List.of(defaultEnv, otherEnv)) {
                    if (other == env) {
                        continue;
                    }
                    assertEquals(other.ownRowDescription(), other.historyDescription("1.0.0"),
                            env.querySpace + " must not write its ledger row into the database of "
                                    + other.querySpace);
                    assertFalse(other.tableExists(env.probeTable), env.querySpace
                            + " must not create its probe table in the database of " + other.querySpace);
                }
            }

            // (c) event labels: every event carries its own engine's querySpace, never "-".
            for (QsEnv env : List.of(defaultEnv, otherEnv)) {
                assertFalse(env.events.isEmpty(), "the engine of " + env.querySpace + " publishes events");
                Set<MigrationEventType> types = new HashSet<>();
                for (MigrationEvent event : env.events) {
                    assertEquals(env.querySpace, event.getQuerySpace(), "event of " + env.querySpace
                            + " carries exactly its own querySpace label");
                    assertFalse("-".equals(event.getQuerySpace()), "no degraded label");
                    types.add(event.getType());
                }
                assertTrue(types.contains(MigrationEventType.COMMAND_STARTED)
                        && types.contains(MigrationEventType.COMMAND_FINISHED)
                        && types.contains(MigrationEventType.MIGRATION_SUCCEEDED),
                        "the full event face of " + env.querySpace + " is observable");
            }
        } finally {
            defaultEnv.close();
            otherEnv.close();
        }
    }

    @Test
    void testSameQuerySpaceSecondInstanceTimesOutWithTypedError() {
        LocalResourceLockManager lockManager = new LocalResourceLockManager();
        QsEnv env = new QsEnv("default", "default_probe_qsneg");
        try {
            IMigrationLockHandle held = new ResourceLockMigrationLock(lockManager, 200, LOCK_LEASE_MILLIS,
                    "db-migration:999#negative-holder").acquire("default");
            try {
                NopException e = assertThrows(NopException.class,
                        () -> new MigrationEngine().migrate(env.newContext(lockManager, 200L)),
                        "the second instance of the same querySpace is blocked by the lock");

                assertEquals(ERR_DB_MIGRATION_LOCK_TIMEOUT.getErrorCode(), e.getErrorCode(),
                        "the block is a typed lock timeout, never a silent skip");
                assertEquals("default", e.getParam(ARG_QUERY_SPACE));
                assertEquals("db-migration/default", e.getParam(ARG_LOCK_NAME));

                assertEquals(0, env.countHistoryRows("1.0.0"),
                        "the blocked engine wrote no ledger row");
                assertFalse(env.tableExists("default_probe_qsneg"),
                        "the blocked engine created nothing");
            } finally {
                held.release();
            }

            // after release the same engine-level path succeeds: the mutex, not the database, blocked it
            MigrationResult result = new MigrationEngine().migrate(env.newContext(lockManager));
            assertEquals(1, env.countHistoryRows("1.0.0"));
            assertEquals(LedgerStates.SUCCEEDED, env.historyState("1.0.0"));
            assertTrue(result.getRecords().stream()
                    .anyMatch(record -> LedgerStates.SUCCEEDED.equals(record.getState())));
        } finally {
            env.close();
        }
    }

    /**
     * One isolated environment per querySpace: its own H2 database (name = querySpace + random
     * suffix), its own jdbc template and its own engine-facing configuration.
     */
    final class QsEnv {
        final String querySpace;
        final String probeTable;
        final HikariDataSource dataSource;
        final IJdbcTemplate template;
        final IDialect dialect;
        final List<MigrationEvent> events = Collections.synchronizedList(new ArrayList<>());
        final MigrationEngine engine;

        QsEnv(String querySpace, String probeTable) {
            this.querySpace = querySpace;
            this.probeTable = probeTable;
            this.dataSource = new HikariDataSource();
            // fork safety: the mem database name carries the querySpace plus a random suffix
            this.dataSource.setJdbcUrl("jdbc:h2:mem:" + querySpace + "-" + StringHelper.generateUUID()
                    + ";DB_CLOSE_DELAY=-1");
            this.dataSource.setDriverClassName("org.h2.Driver");
            this.dataSource.setUsername("sa");
            this.dataSource.setPassword("");
            this.dataSource.setMaximumPoolSize(4);
            JdbcFactory factory = new JdbcFactory();
            // the engine resolves the dialect of the effective querySpace through this template's
            // transaction manager, so this querySpace's own database is registered there — each
            // querySpace resolves to its own database, never to a shared default datasource
            DefaultTransactionManager txnManager = new DefaultTransactionManager();
            txnManager.setDefaultFactory(new JdbcTransactionFactory(dataSource));
            if (!DaoHelper.isDefaultQuerySpace(querySpace)) {
                txnManager.addQuerySpace(querySpace, dataSource);
            }
            TransactionTemplateImpl txnTemplate =
                    (TransactionTemplateImpl) factory.newTransactionTemplate(dataSource);
            txnTemplate.setTransactionManager(txnManager);
            this.template = factory.newJdbcTemplate(txnTemplate);
            this.dialect = DialectManager.instance().getDialect("h2");
            MigrationEngine listenerEngine = new MigrationEngine();
            listenerEngine.addMigrationEventListener(this::record);
            this.engine = listenerEngine;
        }

        MigrationContext newContext(IResourceLockManager lockManager) {
            return newContext(lockManager, LOCK_WAIT_MILLIS);
        }

        MigrationContext newContext(IResourceLockManager lockManager, long lockWaitMillis) {
            MigrationContext context = new MigrationContext();
            context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
            context.setJdbcTemplate(template);
            context.setDialect(dialect);
            context.setQuerySpace(querySpace);
            context.setInstalledBy("test-user");
            context.setMigrationPaths(Collections.emptyList());
            context.setMigrations(Collections.singletonList(probeMigration()));
            context.setLockManager(lockManager);
            context.setLockWaitTimeoutMillis(lockWaitMillis);
            context.setLockLeaseTimeMillis(LOCK_LEASE_MILLIS);
            return context;
        }

        MigrationResult migrate(IResourceLockManager lockManager) {
            return engine.migrate(newContext(lockManager));
        }

        void record(MigrationEvent event) {
            events.add(event);
        }

        int countHistoryRows(String version) {
            if (!tableExists(MigrationHistoryManager.TABLE_NAME)) {
                return 0;
            }
            Long count = template.findLong(SQL.begin()
                    .sql("SELECT COUNT(*) FROM " + MigrationHistoryManager.TABLE_NAME + " WHERE version = ?", version)
                    .end(), 0L);
            return count == null ? 0 : count.intValue();
        }

        String historyState(String version) {
            return template.findString(SQL.begin()
                    .sql("SELECT state FROM " + MigrationHistoryManager.TABLE_NAME + " WHERE version = ?", version)
                    .end(), null);
        }

        String historyDescription(String version) {
            return template.findString(SQL.begin()
                    .sql("SELECT description FROM " + MigrationHistoryManager.TABLE_NAME + " WHERE version = ?",
                            version)
                    .end(), null);
        }

        String ownRowDescription() {
            return "querySpace isolation probe " + querySpace;
        }

        boolean tableExists(String tableName) {
            Long count = template.findLong(SQL.begin()
                    .sql("SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_NAME = ?", tableName.toUpperCase())
                    .end(), 0L);
            return count != null && count > 0;
        }

        void close() {
            dataSource.close();
        }

        private DbMigrationModel probeMigration() {
            SqlChange change = new SqlChange();
            change.setId("create-" + probeTable);
            change.setType("sql");
            change.setReason("phase 3 querySpace isolation probe");
            change.setBody("CREATE TABLE " + probeTable + " (id INT)");

            DbMigrationModel migration = new DbMigrationModel();
            migration.setVersion("1.0.0");
            migration.setDescription("querySpace isolation probe " + querySpace);
            migration.setChangeset(Collections.singletonList(change));
            return migration;
        }
    }

    /**
     * Delegates to a real {@link LocalResourceLockManager} and records which lock resources the
     * engines asked for — the wiring proof that commands run through the resource lock face.
     */
    static final class QuerySpaceRecordingLockManager implements IResourceLockManager {
        private final LocalResourceLockManager delegate = new LocalResourceLockManager();
        final Set<String> resourceIds = ConcurrentHashMap.newKeySet();

        Set<String> resourceIds() {
            return new HashSet<>(resourceIds);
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
            resourceIds.add(resourceId);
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
