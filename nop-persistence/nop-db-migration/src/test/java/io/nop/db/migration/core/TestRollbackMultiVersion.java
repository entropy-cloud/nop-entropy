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
import io.nop.db.migration.entity.NopDbMigrationChange;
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
import io.nop.db.migration.model.SqlChange;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_MIGRATION_DIRTY;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ROLLBACK_IMPOSSIBLE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ROLLBACK_STATE_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ROLLBACK_VERSION_AMBIGUOUS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Multi-version rollback ledger (plan Phase 3, D10): independent ROLLBACK attempts, forward
 * rows never overwritten, failure {@code DIRTY} and stop, re-entrancy, {@code ALREADY_SATISFIED}
 * skip, dry-run zero-write equality and the two-way R14A/R14B classifier tests.
 */
class TestRollbackMultiVersion extends AbstractMigrationTestCase {

    private static final String QS = "default";
    private static final String FILE_PATH = "/nop/db-migration/wi11-rollback";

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
    // multi-version ledger
    // ------------------------------------------------------------------

    @Test
    void testMultiVersionSuccessWritesIndependentAttempts() {
        List<DbMigrationModel> migrations = List.of(
                migration("1.0.0", "mv_ok_a"), migration("2.0.0", "mv_ok_b"),
                migration("3.0.0", "mv_ok_c"));
        engine.migrate(context(migrations));

        MigrationResult result = engine.rollback(RollbackSelection.count(2), allowDestructive(migrations));

        assertTrue(result.isSuccess());
        for (String version : List.of("2.0.0", "3.0.0")) {
            NopDbMigrationHistory history = store.loadHistory(version);
            assertEquals(LedgerStates.ROLLED_BACK, history.getState(), version);
            assertEquals(LedgerRunKind.ROLLBACK.name(), history.getAttemptKind(), version);
            assertEquals(Integer.valueOf(2), history.getAttempt(), "an own ROLLBACK attempt: " + version);
            assertEquals(Integer.valueOf(1), history.getApplyAttempt(),
                    "the forward attempt is preserved: " + version);

            NopDbMigrationChange forward = store.loadChanges(version, 1).get(0);
            assertEquals(LedgerStates.COMPENSATED, forward.getState(), version);
            assertEquals(Integer.valueOf(1), forward.getApplyAttempt(), version);
            assertEquals(Integer.valueOf(2), forward.getCompensatedByAttempt(),
                    "compensated_by_attempt points to the rollback attempt: " + version);

            NopDbMigrationChange inverse = store.loadChanges(version, 2).get(0);
            assertEquals(LedgerRunKind.ROLLBACK.name(), inverse.getRunKind(), version);
            assertEquals(Integer.valueOf(2), inverse.getAttempt(), version);
            assertEquals(Integer.valueOf(1), inverse.getApplyAttempt(), version);
            assertEquals(LedgerStates.SUCCEEDED, inverse.getState(), version);
            assertNull(inverse.getCompensatedByAttempt(), version);
        }
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState(),
                "the version below the selection is untouched");
        assertTrue(tableExists("mv_ok_a"));
        assertFalse(tableExists("mv_ok_b"));
    }

    @Test
    void testSecondVersionFailureSetsDirtyAndStopsEarlierVersions() {
        DbMigrationModel failing = migration("2.0.0", "mv_fail_b");
        failing.setRollback(rollbackOf(sql("r-fail", "DROP TABLE mv_no_such_table")));
        List<DbMigrationModel> migrations = List.of(
                migration("1.0.0", "mv_fail_a"), failing, migration("3.0.0", "mv_fail_c"));
        engine.migrate(context(migrations));

        MigrationResult result = engine.rollback(RollbackSelection.count(2), allowDestructive(migrations));

        assertFalse(result.isSuccess());
        assertEquals(LedgerStates.ROLLED_BACK, store.loadHistory("3.0.0").getState());
        assertEquals(LedgerStates.DIRTY, store.loadHistory("2.0.0").getState(),
                "the failed version is DIRTY");
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState(),
                "the command stops: the earlier version is never rolled back");

        NopDbMigrationChange forward = store.loadChanges("2.0.0", 1).get(0);
        assertEquals(LedgerStates.COMPENSATION_FAILED, forward.getState());
        assertNull(forward.getCompensatedByAttempt());
        NopDbMigrationChange inverse = store.loadChanges("2.0.0", 2).get(0);
        assertEquals(LedgerStates.FAILED, inverse.getState());
        assertTrue(tableExists("mv_fail_b"), "the failed inverse did not drop the table");
    }

    @Test
    void testResumeOfARollingBackAttemptSkipsSucceededInverses() {
        DbMigrationModel migration = twoChangeMigration();
        engine.migrate(context(migration));

        // simulate a process killed after the first inverse succeeded
        int rollbackAttempt = store.beginRollback("1.0.0", 1, metadata());
        executeSql("DROP TABLE mv_res_b");
        insertInverseRow("1.0.0", rollbackAttempt, 1, 0, migration.getRollback().getChanges().get(1),
                LedgerStates.SUCCEEDED);
        NopDbMigrationChange forwardB = store.loadChanges("1.0.0", 1).get(1);
        store.markCompensated(forwardB, rollbackAttempt);

        MigrationResult result = engine.rollback("1.0.0", allowDestructive(List.of(migration)));

        assertTrue(result.isSuccess());
        NopDbMigrationHistory history = store.loadHistory("1.0.0");
        assertEquals(LedgerStates.ROLLED_BACK, history.getState());
        assertEquals(Integer.valueOf(rollbackAttempt), history.getAttempt(),
                "the resume continues the same attempt instead of allocating a new one");
        List<NopDbMigrationChange> inverseRows = store.loadChanges("1.0.0", rollbackAttempt);
        assertEquals(2, inverseRows.size(), "the succeeded inverse is not executed twice");
        for (NopDbMigrationChange row : inverseRows) {
            assertEquals(LedgerStates.SUCCEEDED, row.getState(), row.getChangeId());
        }
        assertFalse(tableExists("mv_res_a"));
        assertFalse(tableExists("mv_res_b"));
        for (NopDbMigrationChange forward : store.loadChanges("1.0.0", 1)) {
            assertEquals(LedgerStates.COMPENSATED, forward.getState(), forward.getChangeId());
            assertEquals(Integer.valueOf(rollbackAttempt), forward.getCompensatedByAttempt());
        }
    }

    @Test
    void testResumeRejectedWhileAnInverseRowIsRunning() {
        DbMigrationModel migration = twoChangeMigration();
        engine.migrate(context(migration));
        int rollbackAttempt = store.beginRollback("1.0.0", 1, metadata());
        insertInverseRow("1.0.0", rollbackAttempt, 1, 0, migration.getRollback().getChanges().get(1),
                LedgerStates.RUNNING);

        NopException error = assertThrows(NopException.class,
                () -> engine.rollback("1.0.0", allowDestructive(List.of(migration))));

        assertEquals(ERR_DB_MIGRATION_ROLLBACK_STATE_INVALID.getErrorCode(), error.getErrorCode());
        assertTrue(String.valueOf(error.getParam(ARG_DETAIL)).contains("RUNNING"), error.getMessage());
        assertEquals(LedgerStates.ROLLING_BACK, store.loadHistory("1.0.0").getState());
        assertTrue(tableExists("mv_res_a"), "a rejected resume executes nothing");
        assertTrue(tableExists("mv_res_b"));
    }

    @Test
    void testAlreadySatisfiedForwardRowIsSkippedStably() {
        executeSql("CREATE TABLE mv_sat_a (id INT PRIMARY KEY)");
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion("1.0.0");
        migration.setDescription("already satisfied then rollback");
        migration.setChangeset(List.of(createTable("c-a", "mv_sat_a"), createTable("c-b", "mv_sat_b")));
        engine.migrate(context(List.of(migration)));

        NopDbMigrationChange forwardA = store.loadChanges("1.0.0", 1).get(0);
        assertEquals(LedgerStates.ALREADY_SATISFIED, forwardA.getState(),
                "the guard proved the table already exists");

        MigrationResult result = engine.rollback(RollbackSelection.last(),
                allowDestructive(List.of(migration)));

        assertTrue(result.isSuccess());
        assertEquals(LedgerStates.ROLLED_BACK, store.loadHistory("1.0.0").getState());
        NopDbMigrationChange afterA = store.loadChanges("1.0.0", 1).get(0);
        assertEquals(LedgerStates.ALREADY_SATISFIED, afterA.getState(),
                "the forward row state is not changed");
        assertNull(afterA.getCompensatedByAttempt(),
                "an ALREADY_SATISFIED position gets no compensated_by_attempt");
        NopDbMigrationChange afterB = store.loadChanges("1.0.0", 1).get(1);
        assertEquals(LedgerStates.COMPENSATED, afterB.getState());
        List<NopDbMigrationChange> inverseRows = store.loadChanges("1.0.0", 2);
        assertEquals(1, inverseRows.size(), "only the executed position produced an inverse");
        assertEquals("inv:c-b", inverseRows.get(0).getChangeId());
        assertTrue(tableExists("mv_sat_a"), "no inverse ran for the satisfied position");
        assertFalse(tableExists("mv_sat_b"));
    }

    @Test
    void testPrecheckRejectsANonSucceededForwardRow() {
        engine.migrate(context(List.of(migration("1.0.0", "mv_badrow_t"))));
        executeSql("UPDATE nop_db_migration_change SET state = 'FAILED' "
                + "WHERE version = '1.0.0' AND run_kind = 'APPLY'");

        NopException error = assertThrows(NopException.class,
                () -> engine.rollback(RollbackSelection.last(),
                        allowDestructive(List.of(migration("1.0.0", "mv_badrow_t")))));

        assertEquals(ERR_DB_MIGRATION_ROLLBACK_STATE_INVALID.getErrorCode(), error.getErrorCode());
        assertTrue(String.valueOf(error.getParam(ARG_DETAIL)).contains("not SUCCEEDED"),
                error.getMessage());
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState(),
                "the precheck writes nothing");
        assertTrue(store.loadChangesByApplyAttempt("1.0.0", 1, LedgerRunKind.ROLLBACK.name()).isEmpty());
        assertTrue(tableExists("mv_badrow_t"));
    }

    // ------------------------------------------------------------------
    // dry-run (D11)
    // ------------------------------------------------------------------

    @Test
    void testDryRunWritesNothingAndMatchesTheRealInverseSet() {
        List<DbMigrationModel> migrations = List.of(
                migration("1.0.0", "mv_dry_a"), migration("2.0.0", "mv_dry_b"));
        engine.migrate(context(migrations));
        List<String> historyBefore = historySnapshot();
        int changesBefore = countLedgerChanges();

        RollbackPlan plan = engine.planRollback(RollbackSelection.count(2),
                allowDestructive(migrations));

        assertTrue(plan.isExecutable(), plan.getFindings().toString());
        assertEquals(historyBefore, historySnapshot(), "the dry-run writes no ledger row");
        assertEquals(changesBefore, countLedgerChanges(), "the dry-run writes no change row");
        assertTrue(tableExists("mv_dry_b"), "the dry-run executes no business statement");

        List<String> planned = new ArrayList<>();
        for (RollbackPlan.Entry entry : plan.getEntries()) {
            if (entry.getInverseChangeId() != null) {
                planned.add(entry.getVersion() + "/" + entry.getInverseChangeId());
            }
        }

        engine.rollback(RollbackSelection.count(2), allowDestructive(migrations));

        List<String> executed = new ArrayList<>();
        for (String version : List.of("2.0.0", "1.0.0")) {
            for (NopDbMigrationChange row : store.loadChanges(version, 2)) {
                executed.add(version + "/" + row.getChangeId());
            }
        }
        java.util.Collections.sort(planned);
        java.util.Collections.sort(executed);
        assertEquals(planned, executed, "the preview inverse set equals the executed inverse set");
    }

    @Test
    void testDryRunAnnotatesDestructiveWithoutPermission() {
        List<DbMigrationModel> migrations = List.of(migration("1.0.0", "mv_dry_lossy_t"));
        engine.migrate(context(migrations));

        RollbackPlan plan = engine.planRollback(RollbackSelection.last(), context(migrations));

        assertFalse(plan.isExecutable(), "the real run would be rejected without the permission");
        RollbackPlan.Entry entry = plan.getEntries().get(0);
        assertTrue(entry.isDestructive());
        assertTrue(entry.getProblem().contains("allow-destructive-rollback"), entry.getProblem());

        NopException error = assertThrows(NopException.class,
                () -> engine.rollback(RollbackSelection.last(), context(migrations)));
        assertEquals(ERR_DB_MIGRATION_ROLLBACK_IMPOSSIBLE.getErrorCode(), error.getErrorCode());
        assertTrue(tableExists("mv_dry_lossy_t"));

        RollbackPlan authorized = engine.planRollback(RollbackSelection.last(),
                allowDestructive(migrations));
        assertTrue(authorized.isExecutable());
    }

    // ------------------------------------------------------------------
    // rejection surface
    // ------------------------------------------------------------------

    @Test
    void testRollbackOnDirtyHistoryIsRejectedWithARepairHint() {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion("1.0.0");
        migration.setDescription("dirty rollback");
        migration.setChangeset(List.of(
                createTable("c-ok", "mv_dirty_ok_t"),
                sql("c-bad", "THIS IS NOT SQL")));
        assertThrows(NopException.class, () -> engine.migrate(context(List.of(migration))));
        assertEquals(LedgerStates.DIRTY, store.loadHistory("1.0.0").getState());

        NopException error = assertThrows(NopException.class,
                () -> engine.rollback(RollbackSelection.last(), allowDestructive(List.of(migration))));

        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), error.getErrorCode());
        assertTrue(error.getMessage().contains("repair"), error.getMessage());
        assertEquals(LedgerStates.DIRTY, store.loadHistory("1.0.0").getState());
        assertTrue(store.loadChangesByApplyAttempt("1.0.0", 1, LedgerRunKind.ROLLBACK.name()).isEmpty());
    }

    @Test
    void testMissingMigrationModelIsRejected() {
        engine.migrate(context(List.of(migration("1.0.0", "mv_missing_t"))));

        NopException error = assertThrows(NopException.class,
                () -> engine.rollback(RollbackSelection.last(), context(List.of())));

        assertEquals(ERR_DB_MIGRATION_ROLLBACK_IMPOSSIBLE.getErrorCode(), error.getErrorCode());
        assertTrue(String.valueOf(error.getParam(ARG_DETAIL)).contains("no migration model"),
                error.getMessage());
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());
        assertTrue(tableExists("mv_missing_t"));
    }

    @Test
    void testDuplicateVersionIsRejected() {
        DbMigrationModel applied = migration("1.0.0", "mv_dup_t");
        engine.migrate(context(List.of(applied)));
        DbMigrationModel duplicate = migration("1.0.0", "mv_dup_other_t");

        NopException error = assertThrows(NopException.class,
                () -> engine.rollback(RollbackSelection.last(),
                        allowDestructive(List.of(applied, duplicate))));

        assertEquals(ERR_DB_MIGRATION_ROLLBACK_VERSION_AMBIGUOUS.getErrorCode(), error.getErrorCode());
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());
        assertTrue(tableExists("mv_dup_t"));
    }

    @Test
    void testRollbackImpossibleDeclaredIsRejected() {
        DbMigrationModel migration = migration("1.0.0", "mv_impossible_t");
        RollbackDefinition rollback = new RollbackDefinition();
        rollback.setImpossible(true);
        migration.setRollback(rollback);
        engine.migrate(context(List.of(migration)));

        NopException error = assertThrows(NopException.class,
                () -> engine.rollback(RollbackSelection.last(), allowDestructive(List.of(migration))));

        assertEquals(ERR_DB_MIGRATION_ROLLBACK_IMPOSSIBLE.getErrorCode(), error.getErrorCode());
        assertTrue(String.valueOf(error.getParam(ARG_DETAIL)).contains("ROLLBACK_IMPOSSIBLE_DECLARED"),
                error.getMessage());
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());
    }

    // ------------------------------------------------------------------
    // recovery classifier two-way (D12: R14A / R14B, no before-image read)
    // ------------------------------------------------------------------

    @Test
    void testClassifierFinalizesAProvedCompleteRollbackR14A() {
        DbMigrationModel migration = migration("1.0.0", "mv_r14a_t");
        engine.migrate(context(List.of(migration)));
        NopDbMigrationHistory seeded = seedPartialRollback(migration, true);

        engine.migrate(context(List.of(migration)));

        NopDbMigrationHistory history = store.loadHistory("1.0.0");
        assertEquals(LedgerStates.ROLLED_BACK, history.getState(),
                "R14A finalizes the proved complete rollback (the classifier decided, not the test)");
        assertEquals(seeded.getAttempt(), history.getAttempt());
    }

    @Test
    void testClassifierFinalizesAGeneratedInverseRollbackR14A() {
        DbMigrationModel migration = migrationWithoutRollback("1.0.0", "mv_r14gen_a");
        engine.migrate(context(List.of(migration)));
        int rollbackAttempt = store.beginRollback("1.0.0", 1, metadata());
        executeSql("DROP TABLE mv_r14gen_a");
        insertGeneratedInverseRow("1.0.0", rollbackAttempt, 1, 0, "inv:c-1.0.0", "dropTable",
                LedgerStates.SUCCEEDED);
        NopDbMigrationChange forward = store.loadChanges("1.0.0", 1).get(0);
        store.markCompensated(forward, rollbackAttempt);

        engine.migrate(context(List.of(migration)));

        assertEquals(LedgerStates.ROLLED_BACK, store.loadHistory("1.0.0").getState(),
                "R14A proves a generated-inverse rollback complete without reading before-image content");
    }

    @Test
    void testClassifierMarksAGeneratedInverseRollbackWithoutForwardMarkerDirtyR14B() {
        DbMigrationModel migration = migrationWithoutRollback("1.0.0", "mv_r14gen_b");
        engine.migrate(context(List.of(migration)));
        int rollbackAttempt = store.beginRollback("1.0.0", 1, metadata());
        executeSql("DROP TABLE mv_r14gen_b");
        insertGeneratedInverseRow("1.0.0", rollbackAttempt, 1, 0, "inv:c-1.0.0", "dropTable",
                LedgerStates.SUCCEEDED);

        assertThrows(NopException.class, () -> engine.migrate(context(List.of(migration))));

        assertEquals(LedgerStates.DIRTY, store.loadHistory("1.0.0").getState(),
                "R14B: the inverse ran but the forward row is still SUCCEEDED");
    }

    @Test
    void testClassifierMarksAnIncompleteRollbackDirtyR14B() {
        DbMigrationModel migration = migration("1.0.0", "mv_r14b_t");
        engine.migrate(context(List.of(migration)));
        seedPartialRollback(migration, false);

        assertThrows(NopException.class, () -> engine.migrate(context(List.of(migration))));

        assertEquals(LedgerStates.DIRTY, store.loadHistory("1.0.0").getState(),
                "R14B: the inverse ran but the forward row is not compensated");
    }

    @Test
    void testClassifierSurfaceCarriesNoBeforeImageProvider() {
        // D12: the rollback residue decision is identity-only. The classifier can not read
        // before-image content because its whole surface carries neither the provider nor
        // the internal content access.
        for (java.lang.reflect.Method method : MigrationRecoveryClassifier.class.getDeclaredMethods()) {
            for (Class<?> parameter : method.getParameterTypes()) {
                assertFalse(io.nop.db.migration.api.IBeforeImageProvider.class.isAssignableFrom(parameter),
                        "the classifier must not receive a before-image provider: " + method);
                assertFalse(io.nop.db.migration.api.IBeforeImageContentAccess.class.isAssignableFrom(parameter),
                        "the classifier must not receive the before-image content access: " + method);
            }
        }
    }

    // ------------------------------------------------------------------
    // end to end: multi migration files
    // ------------------------------------------------------------------

    @Test
    void testEndToEndMultiMigrationFiles() {
        MigrationContext context = fileContext();
        engine.migrate(context);
        assertTrue(tableExists("wi11_alpha"));
        assertTrue(tableExists("wi11_beta"));
        assertTrue(tableExists("wi11_gamma"));

        assertTrue(engine.rollback(RollbackSelection.count(2), fileContext()).isSuccess());
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());
        assertEquals(LedgerStates.ROLLED_BACK, store.loadHistory("1.0.1").getState());
        assertEquals(LedgerStates.ROLLED_BACK, store.loadHistory("1.0.2").getState());
        assertTrue(tableExists("wi11_alpha"));
        assertFalse(tableExists("wi11_beta"));
        assertFalse(tableExists("wi11_gamma"));

        // a new migrate re-applies the rolled back versions with a new apply attempt
        engine.migrate(fileContext());
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.1").getState());
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.2").getState());
        assertTrue(tableExists("wi11_beta"));
        assertTrue(tableExists("wi11_gamma"));

        assertTrue(engine.rollback(RollbackSelection.to("1.0.0"), fileContext()).isSuccess());
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());
        assertEquals(LedgerStates.ROLLED_BACK, store.loadHistory("1.0.1").getState());
        assertEquals(LedgerStates.ROLLED_BACK, store.loadHistory("1.0.2").getState());

        engine.migrate(fileContext());
        assertTrue(tableExists("wi11_beta"));
        assertTrue(tableExists("wi11_gamma"));
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    /**
     * Leaves a real {@code ROLLING_BACK} residue: the inverse row succeeded, and the forward
     * row is (or is not) compensated. The classifier, not the test, decides the outcome.
     */
    private NopDbMigrationHistory seedPartialRollback(DbMigrationModel migration, boolean compensate) {
        int rollbackAttempt = store.beginRollback("1.0.0", 1, metadata());
        executeSql("DROP TABLE mv_" + (compensate ? "r14a" : "r14b") + "_t");
        insertInverseRow("1.0.0", rollbackAttempt, 1, 0, migration.getRollback().getChanges().get(0),
                LedgerStates.SUCCEEDED);
        if (compensate) {
            NopDbMigrationChange forward = store.loadChanges("1.0.0", 1).get(0);
            store.markCompensated(forward, rollbackAttempt);
        }
        return store.loadHistory("1.0.0");
    }

    private MigrationContext fileContext() {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace(QS);
        context.setInstalledBy("test-user");
        context.setMigrationPaths(new ArrayList<>(List.of(FILE_PATH)));
        context.setMigrations(new ArrayList<>());
        context.setAllowDestructiveRollback(true);
        context.setAllowExisting(true);
        return context;
    }

    private MigrationContext context(DbMigrationModel... migrations) {
        MigrationContext context = new MigrationContext();
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace(QS);
        context.setInstalledBy("test-user");
        context.setMigrationPaths(new ArrayList<>());
        context.setMigrations(new ArrayList<>(Arrays.asList(migrations)));
        context.setAllowExisting(true);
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
        migration.setDescription("rollback multi version " + version);
        migration.setChangeset(List.of(createTable("c-" + version, tableName)));
        migration.setRollback(rollbackOf(dropTable("r-" + version, tableName)));
        return migration;
    }

    private DbMigrationModel twoChangeMigration() {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion("1.0.0");
        migration.setDescription("two changes");
        migration.setChangeset(List.of(createTable("c-a", "mv_res_a"), createTable("c-b", "mv_res_b")));
        migration.setRollback(rollbackOf(dropTable("r-a", "mv_res_a"), dropTable("r-b", "mv_res_b")));
        return migration;
    }

    private static RollbackDefinition rollbackOf(DbChangeModel... changes) {
        RollbackDefinition rollback = new RollbackDefinition();
        rollback.setChanges(List.of(changes));
        return rollback;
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

    private static SqlChange sql(String id, String body) {
        SqlChange change = new SqlChange();
        change.setId(id);
        change.setType("sql");
        change.setReason("phase 3 rollback probe");
        change.setBody(body);
        return change;
    }

    private void insertInverseRow(String version, int attempt, int applyAttempt, int order,
                                  DbChangeModel model, String state) {
        NopDbMigrationChange row = store.getLedgerModel().newChangeEntity();
        row.setVersion(version);
        row.setAttempt(attempt);
        row.setChangeId(model.getId());
        row.setRunKind(LedgerRunKind.ROLLBACK.name());
        row.setApplyAttempt(applyAttempt);
        row.setChangeOrder(order);
        row.setChangeType(model.getType());
        row.setState(state);
        row.setChecksum(MigrationChecksumAlgorithms.changeChecksum(
                MigrationChecksumAlgorithms.currentVersion(), model));
        row.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        row.setInstalledOn(LocalDateTime.now());
        store.insertChange(row);
    }

    private DbMigrationModel migrationWithoutRollback(String version, String tableName) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("generated inverse " + version);
        migration.setChangeset(List.of(createTable("c-" + version, tableName)));
        return migration;
    }

    private void insertGeneratedInverseRow(String version, int attempt, int applyAttempt, int order,
                                           String changeId, String changeType, String state) {
        NopDbMigrationChange row = store.getLedgerModel().newChangeEntity();
        row.setVersion(version);
        row.setAttempt(attempt);
        row.setChangeId(changeId);
        row.setRunKind(LedgerRunKind.ROLLBACK.name());
        row.setApplyAttempt(applyAttempt);
        row.setChangeOrder(order);
        row.setChangeType(changeType);
        row.setState(state);
        row.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        row.setInstalledOn(LocalDateTime.now());
        store.insertChange(row);
    }

    private static Map<String, Object> metadata() {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("installedBy", "test");
        metadata.put("installedOn", LocalDateTime.now());
        return metadata;
    }

    private List<String> historySnapshot() {
        List<String> snapshot = new ArrayList<>();
        for (NopDbMigrationHistory row : store.loadAllHistory()) {
            snapshot.add(row.getVersion() + ":" + row.getState() + ":" + row.getAttempt()
                    + ":" + row.getAttemptKind());
        }
        return snapshot;
    }

    private int countLedgerChanges() {
        return store.loadAllChanges().size();
    }
}
