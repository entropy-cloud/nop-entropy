/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.ledger;

import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.api.core.exceptions.NopException;
import io.nop.core.lang.sql.SQL;
import io.nop.core.lang.sql.SqlHelper;
import io.nop.core.resource.ResourceHelper;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.core.MigrationEngine;
import io.nop.db.migration.core.MigrationHistoryManager;
import io.nop.db.migration.core.MigrationOutOfOrderPolicy;
import io.nop.db.migration.core.MigrationResult;
import io.nop.db.migration.core.NonExcludingLockManager;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.RollbackDefinition;
import io.nop.db.migration.model.SqlChange;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_MIGRATION_DIRTY;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CONCURRENT_MODIFICATION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_VALIDATION_FAILED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 5 end-to-end evidence: the four user-entry-to-final-output paths of
 * the v2 ledger, exercised through {@link MigrationEngine} (not component
 * APIs).
 *
 * <ul>
 *     <li>E2E-1: empty database -&gt; migrate -&gt; ledger query -&gt; rollback -&gt; migrate</li>
 *     <li>E2E-2: v1 shape A -&gt; upgrade-ledger -&gt; migrate</li>
 *     <li>E2E-3: v1 shape B -&gt; upgrade-ledger -&gt; migrate</li>
 *     <li>E2E-4: concurrent migrate is fenced to exactly one execution</li>
 * </ul>
 */
class TestMigrationLedgerE2E extends AbstractMigrationTestCase {

    private static final String QS = "default";

    private MigrationLedgerModel ledgerModel;
    private MigrationLedgerStore store;

    @BeforeEach
    void setUpLedger() {
        ledgerModel = MigrationLedgerModel.load();
        store = new MigrationLedgerStore(jdbcTemplate, QS, ledgerModel);
    }

    // ------------------------------------------------------------------
    // E2E-1: empty -> migrate -> query -> rollback -> migrate
    // ------------------------------------------------------------------

    @Test
    void testE2E1EmptyDatabaseMigrateQueryRollbackMigrate() {
        DbMigrationModel migration = newMigration("1.0.0", "round trip",
                List.of(sqlChange("create-probe", "CREATE TABLE e2e_roundtrip_t (id INT)")),
                List.of(sqlChange("drop-probe", "DROP TABLE e2e_roundtrip_t")));

        MigrationEngine engine = new MigrationEngine();

        MigrationResult first = engine.migrate(newContext(List.of(migration)));
        assertTrue(first.isSuccess());
        assertTrue(tableExists("e2e_roundtrip_t"));

        // the ledger query entry (read-only): the applied version is visible
        Set<String> executed = new MigrationHistoryManager(jdbcTemplate, QS).getExecutedVersions();
        assertTrue(executed.contains("1.0.0"));

        NopDbMigrationHistory applied = store.loadHistory("1.0.0");
        assertEquals(LedgerStates.SUCCEEDED, applied.getState());
        assertEquals(Integer.valueOf(1), applied.getAttempt());
        assertEquals(Integer.valueOf(1), applied.getApplyAttempt());
        assertEquals(LedgerRunKind.APPLY.name(), applied.getAttemptKind());
        List<NopDbMigrationChange> applyRows = store.loadChanges("1.0.0", 1);
        assertEquals(1, applyRows.size());
        assertEquals(LedgerStates.SUCCEEDED, applyRows.get(0).getState());
        assertEquals(LedgerRunKind.APPLY.name(), applyRows.get(0).getRunKind());

        MigrationResult rollback = engine.rollback(migration, newContext(List.of(migration)));
        assertTrue(rollback.isSuccess());
        assertFalse(tableExists("e2e_roundtrip_t"));

        NopDbMigrationHistory rolledBack = store.loadHistory("1.0.0");
        assertEquals(LedgerStates.ROLLED_BACK, rolledBack.getState());
        assertEquals(Integer.valueOf(2), rolledBack.getAttempt());
        assertEquals(Integer.valueOf(1), rolledBack.getApplyAttempt());
        assertEquals(LedgerRunKind.ROLLBACK.name(), rolledBack.getAttemptKind());
        List<NopDbMigrationChange> rollbackRows = store.loadChanges("1.0.0", 2);
        assertEquals(1, rollbackRows.size());
        assertEquals(LedgerRunKind.ROLLBACK.name(), rollbackRows.get(0).getRunKind());
        assertEquals(LedgerStates.SUCCEEDED, rollbackRows.get(0).getState());

        NopDbMigrationChange compensated = store.loadChanges("1.0.0", 1).get(0);
        assertEquals(LedgerStates.COMPENSATED, compensated.getState());
        assertEquals(Integer.valueOf(2), compensated.getCompensatedByAttempt());

        MigrationResult again = engine.migrate(newContext(List.of(migration)));
        assertTrue(again.isSuccess());
        assertTrue(tableExists("e2e_roundtrip_t"));

        NopDbMigrationHistory reapplied = store.loadHistory("1.0.0");
        assertEquals(LedgerStates.SUCCEEDED, reapplied.getState());
        assertEquals(Integer.valueOf(3), reapplied.getAttempt());
        assertEquals(1, store.loadChanges("1.0.0", 3).size());

        // second rollback cycle: the inverse of the NEW forward attempt must run again.
        // Regression: the "inverse already succeeded" probe was not scoped by attempt,
        // so it matched the previous cycle's rollback row and silently skipped the inverse
        // while still marking the history ROLLED_BACK.
        MigrationResult secondRollback = engine.rollback(migration, newContext(List.of(migration)));
        assertTrue(secondRollback.isSuccess());
        assertFalse(tableExists("e2e_roundtrip_t"),
            "a second rollback cycle must execute the inverse again, not skip it");

        NopDbMigrationHistory secondRolledBack = store.loadHistory("1.0.0");
        assertEquals(LedgerStates.ROLLED_BACK, secondRolledBack.getState());
        assertEquals(Integer.valueOf(4), secondRolledBack.getAttempt());
        assertEquals(1, store.loadChanges("1.0.0", 4).size());
        assertEquals(LedgerStates.COMPENSATED, store.loadChanges("1.0.0", 3).get(0).getState());
    }

    @Test
    void testSecondRollbackCycleCompensatesRepeatableAgain() {
        MigrationEngine engine = new MigrationEngine();
        executeSql("CREATE TABLE rep_probe (id INT)");

        DbMigrationModel first = newMigration("R__probe", "repeatable round trip",
                List.of(sqlChange("ins-1", "INSERT INTO rep_probe VALUES (1)")),
                List.of(sqlChange("del-1", "DELETE FROM rep_probe WHERE id = 1")));
        assertTrue(engine.migrate(newContext(List.of(first))).isSuccess());
        assertEquals(1, countRows("rep_probe"));

        assertTrue(engine.rollback(first, newContext(List.of(first))).isSuccess());
        assertEquals(0, countRows("rep_probe"));

        // changed content: the repeatable migration runs again as a new attempt
        DbMigrationModel second = newMigration("R__probe", "repeatable round trip",
                List.of(sqlChange("ins-2", "INSERT INTO rep_probe VALUES (2)")),
                List.of(sqlChange("del-1", "DELETE FROM rep_probe WHERE id = 2")));
        assertTrue(engine.migrate(newContext(List.of(second))).isSuccess());
        assertEquals(1, countRows("rep_probe"));

        assertTrue(engine.rollback(second, newContext(List.of(second))).isSuccess());
        assertEquals(0, countRows("rep_probe"),
            "the second rollback cycle of a repeatable migration must execute its inverse again");
        assertEquals(LedgerStates.ROLLED_BACK, store.loadHistory("R__probe").getState());
    }

    // ------------------------------------------------------------------
    // E2E-2 / E2E-3: v1 shape -> upgrade-ledger -> migrate
    // ------------------------------------------------------------------

    @Test
    void testE2E2ShapeAUpgradeThenMigrate() {
        assertUpgradeThenMigrate("shape-a.sql", LedgerTableInspection.LEGACY_SHAPE_V1_A,
                "e2e_shape_a_t", "1.0.0");
    }

    @Test
    void testE2E3ShapeBUpgradeThenMigrate() {
        assertUpgradeThenMigrate("shape-b.sql", LedgerTableInspection.LEGACY_SHAPE_V1_B,
                "e2e_shape_b_t", "1.0.0");
    }

    private void assertUpgradeThenMigrate(String fixture, String expectedShape, String pendingTable,
                                          String importedVersion) {
        executeScript(fixture);

        LedgerUpgradeResult upgraded = new MigrationLedgerUpgrade(jdbcTemplate, QS, ledgerModel)
                .upgrade(dialect, LedgerUpgradeOptions.defaults());
        assertEquals(LedgerUpgradeStage.DONE.name(), upgraded.getStage());
        assertEquals(expectedShape, upgraded.getSourceShape());

        DbMigrationModel pending = newMigration("2.0.0", "after " + fixture,
                List.of(sqlChange("create-pending", "CREATE TABLE " + pendingTable + " (id INT)")),
                null);
        MigrationEngine upgradeMigrateEngine = new MigrationEngine();
        long residualRows = store.loadAllHistory().stream()
                .filter(row -> LedgerStates.DIRTY.equals(row.getState())
                        || LedgerStates.FAILED.equals(row.getState())).count();
        if (residualRows > 0) {
            NopException blocked = assertThrows(NopException.class,
                    () -> upgradeMigrateEngine.migrate(newContext(List.of(pending))));
            assertTrue(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode().equals(blocked.getErrorCode())
                            || ERR_DB_MIGRATION_VALIDATION_FAILED.getErrorCode().equals(blocked.getErrorCode()),
                    "an imported unknown-result row blocks every migration until an explicit "
                            + "repair: " + blocked.getErrorCode());
            assertFalse(tableExists(pendingTable), "the blocked command executes no pending migration");
            // the explicit repair is a later work item; simulate its ledger effect
            executeSql("UPDATE nop_db_migration_history SET state = 'SUCCEEDED' WHERE state IN ('DIRTY', 'FAILED')");
        }

        MigrationContext migrateContext = newContext(List.of(pending));
        // the imported v1 ledger keeps a 200-char non-numeric applied version above 2.0.0,
        // so the pending version is out of order: the scenario explicitly chooses execute
        // (fail is the default policy)
        migrateContext.setOutOfOrderPolicy(MigrationOutOfOrderPolicy.EXECUTE);
        MigrationResult result = upgradeMigrateEngine.migrate(migrateContext);

        assertTrue(result.isSuccess());
        assertTrue(tableExists(pendingTable));
        NopDbMigrationHistory newRow = store.loadHistory("2.0.0");
        assertEquals(LedgerStates.SUCCEEDED, newRow.getState());
        assertEquals(Integer.valueOf(1), newRow.getAttempt());

        NopDbMigrationHistory imported = store.loadHistory(importedVersion);
        assertEquals(LedgerStates.SUCCEEDED, imported.getState());
        assertEquals(LedgerChecksumVersions.LEGACY_UNKNOWN, imported.getChecksumVersion());
    }

    // ------------------------------------------------------------------
    // E2E-4: concurrent migrate is fenced
    // ------------------------------------------------------------------

    @Test
    void testE2E4ConcurrentMigrateIsFencedToSingleExecution() throws Exception {
        CountDownLatch probeEntered = new CountDownLatch(1);
        CountDownLatch releaseProbe = new CountDownLatch(1);
        AtomicInteger executions = new AtomicInteger();

        MigrationEngine engine = new MigrationEngine();
        engine.registerExecutor("probe", (change, context, dialect) -> {
            executions.incrementAndGet();
            probeEntered.countDown();
            try {
                releaseProbe.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });

        CreateTableChange probe = new CreateTableChange();
        probe.setId("probe-1");
        probe.setType("probe");
        DbMigrationModel migration = newMigration("3.0.0", "concurrent", List.of(probe), null);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            // This case proves the fencing second line of defense: the command-level
            // migration lock is deliberately isolated (non-excluding manager) so both
            // participants enter concurrently. The command lock's own concurrency evidence
            // is WI4's two-process case.
            NonExcludingLockManager lockManager = new NonExcludingLockManager();
            Future<MigrationResult> winner = pool.submit(() -> {
                MigrationContext context = newContext(List.of(migration));
                context.setLockManager(lockManager);
                return engine.migrate(context);
            });
            assertTrue(probeEntered.await(30, TimeUnit.SECONDS),
                    "the winner must reach the change before the loser starts");

            Future<MigrationResult> loser = pool.submit(() -> {
                MigrationContext context = newContext(List.of(migration));
                context.setLockManager(lockManager);
                return engine.migrate(context);
            });
            ExecutionException conflict = assertThrows(ExecutionException.class,
                    () -> loser.get(30, TimeUnit.SECONDS));
            assertTrue(conflict.getCause() instanceof NopException, "the loser exits typed");
            assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(),
                    ((NopException) conflict.getCause()).getErrorCode());

            releaseProbe.countDown();
            // Phase 3 recovery fenced the still-RUNNING attempt: the unprovable residue was
            // marked DIRTY, so the in-flight process can no longer commit its history row.
            ExecutionException fenced = assertThrows(ExecutionException.class,
                    () -> winner.get(30, TimeUnit.SECONDS));
            assertEquals(ERR_DB_MIGRATION_CONCURRENT_MODIFICATION.getErrorCode(),
                    ((NopException) fenced.getCause()).getErrorCode(),
                    "the recovery write makes the stale history write fail typed");
        } finally {
            releaseProbe.countDown();
            pool.shutdown();
        }

        assertEquals(1, executions.get(), "fencing must allow exactly one execution");
        NopDbMigrationHistory history = store.loadHistory("3.0.0");
        assertEquals(LedgerStates.DIRTY, history.getState(),
                "the loser could not prove the RUNNING change safe, so it marked DIRTY");
        assertEquals(Integer.valueOf(1), history.getAttempt());
        List<NopDbMigrationChange> changeRows = store.loadChanges("3.0.0", 1);
        assertEquals(1, changeRows.size());
        assertEquals(LedgerStates.SUCCEEDED, changeRows.get(0).getState(),
                "the change itself completed before the fenced history write");
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private void executeScript(String name) {
        String text = ResourceHelper.readText(VirtualFileSystem.instance()
                .getResource("/nop/db-migration/upgrade/" + name));
        for (SQL sql : SqlHelper.splitSqlText(text)) {
            jdbcTemplate.executeUpdate(sql);
        }
    }

    private MigrationContext newContext(List<DbMigrationModel> migrations) {
        MigrationContext context = new MigrationContext();
        // this test deliberately uses the <sql> escape hatch / legacy SQL
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace(QS);
        context.setInstalledBy("e2e-user");
        context.setMigrationPaths(new ArrayList<>());
        context.setMigrations(migrations);
        // the fixtures pair <sql> forward changes with explicit <sql> rollback entries:
        // a handler-level IMPOSSIBLE inverse needs the explicit destructive permission
        context.setAllowDestructiveRollback(true);
        return context;
    }

    private DbMigrationModel newMigration(String version, String description,
                                          List<DbChangeModel> changes, List<DbChangeModel> rollbackChanges) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription(description);
        migration.setChangeset(new ArrayList<>(changes));
        if (rollbackChanges != null) {
            RollbackDefinition rollback = new RollbackDefinition();
            rollback.setChanges(new ArrayList<>(rollbackChanges));
            migration.setRollback(rollback);
        }
        return migration;
    }

    private static SqlChange sqlChange(String id, String body) {
        SqlChange change = new SqlChange();
        change.setId(id);
        change.setType("sql");
        change.setBody(body);
        return change;
    }
}
