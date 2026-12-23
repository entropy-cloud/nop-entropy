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
import io.nop.db.migration.DbMigrationErrors;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.LedgerUpgradeMarkerStore;
import io.nop.db.migration.ledger.MigrationChecksumAlgorithms;
import io.nop.db.migration.ledger.MigrationLedgerModel;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_BASELINE_CONFIRMATION_REQUIRED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_BASELINE_NOT_APPLICABLE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_BASELINE_VERSION_REQUIRED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LEDGER_UPGRADE_INCOMPLETE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_MIGRATION_DIRTY;
import static io.nop.db.migration.core.MigrationInfoState.APPLIED;
import static io.nop.db.migration.core.MigrationInfoState.BASELINE;
import static io.nop.db.migration.core.MigrationInfoState.PENDING;
import static io.nop.db.migration.core.MigrationProblemCode.BASELINE_MISMATCH;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import org.junit.jupiter.api.Assertions;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The {@code baseline} command, the effective baseline and the below-baseline takeover
 * (plan Phase 3, D5/D6, design 04 §7.3):
 *
 * <ul>
 *   <li>the written row keeps the seed shape (attempt 0, {@code apply_attempt=0}, no change
 *       row, {@code fake} stays {@code null});</li>
 *   <li>every rejection surface is typed and writes nothing: repeatable, lowering, applied
 *       below the target, a non-pristine row, a residue (exit-code-3 source), an incomplete
 *       ledger upgrade;</li>
 *   <li>raising the baseline only moves forward and needs {@code --confirm};</li>
 *   <li>the configured {@code baseline-version} is an in-memory bound: it suppresses
 *       execution without writing a ledger row;</li>
 *   <li>{@code migrate} skips below-baseline versions without seeding rows and reports the
 *       skip structurally; {@code validate} and {@code info} use the same baseline judge.</li>
 * </ul>
 */
class TestMigrationBaseline extends AbstractMigrationTestCase {

    private static final String QS = "default";
    private static final String V1 = "V1.0.0__create_user";
    private static final String V2 = "V2.0.0__create_order";
    private static final String V3 = "V3.0.0__create_item";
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
    // the written row
    // ------------------------------------------------------------------

    @Test
    void testBaselineWritesExactlyOneSeedShapedRow() {
        bootstrapLedger();
        DbMigrationModel migration = migration(V2, createTable("c2", "t_order"));

        MigrationResult result = engine.baseline(V2, false, context(migration));

        assertEquals(1, countRows("nop_db_migration_history"), "exactly one row is written");
        NopDbMigrationHistory row = store.loadHistory(V2);
        assertNotNull(row);
        assertEquals(LedgerStates.MARKED_RAN, row.getState());
        assertEquals(Boolean.TRUE, row.getBaseline());
        assertEquals(MigrationLedgerStore.HISTORY_TYPE_BASELINE, row.getType());
        Assertions.assertNull(row.getFake(), "the seed fake stays null: it is never written as false");
        assertFalse(Boolean.TRUE.equals(row.getFake()), "fake must not be true on a baseline row");
        assertEquals(0, row.getAttempt(), "no APPLY attempt is allocated");
        assertEquals(LedgerRunKind.APPLY.name(), row.getAttemptKind());
        assertEquals(0, row.getApplyAttempt(), "the seed apply_attempt stays 0");
        assertEquals(MigrationChecksumAlgorithms.checksum(
                        MigrationChecksumAlgorithms.currentVersion(), migration),
                row.getChecksum(), "the resolved model checksum is written");
        assertEquals(MigrationChecksumAlgorithms.currentVersion(), row.getChecksumVersion());
        assertEquals("test-user", row.getInstalledBy());
        assertNotNull(row.getInstalledOn());
        assertEquals("migration " + V2, row.getDescription());
        assertEquals(0, countRows("nop_db_migration_change"), "a baseline writes no change row");

        assertEquals(1, result.getRecords().size());
        assertEquals(LedgerStates.MARKED_RAN, result.getRecords().get(0).getState());
        assertEquals(0, result.getExecutedCount(), "a baseline is applied but never executed");
    }

    @Test
    void testBaselineWithoutAResolvedModelLeavesTheChecksumEmpty() {
        bootstrapLedger();

        engine.baseline(V1, false, context());

        NopDbMigrationHistory row = store.loadHistory(V1);
        assertNotNull(row);
        assertEquals(LedgerStates.MARKED_RAN, row.getState());
        assertEquals(Boolean.TRUE, row.getBaseline());
        Assertions.assertNull(row.getChecksum(), "no model: the checksum stays empty");
        Assertions.assertNull(row.getChecksumVersion());
    }

    // ------------------------------------------------------------------
    // rejection surface
    // ------------------------------------------------------------------

    @Test
    void testMissingOrRepeatableVersionIsRejected() {
        bootstrapLedger();

        NopException missing = assertThrows(NopException.class,
                () -> engine.baseline("  ", false, context()));
        assertEquals(ERR_DB_MIGRATION_BASELINE_VERSION_REQUIRED.getErrorCode(), missing.getErrorCode());

        NopException repeatable = assertThrows(NopException.class,
                () -> engine.baseline(R1, false, context(migration(R1, createTable("c1", "t_view")))));
        assertEquals(ERR_DB_MIGRATION_BASELINE_NOT_APPLICABLE.getErrorCode(), repeatable.getErrorCode());
        assertEquals(0, countRows("nop_db_migration_history"), "zero writes");
    }

    @Test
    void testNonPristineRowsAreRejectedWithoutWrite() {
        bootstrapLedger();
        seed(V1, LedgerStates.SUCCEEDED);
        seed(V2, LedgerStates.ROLLED_BACK);
        seed(V3, LedgerStates.MARKED_RAN);
        NopDbMigrationHistory baseline = history("V4.0.0__baseline", LedgerStates.MARKED_RAN);
        baseline.setBaseline(Boolean.TRUE);
        baseline.setType(MigrationLedgerStore.HISTORY_TYPE_BASELINE);
        store.insertHistoryIfAbsent(baseline);
        NopDbMigrationHistory attemptOne = history("V5.0.0__attempt_one", LedgerStates.PENDING);
        attemptOne.setAttempt(1);
        store.insertHistoryIfAbsent(attemptOne);
        NopDbMigrationHistory withChange = history("V6.0.0__with_change", LedgerStates.PENDING);
        store.insertHistoryIfAbsent(withChange);
        insertChange("V6.0.0__with_change", 0, "c1", LedgerStates.SUCCEEDED);
        NopDbMigrationHistory fakeSeed = history("V7.0.0__fake_seed", LedgerStates.PENDING);
        fakeSeed.setFake(Boolean.TRUE);
        store.insertHistoryIfAbsent(fakeSeed);

        String fingerprint = fingerprint("nop_db_migration_history");
        for (String version : List.of(V1, V2, V3, "V4.0.0__baseline", "V5.0.0__attempt_one",
                "V6.0.0__with_change", "V7.0.0__fake_seed")) {
            NopException error = assertThrows(NopException.class,
                    () -> engine.baseline(version, false, context()), version);
            assertEquals(ERR_DB_MIGRATION_BASELINE_NOT_APPLICABLE.getErrorCode(),
                    error.getErrorCode(), version);
        }
        assertEquals(fingerprint, fingerprint("nop_db_migration_history"), "every rejection writes nothing");
    }

    @Test
    void testResidueRejectsTheBaselineWithTheDirtyError() {
        bootstrapLedger();
        for (String state : List.of(LedgerStates.DIRTY, LedgerStates.RUNNING, LedgerStates.ROLLING_BACK)) {
            // one residue at a time: the gate is checked before anything is written
            tearDownLedger();
            bootstrapLedger();
            seed(V1, state);
            String fingerprint = fingerprint("nop_db_migration_history");

            NopException error = assertThrows(NopException.class,
                    () -> engine.baseline(V2, false, context()), state);

            assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), error.getErrorCode(),
                    "any residue, including ROLLING_BACK, is the exit-code-3 error: " + state);
            assertEquals(fingerprint, fingerprint("nop_db_migration_history"), state);
        }
    }

    @Test
    void testIncompleteLedgerUpgradeRejectsTheBaseline() {
        bootstrapLedger();
        LedgerUpgradeMarkerStore marker = new LedgerUpgradeMarkerStore(jdbcTemplate, QS,
                MigrationLedgerModel.load());
        marker.ensureTable(dialect);
        marker.insert("V1_A", MigrationLedgerModel.HISTORY_TABLE_NAME);

        NopException error = assertThrows(NopException.class,
                () -> engine.baseline(V1, false, context()));

        assertEquals(ERR_DB_MIGRATION_LEDGER_UPGRADE_INCOMPLETE.getErrorCode(), error.getErrorCode());
        Assertions.assertNull(store.loadHistory(V1));
    }

    @Test
    void testLoweringTheBaselineIsRejected() {
        bootstrapLedger();
        engine.baseline(V3, false, context());

        NopException error = assertThrows(NopException.class,
                () -> engine.baseline(V1, false, context()));

        assertEquals(ERR_DB_MIGRATION_BASELINE_NOT_APPLICABLE.getErrorCode(), error.getErrorCode());
        assertEquals(1, countRows("nop_db_migration_history"), "the baseline row is untouched");
        Assertions.assertNull(store.loadHistory(V1));
    }

    @Test
    void testRaisingTheBaselineNeedsConfirmation() {
        bootstrapLedger();
        engine.baseline(V1, false, context());

        NopException error = assertThrows(NopException.class,
                () -> engine.baseline(V3, false, context()));
        assertEquals(ERR_DB_MIGRATION_BASELINE_CONFIRMATION_REQUIRED.getErrorCode(), error.getErrorCode());
        assertEquals(1, countRows("nop_db_migration_history"), "an unconfirmed raise writes nothing");

        engine.baseline(V3, true, context());
        assertEquals(2, countRows("nop_db_migration_history"), "the confirmed raise writes the second row");
        assertEquals(Boolean.TRUE, store.loadHistory(V3).getBaseline());
    }

    @Test
    void testAppliedMigrationBelowTheRequestedBaselineIsRejected() {
        bootstrapLedger();
        seed(V1, LedgerStates.SUCCEEDED);

        NopException error = assertThrows(NopException.class,
                () -> engine.baseline(V2, false, context()));

        assertEquals(ERR_DB_MIGRATION_BASELINE_NOT_APPLICABLE.getErrorCode(), error.getErrorCode());
        Assertions.assertNull(store.loadHistory(V2), "zero writes");
    }

    @Test
    void testSecondBaselineAtTheSameVersionIsRejected() {
        bootstrapLedger();
        engine.baseline(V2, false, context());
        String fingerprint = fingerprint("nop_db_migration_history");

        NopException error = assertThrows(NopException.class,
                () -> engine.baseline(V2, false, context()));

        assertEquals(ERR_DB_MIGRATION_BASELINE_NOT_APPLICABLE.getErrorCode(), error.getErrorCode());
        assertEquals(fingerprint, fingerprint("nop_db_migration_history"), "no duplicate row");
    }

    // ------------------------------------------------------------------
    // migrate takeover
    // ------------------------------------------------------------------

    @Test
    void testMigrateSkipsBelowBaselineWithoutSeedRows() {
        bootstrapLedger();
        DbMigrationModel below = migration(V1, createTable("c1", "t_user"));
        DbMigrationModel atBaseline = migration(V2, createTable("c2", "t_order"));
        DbMigrationModel above = migration(V3, createTable("c3", "t_item"));
        engine.baseline(V2, false, context(below, atBaseline, above));

        MigrationResult result = engine.migrate(context(below, atBaseline, above));

        assertEquals(1, result.getExecutedCount());
        assertTrue(tableExists("t_item"), "the migration above the baseline runs");
        assertFalse(tableExists("t_user"), "the migration below the baseline never runs");
        Assertions.assertNull(store.loadHistory(V1), "the below-baseline migration seeds no row");
        assertEquals(List.of(V1), result.getBaselineSkippedVersions(),
                "the skip is a structured summary, not an invisible continue");
        assertTrue(result.getRecords().stream()
                        .anyMatch(record -> V3.equals(record.getVersion())
                                && LedgerStates.SUCCEEDED.equals(record.getState())),
                "the executed version is recorded");
    }

    @Test
    void testConfiguredBaselineVersionIsAnInMemoryLowerBound() {
        bootstrapLedger();
        seed(V3, LedgerStates.SUCCEEDED);
        DbMigrationModel below = migration(V1, createTable("c1", "t_user"));
        DbMigrationModel atBound = migration(V2, createTable("c2", "t_order"));
        MigrationContext context = context(below, atBound);
        context.setBaselineVersion(V2);

        MigrationValidationResult validation = engine.validate(context);
        assertTrue(validation.getProblems(MigrationProblemCode.OUT_OF_ORDER).isEmpty(),
                "below the configured bound is never out of order: " + validation.toText());

        MigrationInfoResult info = engine.info(context);
        assertEquals(BASELINE, info.getState(V1));
        assertEquals(BASELINE, info.getState(V2));

        MigrationResult result = engine.migrate(context);
        assertEquals(List.of(V1, V2), result.getBaselineSkippedVersions());
        Assertions.assertNull(store.loadHistory(V1), "the bound writes no ledger row");
        Assertions.assertNull(store.loadHistory(V2), "the bound writes no ledger row");
        assertFalse(tableExists("t_user"));
        assertFalse(tableExists("t_order"));
        assertEquals(1, countRows("nop_db_migration_history"),
                "only the pre-seeded V3 row exists: the configured bound is memory-only");
    }

    @Test
    void testBaselineMismatchIsProducedByTheRealBaselineCommand() {
        bootstrapLedger();
        // the baseline row is written by the real command (not hand-seeded); the conflicting
        // applied row is then planted below it, as a legacy ledger or a manual repair would
        engine.baseline(V2, false, context());
        seed(V1, LedgerStates.SUCCEEDED);

        MigrationValidationResult validation = engine.validate(context());

        assertEquals(1, validation.getProblems(BASELINE_MISMATCH).size());
        assertEquals(V1, validation.getProblems(BASELINE_MISMATCH).get(0).getVersion());

        NopException error = assertThrows(NopException.class, () -> engine.migrate(context()));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_VALIDATION_FAILED.getErrorCode(),
                error.getErrorCode());
        assertTrue(error.getParam(DbMigrationErrors.ARG_PROBLEM_CODES).toString()
                .contains(BASELINE_MISMATCH.name()));
    }

    @Test
    void testInfoShowsTheBaselineRowAndTheTakenOverMigrations() {
        bootstrapLedger();
        DbMigrationModel below = migration(V1, createTable("c1", "t_user"));
        DbMigrationModel atBaseline = migration(V2, createTable("c2", "t_order"));
        DbMigrationModel above = migration(V3, createTable("c3", "t_item"));
        engine.baseline(V2, false, context(below, atBaseline, above));

        MigrationInfoResult info = engine.info(context(below, atBaseline, above));

        assertEquals(BASELINE, info.getState(V1), "below the baseline: taken over");
        assertEquals(BASELINE, info.getState(V2), "the baseline row itself");
        assertTrue(info.getEntry(V2).hasFlag(MigrationInfoEntry.FLAG_BASELINE));
        assertEquals(PENDING, info.getState(V3), "above the baseline stays pending");
    }

    @Test
    void testEffectiveBaselineIsTheMaxOfRowsAndConfiguration() {
        NopDbMigrationHistory row = history(V2, LedgerStates.MARKED_RAN);
        row.setBaseline(Boolean.TRUE);

        assertEquals(V2, MigrationLedgerSnapshot.effectiveBaseline(List.of(row), V1),
                "the explicit row is higher");
        assertEquals(V3, MigrationLedgerSnapshot.effectiveBaseline(List.of(row), V3),
                "the configured bound is higher");
        assertEquals(V2, MigrationLedgerSnapshot.effectiveBaseline(List.of(row), null));
        Assertions.assertNull(MigrationLedgerSnapshot.effectiveBaseline(List.of(), null));
    }

    @Test
    void testMigrateValidateAndInfoUseTheSameSnapshotSeam() {
        bootstrapLedger();
        RecordingSnapshotEngine recording = new RecordingSnapshotEngine();
        MigrationContext context = context(migration(V1, createTable("c1", "t_user")));
        context.setBaselineVersion(V2);

        recording.validate(context);
        recording.info(context);
        recording.migrate(context);

        assertEquals(List.of(V2, V2, V2), recording.observedBaselines,
                "all three commands read the effective baseline through the same snapshot seam");
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    /** Records the effective baseline of every snapshot the three commands construct. */
    static class RecordingSnapshotEngine extends MigrationEngine {
        final List<String> observedBaselines = new ArrayList<>();

        @Override
        protected MigrationLedgerSnapshot newLedgerSnapshot(MigrationLedgerStore store,
                                                            List<DbMigrationModel> resolved,
                                                            MigrationContext context) {
            MigrationLedgerSnapshot snapshot = super.newLedgerSnapshot(store, resolved, context);
            observedBaselines.add(snapshot.getEffectiveBaseline());
            return snapshot;
        }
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

    private void seed(String version, String state) {
        NopDbMigrationHistory row = history(version, state);
        row.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        store.insertHistoryIfAbsent(row);
    }

    private void insertChange(String version, int attempt, String changeId, String state) {
        NopDbMigrationChange row = store.getLedgerModel().newChangeEntity();
        row.setVersion(version);
        row.setAttempt(attempt);
        row.setChangeId(changeId);
        row.setRunKind(LedgerRunKind.APPLY.name());
        row.setApplyAttempt(attempt);
        row.setChangeOrder(0);
        row.setChangeType("createTable");
        row.setState(state);
        row.setChecksum("change-checksum-" + changeId);
        row.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        row.setInstalledOn(LocalDateTime.now());
        store.insertChange(row);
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
