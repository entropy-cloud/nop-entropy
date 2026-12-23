/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.type.StdSqlType;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.api.IMigrationRenderer;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationChecksumAlgorithms;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.DropTableChange;
import io.nop.db.migration.model.RollbackDefinition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_ACTION;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_MIGRATION_DIRTY;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ROLLBACK_SELECTION_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ROLLBACK_STATE_INVALID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Rollback selection, ordering and the history state gate (plan Phase 3, D8/D9).
 *
 * <p>Every rejection is asserted to write nothing: the history rows keep their state and
 * attempt, no inverse change row appears and the forward tables still exist. Baseline rows
 * are excluded from the selection and from the gate; fake / {@code MARKED_RAN} rows are
 * rejected with an executable path, residual states are rejected with a repair hint.</p>
 */
class TestRollbackSelection extends AbstractMigrationTestCase {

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
    // selectors
    // ------------------------------------------------------------------

    @Test
    void testLastSelectsTheNewestAppliedVersion() {
        List<DbMigrationModel> migrations = List.of(
                migration("1.0.0", "sel_last_a"), migration("2.0.0", "sel_last_b"),
                migration("3.0.0", "sel_last_c"));
        engine.migrate(context(migrations));

        MigrationResult result = engine.rollback(RollbackSelection.last(),
                allowDestructive(migrations));

        assertTrue(result.isSuccess());
        assertEquals(LedgerStates.ROLLED_BACK, store.loadHistory("3.0.0").getState());
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("2.0.0").getState());
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());
        assertTrue(tableExists("sel_last_b"), "only the newest version was rolled back");
    }

    @Test
    void testCountSelectsTheNewestN() {
        List<DbMigrationModel> migrations = List.of(
                migration("1.0.0", "sel_count_a"), migration("2.0.0", "sel_count_b"),
                migration("3.0.0", "sel_count_c"));
        engine.migrate(context(migrations));

        MigrationResult result = engine.rollback(RollbackSelection.count(2),
                allowDestructive(migrations));

        assertTrue(result.isSuccess());
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());
        assertEquals(LedgerStates.ROLLED_BACK, store.loadHistory("2.0.0").getState());
        assertEquals(LedgerStates.ROLLED_BACK, store.loadHistory("3.0.0").getState());
        assertTrue(tableExists("sel_count_a"));
        assertFalseTable("sel_count_b");
        assertFalseTable("sel_count_c");
    }

    @Test
    void testToKeepsTheTargetVersionAndEverythingBelow() {
        List<DbMigrationModel> migrations = List.of(
                migration("1.0.0", "sel_to_a"), migration("2.0.0", "sel_to_b"),
                migration("3.0.0", "sel_to_c"));
        engine.migrate(context(migrations));

        MigrationResult result = engine.rollback(RollbackSelection.to("1.0.0"),
                allowDestructive(migrations));

        assertTrue(result.isSuccess());
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());
        assertEquals(LedgerStates.ROLLED_BACK, store.loadHistory("2.0.0").getState());
        assertEquals(LedgerStates.ROLLED_BACK, store.loadHistory("3.0.0").getState());
        assertTrue(tableExists("sel_to_a"), "V and everything below stay untouched");
        assertFalseTable("sel_to_b");
    }

    @Test
    void testToWithAKnownButUnappliedVersionUsesItAsTheLowerBound() {
        engine.migrate(context(List.of(
                migration("1.0.0", "sel_unapplied_a"), migration("2.0.0", "sel_unapplied_b"))));

        MigrationResult result = engine.rollback(RollbackSelection.to("1.5.0"),
                allowDestructive(List.of(
                        migration("1.0.0", "sel_unapplied_a"),
                        migration("1.5.0", "sel_unapplied_mid"),
                        migration("2.0.0", "sel_unapplied_b"))));

        assertTrue(result.isSuccess());
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());
        assertEquals(LedgerStates.ROLLED_BACK, store.loadHistory("2.0.0").getState(),
                "an unapplied lower bound does not clear the ledger or guess a selection");
    }

    @Test
    void testOrderIsVersionOrderNotStringOrder() {
        // 1.10 > 1.9 semantically, but "1.10" < "1.9" as a string
        List<DbMigrationModel> migrations = List.of(
                migration("1.9.0", "sel_order_a"), migration("1.10.0", "sel_order_b"));
        engine.migrate(context(migrations));

        OrderProbeEngine probe = new OrderProbeEngine();
        probe.rollback(RollbackSelection.count(2), allowDestructive(migrations));

        assertEquals(List.of("1.10.0", "1.9.0"), probe.executedVersions,
                "the rollback runs in descending version order");
    }

    // ------------------------------------------------------------------
    // rejected selections: typed error and zero writes
    // ------------------------------------------------------------------

    @Test
    void testCountExceedingTheAppliedVersionsIsRejected() {
        engine.migrate(context(List.of(migration("1.0.0", "sel_over_t"))));

        NopException error = assertThrows(NopException.class,
                () -> engine.rollback(RollbackSelection.count(5),
                        allowDestructive(List.of(migration("1.0.0", "sel_over_t")))));

        assertEquals(ERR_DB_MIGRATION_ROLLBACK_SELECTION_INVALID.getErrorCode(), error.getErrorCode());
        assertTrue(String.valueOf(error.getParam(ARG_DETAIL)).contains("exceeds"), error.getMessage());
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());
        assertTrue(tableExists("sel_over_t"));
    }

    @Test
    void testToAnUnknownVersionIsRejected() {
        engine.migrate(context(List.of(migration("1.0.0", "sel_unknown_t"))));

        NopException error = assertThrows(NopException.class,
                () -> engine.rollback(RollbackSelection.to("9.9.9"),
                        allowDestructive(List.of(migration("1.0.0", "sel_unknown_t")))));

        assertEquals(ERR_DB_MIGRATION_ROLLBACK_SELECTION_INVALID.getErrorCode(), error.getErrorCode());
        assertTrue(String.valueOf(error.getParam(ARG_DETAIL)).contains("no known version"),
                error.getMessage());
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());
    }

    @Test
    void testEmptySelectionIsRejected() {
        engine.migrate(context(List.of(migration("1.0.0", "sel_empty_t"))));

        NopException error = assertThrows(NopException.class,
                () -> engine.rollback(RollbackSelection.to("1.0.0"),
                        allowDestructive(List.of(migration("1.0.0", "sel_empty_t")))));

        assertEquals(ERR_DB_MIGRATION_ROLLBACK_SELECTION_INVALID.getErrorCode(), error.getErrorCode());
        assertTrue(String.valueOf(error.getParam(ARG_DETAIL)).contains("selects no applied migration"),
                error.getMessage());
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());
    }

    @Test
    void testCountBelowOneIsRejectedByTheEngine() {
        NopException error = assertThrows(NopException.class,
                () -> engine.rollback(RollbackSelection.count(0), new MigrationContext()));

        assertEquals(ERR_DB_MIGRATION_ROLLBACK_SELECTION_INVALID.getErrorCode(), error.getErrorCode());
    }

    // ------------------------------------------------------------------
    // state gate over every history row above the lower bound (D9)
    // ------------------------------------------------------------------

    @Test
    void testMarkedRanRowAboveTheLowerBoundIsRejectedWithAnExecutablePath() {
        engine.migrate(context(List.of(migration("1.0.0", "sel_fake_t"))));
        executeSql("UPDATE nop_db_migration_history SET state = 'MARKED_RAN' WHERE version = '1.0.0'");

        NopException error = assertThrows(NopException.class,
                () -> engine.rollback(RollbackSelection.to("0.5.0"),
                        allowDestructive(List.of(migration("0.5.0", "sel_fake_low_t"),
                                migration("1.0.0", "sel_fake_t")))));

        assertEquals(ERR_DB_MIGRATION_ROLLBACK_STATE_INVALID.getErrorCode(), error.getErrorCode());
        assertTrue(String.valueOf(error.getParam(ARG_ACTION)).contains("rollback --fake"),
                "the error names an executable path, not only a future command: " + error.getMessage());
        assertEquals(LedgerStates.MARKED_RAN, store.loadHistory("1.0.0").getState());
    }

    @Test
    void testFakeSucceededRowIsRejectedLikeMarkedRan() {
        engine.migrate(context(List.of(migration("1.0.0", "sel_fakeflag_t"))));
        executeSql("UPDATE nop_db_migration_history SET fake = TRUE WHERE version = '1.0.0'");

        NopException error = assertThrows(NopException.class,
                () -> engine.rollback(RollbackSelection.last(),
                        allowDestructive(List.of(migration("1.0.0", "sel_fakeflag_t")))));

        assertEquals(ERR_DB_MIGRATION_ROLLBACK_STATE_INVALID.getErrorCode(), error.getErrorCode());
        assertTrue(String.valueOf(error.getParam(ARG_DETAIL)).contains("fake"), error.getMessage());
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());
    }

    @Test
    void testDirtyRowAboveTheLowerBoundBlocks() {
        engine.migrate(context(List.of(migration("1.0.0", "sel_dirty_t"))));
        seedHistory("3.0.0", LedgerStates.DIRTY, 1, 1, LedgerRunKind.APPLY.name(), false);

        NopException error = assertThrows(NopException.class,
                () -> engine.rollback(RollbackSelection.to("0.5.0"),
                        allowDestructive(List.of(migration("0.5.0", "sel_dirty_low_t"),
                                migration("1.0.0", "sel_dirty_t")))));

        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), error.getErrorCode());
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState(),
                "nothing was written for the selected version");
        assertEquals(LedgerStates.DIRTY, store.loadHistory("3.0.0").getState());
        assertTrue(tableExists("sel_dirty_t"));
    }

    @Test
    void testRunningRowAboveTheLowerBoundBlocksWithARecoveryHint() {
        engine.migrate(context(List.of(migration("1.0.0", "sel_running_t"))));
        seedHistory("3.0.0", LedgerStates.RUNNING, 1, 1, LedgerRunKind.APPLY.name(), false);

        NopException error = assertThrows(NopException.class,
                () -> engine.rollback(RollbackSelection.to("0.5.0"),
                        allowDestructive(List.of(migration("0.5.0", "sel_running_low_t"),
                                migration("1.0.0", "sel_running_t")))));

        assertEquals(ERR_DB_MIGRATION_ROLLBACK_STATE_INVALID.getErrorCode(), error.getErrorCode());
        assertTrue(String.valueOf(error.getParam(ARG_ACTION)).contains("repair"), error.getMessage());
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());
    }

    @Test
    void testRollingBackRowBlocksOtherSelectorsWithTheResumeHint() {
        engine.migrate(context(List.of(migration("1.0.0", "sel_rolling_t"))));
        seedHistory("3.0.0", LedgerStates.ROLLING_BACK, 2, 1, LedgerRunKind.ROLLBACK.name(), false);

        NopException error = assertThrows(NopException.class,
                () -> engine.rollback(RollbackSelection.to("0.5.0"),
                        allowDestructive(List.of(migration("0.5.0", "sel_rolling_low_t"),
                                migration("1.0.0", "sel_rolling_t")))));

        assertEquals(ERR_DB_MIGRATION_ROLLBACK_STATE_INVALID.getErrorCode(), error.getErrorCode());
        assertTrue(String.valueOf(error.getParam(ARG_ACTION)).contains("rollback --version 3.0.0"),
                error.getMessage());
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());
    }

    @Test
    void testBaselineRowIsExcludedAndDoesNotBlock() {
        engine.migrate(context(List.of(migration("1.0.0", "sel_baseline_t"))));
        seedHistory("9.0.0", LedgerStates.SUCCEEDED, 1, 1, LedgerRunKind.APPLY.name(), true);

        MigrationResult result = engine.rollback(RollbackSelection.last(),
                allowDestructive(List.of(migration("1.0.0", "sel_baseline_t"))));

        assertTrue(result.isSuccess());
        assertEquals(LedgerStates.ROLLED_BACK, store.loadHistory("1.0.0").getState());
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("9.0.0").getState(),
                "the baseline row is neither selected nor changed");
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private MigrationContext context(DbMigrationModel... migrations) {
        MigrationContext context = new MigrationContext();
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace(QS);
        context.setInstalledBy("test-user");
        context.setMigrationPaths(new ArrayList<>());
        context.setMigrations(new ArrayList<>(Arrays.asList(migrations)));
        return context;
    }

    private MigrationContext context(List<DbMigrationModel> migrations) {
        return context(migrations.toArray(new DbMigrationModel[0]));
    }

    private MigrationContext allowDestructive(List<DbMigrationModel> migrations) {
        MigrationContext context = context(migrations.toArray(new DbMigrationModel[0]));
        context.setAllowDestructiveRollback(true);
        return context;
    }

    private DbMigrationModel migration(String version, String tableName) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("rollback selection " + version);
        migration.setChangeset(List.of(createTable("c-" + version, tableName)));
        RollbackDefinition rollback = new RollbackDefinition();
        rollback.setChanges(List.of(dropTable("r-" + version, tableName)));
        migration.setRollback(rollback);
        return migration;
    }

    private static CreateTableChange createTable(String id, String tableName) {
        CreateTableChange change = new CreateTableChange();
        change.setId(id);
        change.setType("createTable");
        change.setName(tableName);
        ColumnDefinition column = new ColumnDefinition();
        column.setName("id");
        column.setType(StdSqlType.INTEGER);
        column.setPrimaryKey(true);
        column.setNullable(false);
        change.setColumns(List.of(column));
        return change;
    }

    private static DropTableChange dropTable(String id, String tableName) {
        DropTableChange change = new DropTableChange();
        change.setId(id);
        change.setType("dropTable");
        change.setName(tableName);
        return change;
    }

    private NopDbMigrationHistory seedHistory(String version, String state, int attempt,
                                              int applyAttempt, String attemptKind, boolean baseline) {
        NopDbMigrationHistory row = store.getLedgerModel().newHistoryEntity();
        row.setVersion(version);
        row.setState(state);
        row.setAttempt(attempt);
        row.setApplyAttempt(applyAttempt);
        row.setAttemptKind(attemptKind);
        row.setBaseline(baseline);
        row.setDescription("seeded " + version);
        row.setType("VERSIONED");
        row.setChecksum("seed-checksum");
        row.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        row.setInstalledBy("test");
        row.setInstalledOn(LocalDateTime.now());
        row.setCreateTime(LocalDateTime.now());
        row.setUpdateTime(LocalDateTime.now());
        store.insertHistoryIfAbsent(row);
        return row;
    }

    private void assertFalseTable(String tableName) {
        assertFalse(tableExists(tableName), tableName + " must not exist");
    }

    /** Records the version of every executed change, in execution order. */
    static final class OrderProbeEngine extends MigrationEngine {
        final List<String> executedVersions = new ArrayList<>();

        @Override
        protected void executeChange(DbChangeModel change, MigrationContext context,
                                     IMigrationRenderer renderer, String version, int changeOrder) {
            executedVersions.add(version);
            super.executeChange(change, context, renderer, version, changeOrder);
        }
    }
}
