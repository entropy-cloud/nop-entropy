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
import io.nop.core.lang.sql.SQL;
import io.nop.dataset.IDataRow;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.RunOnChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStateMachine;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.LedgerUpgradeMarkerStore;
import io.nop.db.migration.ledger.MigrationLedgerModel;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CONCURRENT_MODIFICATION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_FAKE_NOT_APPLICABLE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_FAKE_VERSION_REQUIRED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_INVALID_STATE_TRANSITION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LEDGER_INCONSISTENT;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LEDGER_UPGRADE_INCOMPLETE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_MIGRATION_DIRTY;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ROLLBACK_STATE_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ROLLBACK_VERSION_NOT_APPLIED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ROLLBACK_VERSION_REQUIRED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_UNSUPPORTED_STATE_TRANSITION;
import static io.nop.db.migration.DbMigrationErrors.ARG_ACTION;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.ledger.LedgerStateMachine.Support.INVALID;
import static io.nop.db.migration.ledger.LedgerStateMachine.Support.SUPPORTED;
import static io.nop.db.migration.ledger.LedgerStateMachine.Support.UNSUPPORTED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The fake conflict matrix and the fake-only state edges (plan Phase 5, D9/D13):
 *
 * <ul>
 *   <li>CLI-reachable conflicts: filtered, baseline, repeatable and mutually exclusive
 *       options;</li>
 *   <li>engine-level explicit inputs: already applied, unknown version, non-PENDING rows,
 *       duplicated version and a concurrent ledger change;</li>
 *   <li>both variants reject any residue (exit-code-3 source) and an incomplete ledger
 *       upgrade;</li>
 *   <li>the fake-only edges are invisible to the normal and repair surfaces.</li>
 * </ul>
 */
class TestFakeConflicts extends AbstractMigrationTestCase {

    private static final String QS = "default";
    private static final String V1 = "V1.0.0__create_user";
    private static final String V2 = "V2.0.0__create_order";
    private static final String R1 = "R__view";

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
    // migrate --fake conflicts
    // ------------------------------------------------------------------

    @Test
    void testMigrateFakeRequiresAnExplicitVersion() {
        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(fakeContext(null, migration(V1, createTable("c1", "t1")))));

        assertEquals(ERR_DB_MIGRATION_FAKE_VERSION_REQUIRED.getErrorCode(), error.getErrorCode());
        assertFalse(tableExists("nop_db_migration_history"), "a usage-level rejection writes nothing");
    }

    @Test
    void testMigrateFakeRejectsAnUnresolvedVersion() {
        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(fakeContext(V2, migration(V1, createTable("c1", "t1")))));

        assertEquals(ERR_DB_MIGRATION_FAKE_NOT_APPLICABLE.getErrorCode(), error.getErrorCode());
        assertNull(store.loadHistory(V2));
    }

    @Test
    void testMigrateFakeRejectsRepeatable() {
        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(fakeContext(R1, migration(R1, createTable("c1", "t_view")))));

        assertEquals(ERR_DB_MIGRATION_FAKE_NOT_APPLICABLE.getErrorCode(), error.getErrorCode());
        assertTrue(String.valueOf(error.getParam(ARG_DETAIL)).contains("repeatable"), error.getMessage());
        assertNull(store.loadHistory(R1));
        assertEquals(0, countRows("nop_db_migration_history"), "the rejection writes no row");
    }

    @Test
    void testMigrateFakeRejectsFilteredVersions() {
        DbMigrationModel ignored = migration(V1, createTable("c1", "t_ignored"));
        ignored.setIgnore(true);
        assertFakeNotApplicable(V1, ignored);

        DbMigrationModel contextMismatch = migration(V1, createTable("c1", "t_context"));
        contextMismatch.setContexts("ctx-a");
        MigrationContext otherContext = fakeContext(V1, contextMismatch);
        otherContext.setContext("ctx-b");
        assertFakeNotApplicable(otherContext, V1);

        DbMigrationModel never = migration(V1, createTable("c1", "t_never"));
        never.setRunOn(RunOnChange.NEVER);
        assertFakeNotApplicable(V1, never);

        DbMigrationModel labelled = migration(V1, createTable("c1", "t_label"));
        labelled.setLabels("prod");
        MigrationContext otherLabel = fakeContext(V1, labelled);
        otherLabel.setLabels(new ArrayList<>(List.of("dev")));
        assertFakeNotApplicable(otherLabel, V1);

        assertEquals(0, countRows("nop_db_migration_history"),
                "every filtered target is rejected before any write");
    }

    @Test
    void testMigrateFakeRejectsBaselineRangeAndBaselineRow() {
        DbMigrationModel migration = migration(V1, createTable("c1", "t_baseline"));
        MigrationContext configuredBound = fakeContext(V1, migration);
        configuredBound.setBaselineVersion(V1);
        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(configuredBound));
        assertEquals(ERR_DB_MIGRATION_FAKE_NOT_APPLICABLE.getErrorCode(), error.getErrorCode());
        assertNull(store.loadHistory(V1), "the in-memory baseline bound writes no row");

        engine.baseline(V1, false, context(migration));
        NopException rowError = assertThrows(NopException.class,
                () -> engine.migrate(fakeContext(V1, migration)));
        assertEquals(ERR_DB_MIGRATION_FAKE_NOT_APPLICABLE.getErrorCode(), rowError.getErrorCode());
        assertEquals(Boolean.TRUE, store.loadHistory(V1).getBaseline(),
                "the baseline row is untouched");
        assertEquals(1, countRows("nop_db_migration_history"));
    }

    @Test
    void testMigrateFakeRejectsAppliedAndMarkedRan() {
        DbMigrationModel migration = migration(V1, createTable("c1", "t_applied"));
        engine.migrate(context(migration));
        assertFakeNotApplicable(V1, migration);

        bootstrapLedger();
        NopDbMigrationHistory markedRan = history(V2, LedgerStates.MARKED_RAN);
        store.insertHistoryIfAbsent(markedRan);
        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(fakeContext(V2, migration(V2, createTable("c2", "t_marked")))));
        assertEquals(ERR_DB_MIGRATION_FAKE_NOT_APPLICABLE.getErrorCode(), error.getErrorCode());
        assertEquals(LedgerStates.MARKED_RAN, store.loadHistory(V2).getState());
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory(V1).getState());
    }

    @Test
    void testMigrateFakeRejectsNonPendingRows() {
        for (String state : List.of(LedgerStates.ROLLED_BACK, LedgerStates.FAILED)) {
            tearDownLedger();
            bootstrapLedger();
            store.insertHistoryIfAbsent(history(V1, state));
            String fingerprint = fingerprint("nop_db_migration_history");

            NopException error = assertThrows(NopException.class,
                    () -> engine.migrate(fakeContext(V1, migration(V1, createTable("c1", "t_state")))),
                    state);

            assertEquals(ERR_DB_MIGRATION_FAKE_NOT_APPLICABLE.getErrorCode(), error.getErrorCode(), state);
            assertEquals(fingerprint, fingerprint("nop_db_migration_history"), state);
        }
    }

    @Test
    void testMigrateFakeRejectsDuplicateVersion() {
        DbMigrationModel one = migration(V1, createTable("c1", "t_dup_one"));
        DbMigrationModel two = migration(V1, createTable("c2", "t_dup_two"));

        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(fakeContext(V1, one, two)));

        assertEquals(ERR_DB_MIGRATION_FAKE_NOT_APPLICABLE.getErrorCode(), error.getErrorCode());
        assertTrue(String.valueOf(error.getParam(ARG_DETAIL)).contains("share the version"),
                error.getMessage());
        assertEquals(0, countRows("nop_db_migration_history"), "an ambiguous version writes nothing");
    }

    @Test
    void testConcurrentLedgerChangeIsATypedConflict() {
        bootstrapLedger();
        store.insertHistoryIfAbsent(history(V1, LedgerStates.PENDING));
        MigrationEngine racingEngine = new MigrationEngine() {
            @Override
            protected int markFakeApplied(MigrationLedgerStore ledgerStore, String version,
                                          int expectedAttempt, Map<String, Object> metadata) {
                // another writer wins between the read and the conditional update
                executeSql("UPDATE nop_db_migration_history SET state = 'RUNNING', attempt = 7 "
                        + "WHERE version = '" + version + "'");
                return super.markFakeApplied(ledgerStore, version, expectedAttempt, metadata);
            }
        };

        NopException error = assertThrows(NopException.class,
                () -> racingEngine.migrate(fakeContext(V1, migration(V1, createTable("c1", "t_race")))));

        assertEquals(ERR_DB_MIGRATION_CONCURRENT_MODIFICATION.getErrorCode(), error.getErrorCode(),
                "a zero-row conditional update is a typed conflict, never a retry");
        NopDbMigrationHistory row = store.loadHistory(V1);
        assertEquals(LedgerStates.RUNNING, row.getState(), "the competing value is not overwritten");
        assertEquals(7, row.getAttempt());
        assertNull(row.getFake(), "the losing fake update wrote nothing");
    }

    // ------------------------------------------------------------------
    // rollback --fake conflicts
    // ------------------------------------------------------------------

    @Test
    void testRollbackFakeRequiresAVersion() {
        NopException error = assertThrows(NopException.class,
                () -> engine.rollback("  ", fakeRollbackContext(false,
                        migration(V1, createTable("c1", "t1")))));

        assertEquals(ERR_DB_MIGRATION_ROLLBACK_VERSION_REQUIRED.getErrorCode(), error.getErrorCode());
    }

    @Test
    void testRollbackFakeRejectsOtherSelectors() {
        NopException error = assertThrows(NopException.class,
                () -> engine.rollback(RollbackSelection.last(), fakeRollbackContext(false,
                        migration(V1, createTable("c1", "t1")))));

        assertEquals(ERR_DB_MIGRATION_FAKE_NOT_APPLICABLE.getErrorCode(), error.getErrorCode());
        assertFalse(tableExists("nop_db_migration_history"),
                "a selector conflict is rejected before any ledger access");
    }

    @Test
    void testRollbackFakeRejectsAnUnknownVersionWithoutCreatingTheLedger() {
        NopException error = assertThrows(NopException.class,
                () -> engine.rollback(V1, fakeRollbackContext(false,
                        migration(V1, createTable("c1", "t1")))));

        assertEquals(ERR_DB_MIGRATION_ROLLBACK_VERSION_NOT_APPLIED.getErrorCode(), error.getErrorCode());
        assertFalse(tableExists("nop_db_migration_history"),
                "the fake rollback never bootstraps a ledger for an unknown version");
    }

    @Test
    void testRollbackFakeRejectsNonCancellableRows() {
        for (String state : List.of(LedgerStates.PENDING, LedgerStates.FAILED, LedgerStates.ROLLED_BACK)) {
            tearDownLedger();
            bootstrapLedger();
            store.insertHistoryIfAbsent(history(V1, state));
            String fingerprint = fingerprint("nop_db_migration_history");

            NopException error = assertThrows(NopException.class,
                    () -> engine.rollback(V1, fakeRollbackContext(false,
                            migration(V1, createTable("c1", "t1")))), state);

            assertEquals(ERR_DB_MIGRATION_FAKE_NOT_APPLICABLE.getErrorCode(), error.getErrorCode(),
                    state);
            assertEquals(fingerprint, fingerprint("nop_db_migration_history"), state);
        }
    }

    @Test
    void testRollbackFakeRejectsAPlainSucceededRow() {
        DbMigrationModel migration = migration(V1, createTable("c1", "t_plain"));
        engine.migrate(context(migration));
        String fingerprint = fingerprint("nop_db_migration_history");

        NopException error = assertThrows(NopException.class,
                () -> engine.rollback(V1, fakeRollbackContext(true, migration)));

        assertEquals(ERR_DB_MIGRATION_FAKE_NOT_APPLICABLE.getErrorCode(), error.getErrorCode());
        assertEquals(fingerprint, fingerprint("nop_db_migration_history"));
    }

    @Test
    void testRollbackFakeRejectsABaselineRow() {
        DbMigrationModel migration = migration(V1, createTable("c1", "t_baseline"));
        engine.baseline(V1, false, context(migration));

        NopException error = assertThrows(NopException.class,
                () -> engine.rollback(V1, fakeRollbackContext(false, migration)));

        assertEquals(ERR_DB_MIGRATION_FAKE_NOT_APPLICABLE.getErrorCode(), error.getErrorCode());
        assertEquals(LedgerStates.MARKED_RAN, store.loadHistory(V1).getState());
    }

    // ------------------------------------------------------------------
    // shared gates: residue / upgrade / unknown token
    // ------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {LedgerStates.RUNNING, LedgerStates.ROLLING_BACK, LedgerStates.DIRTY})
    void testFakeVariantsRejectResiduesIncludingRollingBack(String residueState) {
        bootstrapLedger();
        NopDbMigrationHistory residue = history(V1, residueState);
        residue.setAttempt(1);
        store.insertHistoryIfAbsent(residue);
        String fingerprint = fingerprint("nop_db_migration_history");

        NopException migrateError = assertThrows(NopException.class,
                () -> engine.migrate(fakeContext(V1, migration(V1, createTable("c1", "t_res")))));
        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), migrateError.getErrorCode(),
                "migrate --fake: " + residueState);

        NopException rollbackError = assertThrows(NopException.class,
                () -> engine.rollback(V1, fakeRollbackContext(true, migration(V1, createTable("c1", "t_res")))));
        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), rollbackError.getErrorCode(),
                "rollback --fake: " + residueState);

        assertEquals(fingerprint, fingerprint("nop_db_migration_history"),
                "the residue is rejected as-is, never finalized: " + residueState);
    }

    @Test
    void testFakeVariantsRejectIncompleteLedgerUpgrade() {
        bootstrapLedger();
        LedgerUpgradeMarkerStore marker = new LedgerUpgradeMarkerStore(jdbcTemplate, QS,
                MigrationLedgerModel.load());
        marker.ensureTable(dialect);
        marker.insert("V1_A", MigrationLedgerModel.HISTORY_TABLE_NAME);

        NopException migrateError = assertThrows(NopException.class,
                () -> engine.migrate(fakeContext(V1, migration(V1, createTable("c1", "t_up")))));
        assertEquals(ERR_DB_MIGRATION_LEDGER_UPGRADE_INCOMPLETE.getErrorCode(),
                migrateError.getErrorCode());

        NopException rollbackError = assertThrows(NopException.class,
                () -> engine.rollback(V1, fakeRollbackContext(false,
                        migration(V1, createTable("c1", "t_up")))));
        assertEquals(ERR_DB_MIGRATION_LEDGER_UPGRADE_INCOMPLETE.getErrorCode(),
                rollbackError.getErrorCode());
    }

    @Test
    void testUnknownLedgerTokenIsTypedForBothFakeVariants() {
        bootstrapLedger();
        store.insertHistoryIfAbsent(history(V1, "ALIEN_STATE"));

        NopException migrateError = assertThrows(NopException.class,
                () -> engine.migrate(fakeContext(V1, migration(V1, createTable("c1", "t_unknown")))));
        assertEquals(ERR_DB_MIGRATION_LEDGER_INCONSISTENT.getErrorCode(), migrateError.getErrorCode());

        NopException rollbackError = assertThrows(NopException.class,
                () -> engine.rollback(V1, fakeRollbackContext(false,
                        migration(V1, createTable("c1", "t_unknown")))));
        assertEquals(ERR_DB_MIGRATION_LEDGER_INCONSISTENT.getErrorCode(), rollbackError.getErrorCode());
    }

    // ------------------------------------------------------------------
    // fake-only edges
    // ------------------------------------------------------------------

    @Test
    void testFakeOnlyEdgesAreNotReachableFromNormalOrRepairCommands() {
        assertEquals(SUPPORTED, LedgerStateMachine.fakeHistoryTransition(
                LedgerStates.PENDING, LedgerStates.SUCCEEDED));
        assertEquals(SUPPORTED, LedgerStateMachine.fakeHistoryTransition(
                LedgerStates.SUCCEEDED, LedgerStates.PENDING));
        assertEquals(SUPPORTED, LedgerStateMachine.fakeHistoryTransition(
                LedgerStates.MARKED_RAN, LedgerStates.PENDING));

        // the normal surface is unchanged: the fake edges stay rejected there
        assertEquals(INVALID, LedgerStateMachine.historyTransition(
                LedgerStates.PENDING, LedgerStates.SUCCEEDED, false));
        assertEquals(INVALID, LedgerStateMachine.historyTransition(
                LedgerStates.SUCCEEDED, LedgerStates.PENDING, false));
        assertEquals(UNSUPPORTED, LedgerStateMachine.historyTransition(
                LedgerStates.MARKED_RAN, LedgerStates.PENDING, false));
        // the repair surface does not inherit the fake edges either
        assertEquals(INVALID, LedgerStateMachine.repairHistoryTransition(
                LedgerStates.PENDING, LedgerStates.SUCCEEDED, false));
        assertEquals(INVALID, LedgerStateMachine.repairHistoryTransition(
                LedgerStates.SUCCEEDED, LedgerStates.PENDING, false));
        assertEquals(UNSUPPORTED, LedgerStateMachine.repairHistoryTransition(
                LedgerStates.MARKED_RAN, LedgerStates.PENDING, false));

        NopException normal = assertThrows(NopException.class,
                () -> LedgerStateMachine.requireHistoryTransition(V1, LedgerStates.MARKED_RAN,
                        LedgerStates.PENDING, false));
        assertEquals(ERR_DB_MIGRATION_UNSUPPORTED_STATE_TRANSITION.getErrorCode(),
                normal.getErrorCode());
        NopException fake = assertThrows(NopException.class,
                () -> LedgerStateMachine.requireFakeHistoryTransition(V1, LedgerStates.RUNNING,
                        LedgerStates.SUCCEEDED));
        assertEquals(ERR_DB_MIGRATION_INVALID_STATE_TRANSITION.getErrorCode(), fake.getErrorCode());
    }

    @Test
    void testTheOrdinaryRollbackStillRejectsAFakeRowWithTheFakePath() {
        DbMigrationModel migration = migration(V1, createTable("c1", "t_fake_gate"));
        engine.migrate(fakeContext(V1, migration));

        NopException error = assertThrows(NopException.class,
                () -> engine.rollback(V1, context(migration)));

        assertEquals(ERR_DB_MIGRATION_ROLLBACK_STATE_INVALID.getErrorCode(), error.getErrorCode());
        assertTrue(String.valueOf(error.getParam(ARG_ACTION)).contains("rollback --fake"),
                "the error names the implemented path: " + error.getMessage());
        assertEquals(Boolean.TRUE, store.loadHistory(V1).getFake(), "the row is untouched");
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private void assertFakeNotApplicable(String version, DbMigrationModel migration) {
        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(fakeContext(version, migration)));
        assertEquals(ERR_DB_MIGRATION_FAKE_NOT_APPLICABLE.getErrorCode(), error.getErrorCode(),
                version);
    }

    private void assertFakeNotApplicable(MigrationContext context, String version) {
        NopException error = assertThrows(NopException.class, () -> engine.migrate(context));
        assertEquals(ERR_DB_MIGRATION_FAKE_NOT_APPLICABLE.getErrorCode(), error.getErrorCode(),
                version);
    }

    private MigrationContext context(DbMigrationModel... migrations) {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace(QS);
        context.setInstalledBy("test-user");
        context.setMigrationPaths(new ArrayList<>());
        context.setMigrations(new ArrayList<>(Arrays.asList(migrations)));
        return context;
    }

    private MigrationContext fakeContext(String version, DbMigrationModel... migrations) {
        MigrationContext context = context(migrations);
        context.setFake(true);
        context.setFakeVersion(version);
        return context;
    }

    private MigrationContext fakeRollbackContext(boolean confirm, DbMigrationModel... migrations) {
        MigrationContext context = context(migrations);
        context.setFake(true);
        context.setFakeConfirmed(confirm);
        return context;
    }

    private void bootstrapLedger() {
        new MigrationHistoryManager(jdbcTemplate, QS).ensureHistoryTableExists(dialect);
    }

    private void tearDownLedger() {
        try {
            executeSql("DROP ALL OBJECTS");
        } catch (RuntimeException ignored) {
            // an empty database has nothing to drop
        }
    }

    private DbMigrationModel migration(String version, DbChangeModel... changes) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("migration " + version);
        migration.setChangeset(new ArrayList<>(Arrays.asList(changes)));
        return migration;
    }

    private CreateTableChange createTable(String id, String tableName) {
        CreateTableChange change = new CreateTableChange();
        change.setId(id);
        change.setType("createTable");
        change.setName(tableName);
        ColumnDefinition column = new ColumnDefinition();
        column.setName("id");
        column.setType(StdSqlType.INTEGER);
        column.setPrimaryKey(true);
        column.setNullable(false);
        change.setColumns(new ArrayList<>(List.of(column)));
        return change;
    }

    private NopDbMigrationHistory history(String version, String state) {
        NopDbMigrationHistory row = store.getLedgerModel().newHistoryEntity();
        row.setVersion(version);
        row.setState(state);
        row.setAttempt(0);
        row.setAttemptKind(LedgerRunKind.APPLY.name());
        row.setApplyAttempt(0);
        row.setDescription("constructed " + version);
        row.setType(MigrationVersionComparator.isRepeatable(version) ? "REPEATABLE" : "VERSIONED");
        row.setInstalledBy("test");
        row.setInstalledOn(LocalDateTime.now());
        row.setCreateTime(LocalDateTime.now());
        row.setUpdateTime(LocalDateTime.now());
        return row;
    }

    private String fingerprint(String tableName) {
        StringBuilder text = new StringBuilder();
        jdbcTemplate.executeQuery(SQL.begin().querySpace(QS).name("test-fingerprint")
                .sql("SELECT * FROM " + tableName + " ORDER BY 1").end(), dataSet -> {
            for (IDataRow row : dataSet) {
                text.append(Arrays.deepToString(row.getFieldValues())).append('\n');
            }
            return null;
        });
        return text.toString();
    }
}
