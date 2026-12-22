/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.commons.concurrent.lock.impl.LocalResourceLockManager;
import io.nop.core.resource.component.AbstractComponentModel;
import io.nop.dao.dialect.IDialect;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.executor.IChangeExecutor;
import io.nop.db.migration.executor.SqlExecutor;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.SqlChange;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end (Phase 1 exit): two threads with independent connections and independent engine
 * instances, sharing one {@link LocalResourceLockManager}, migrate the same version concurrently.
 * The probe change must execute exactly once; the second instance either plans nothing or
 * observes the applied state.
 */
class TestMigrationLockConcurrency extends AbstractMigrationTestCase {

    @Test
    void testTwoThreadsOnlyOneExecutes() throws Exception {
        // one manager instance: two instances would each have their own lock table
        LocalResourceLockManager manager = new LocalResourceLockManager();
        CountingExecutor counting = new CountingExecutor();
        DbMigrationModel migration = probeMigration();

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<MigrationResult>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                futures.add(pool.submit(() -> {
                    MigrationEngine engine = new MigrationEngine();
                    engine.registerExecutor("sql", counting);
                    MigrationContext context = newContext(migration);
                    context.setLockManager(manager);
                    start.await();
                    return engine.migrate(context);
                }));
            }
            start.countDown();

            List<MigrationResult> results = new ArrayList<>();
            for (Future<MigrationResult> future : futures) {
                results.add(future.get(60, TimeUnit.SECONDS));
            }

            assertEquals(1, counting.count.get(), "the probe change must execute exactly once");
            assertEquals(1, countHistoryRows("1.0.0"), "exactly one history row");
            assertEquals(LedgerStates.SUCCEEDED, historyState("1.0.0"));
            assertTrue(tableExists("probe_lock_once"), "the probe table must exist");

            long succeededRuns = results.stream()
                    .flatMap(result -> result.getRecords().stream())
                    .filter(record -> LedgerStates.SUCCEEDED.equals(record.getState()))
                    .count();
            assertEquals(1, succeededRuns, "exactly one command records the migration as executed");
            assertEquals(1, results.stream().filter(result -> result.getRecords().isEmpty()).count(),
                    "the second instance plans nothing (the version is already applied)");
        } finally {
            pool.shutdownNow();
        }
    }

    private MigrationContext newContext(DbMigrationModel migration) {
        MigrationContext context = new MigrationContext();
        // this test deliberately uses the <sql> escape hatch / legacy SQL
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace("default");
        context.setInstalledBy("test-user");
        context.setMigrationPaths(Collections.emptyList());
        context.setMigrations(Collections.singletonList(migration));
        context.setLockWaitTimeoutMillis(30_000L);
        context.setLockLeaseTimeMillis(30_000L);
        return context;
    }

    private DbMigrationModel probeMigration() {
        SqlChange change = new SqlChange();
        change.setId("create-probe-lock-once");
        change.setType("sql");
        change.setReason("phase 1 two-thread probe");
        change.setBody("CREATE TABLE probe_lock_once (id INT)");

        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion("1.0.0");
        migration.setDescription("two-thread probe");
        migration.setChangeset(Collections.singletonList(change));
        return migration;
    }

    private int countHistoryRows(String version) {
        Long count = jdbcTemplate.findLong(io.nop.core.lang.sql.SQL.begin()
                .sql("SELECT COUNT(*) FROM " + MigrationHistoryManager.TABLE_NAME + " WHERE version = ?", version)
                .end(), 0L);
        return count == null ? 0 : count.intValue();
    }

    private String historyState(String version) {
        return jdbcTemplate.findString(io.nop.core.lang.sql.SQL.begin()
                .sql("SELECT state FROM " + MigrationHistoryManager.TABLE_NAME + " WHERE version = ?", version)
                .end(), null);
    }

    /**
     * Executes the real SQL change but counts executions and holds the migration for a moment so
     * both threads really contend for the lock.
     */
    static final class CountingExecutor implements IChangeExecutor {
        final AtomicInteger count = new AtomicInteger();
        private final SqlExecutor delegate = new SqlExecutor();

        @Override
        public void execute(AbstractComponentModel change, MigrationContext context, IDialect dialect) {
            count.incrementAndGet();
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            delegate.execute(change, context, dialect);
        }
    }
}
