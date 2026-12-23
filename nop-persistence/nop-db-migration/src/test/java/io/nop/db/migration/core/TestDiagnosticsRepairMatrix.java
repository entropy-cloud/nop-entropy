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
import io.nop.core.lang.json.JsonTool;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerChecksumVersions;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationChecksumAlgorithms;
import io.nop.db.migration.ledger.MigrationLedgerResidue;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.DropTableChange;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.ParameterizedType;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE;
import static io.nop.db.migration.core.MigrationInfoState.APPLIED;
import static io.nop.db.migration.core.MigrationInfoState.FAILED;
import static io.nop.db.migration.core.MigrationProblemCode.BASELINE_MISMATCH;
import static io.nop.db.migration.core.MigrationProblemCode.CHECKSUM_MISMATCH;
import static io.nop.db.migration.core.MigrationProblemCode.CHECKSUM_UNKNOWN;
import static io.nop.db.migration.core.MigrationProblemCode.DIRTY_MIGRATION;
import static io.nop.db.migration.core.MigrationProblemCode.DUPLICATE_VERSION;
import static io.nop.db.migration.core.MigrationProblemCode.FAILED_MIGRATION;
import static io.nop.db.migration.core.MigrationProblemCode.LEDGER_SCHEMA_MISMATCH;
import static io.nop.db.migration.core.MigrationProblemCode.MISSING_MIGRATION;
import static io.nop.db.migration.core.MigrationProblemCode.OUT_OF_ORDER;
import static io.nop.db.migration.core.MigrationProblemCode.ROLLBACK_IMPOSSIBLE;
import static io.nop.db.migration.core.MigrationProblemCode.RUNNING_MIGRATION;
import static io.nop.db.migration.core.MigrationProblemCode.UNSUPPORTED_CHECKSUM_VERSION;
import static io.nop.db.migration.core.RepairOption.Availability.UNAVAILABLE;
import static io.nop.db.migration.core.RepairOption.Kind.ALIGN_CHECKSUM;
import static io.nop.db.migration.core.RepairOption.Kind.COMPENSATE;
import static io.nop.db.migration.core.RepairOption.Kind.MARK_APPLIED;
import static io.nop.db.migration.core.RepairOption.Kind.REMOVE_FAILED;
import static io.nop.db.migration.core.RepairOption.Kind.RESUME;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The repair decision table (plan D8, design 04 §7.5): every problem code has exactly one row,
 * residue rows read their availability from {@link MigrationRecoveryGate}, non-residue rows
 * from the single explicit classifier, and the actions exposed by {@code validate} / {@code info}
 * are the ones {@code repair} actually accepts.
 *
 * <p>Every repairable code is proven end to end: construct the problem, run the advertised
 * action, then {@code validate} is clean. Every unrepairable code proves that no action is
 * advertised (and, where an obvious action exists, that repair rejects it).</p>
 */
class TestDiagnosticsRepairMatrix extends AbstractMigrationTestCase {

    private static final String QS = "default";
    private static final String V1 = "V1.0.0__create_user";
    private static final String V2 = "V2.0.0__create_order";

    private MigrationEngine engine;
    private MigrationLedgerStore store;

    @BeforeEach
    @Override
    protected void setUp() throws Exception {
        super.setUp();
        engine = new MigrationEngine();
        store = new MigrationLedgerStore(jdbcTemplate, QS);
        new MigrationHistoryManager(jdbcTemplate, QS).ensureHistoryTableExists(dialect);
    }

    // ------------------------------------------------------------------
    // the decision table itself: one row per problem code
    // ------------------------------------------------------------------

    @Test
    void testNonResidueDecisionTableHasOneExactRowPerCode() {
        MigrationRepairActionClassifier classifier = classifier(context());

        int nonResidue = 0;
        for (MigrationProblemCode code : MigrationProblemCode.ordered()) {
            if (code.isResidue()) {
                continue;
            }
            nonResidue++;
            List<RepairOption.Kind> actions = classifier.actions(code, V1);
            if (code == CHECKSUM_MISMATCH) {
                // the code itself already encodes the D8 preconditions (applied, non-baseline,
                // non-MARKED_RAN, non-repeatable, model present, registered checksum version)
                assertEquals(List.of(ALIGN_CHECKSUM), actions, code.name());
            } else {
                assertEquals(List.of(), actions, "D8 has no repair action for " + code.name());
            }
        }
        assertEquals(MigrationProblemCode.values().length - 3, nonResidue,
                "the table covers every non-residue code exactly once");
    }

    @Test
    void testResidueDecisionTableRowsFollowTheRecoveryGate() {
        // FAILED is not a residual state of the scanner but is a repair target: the residue is
        // constructed from its change rows, exactly like the repair entry does
        DbMigrationModel failed = migration(V1, createTable("c1", "matrix_failed_t"));
        seedPending(failed);
        markRunning(V1);
        insertChangeRow(failed, 0, LedgerStates.FAILED, LedgerRunKind.APPLY, 1, 1);
        markFailed(V1);

        RecordingRecoveryGate gate = new RecordingRecoveryGate(store, engine.getHandlerRegistry());
        MigrationRepairActionClassifier classifier = classifier(context(failed), gate);
        List<RepairOption.Kind> actions = classifier.actions(FAILED_MIGRATION, V1);

        assertEquals(List.of(V1), gate.ledgerOptionCalls,
                "the residue row's actions are produced by the recovery gate");
        assertTrue(actions.contains(RESUME), "D8: a FAILED attempt exposes RESUME: " + actions);
        assertTrue(actions.contains(MARK_APPLIED), "D8: ... MARK_APPLIED: " + actions);
        assertTrue(actions.contains(REMOVE_FAILED), "D8: ... REMOVE_FAILED: " + actions);
        assertFalse(actions.contains(COMPENSATE),
                "D8: compensation is a DIRTY action, not a FAILED one: " + actions);
        assertEquals(expectedGateActions(gate.lastOptions,
                Set.of(RESUME, MARK_APPLIED, REMOVE_FAILED)), actions,
                "the actions are the gate's available options intersected with the D8 row");
    }

    @Test
    void testRunningMigrationOnlyExposesProvenResume() {
        DbMigrationModel running = migration(V1, createTable("c1", "matrix_running_t"));
        seedPending(running);
        markRunning(V1);

        MigrationRepairActionClassifier classifier = classifier(context(running));

        assertEquals(List.of(), classifier.actions(RUNNING_MIGRATION, V1),
                "a RUNNING attempt without a proof is not advertised as resumable (D8)");
    }

    @Test
    void testRunningMigrationExposesResumeWhenTheGuardProvesItSafe() {
        DbMigrationModel running = migration(V1, createTable("c1", "matrix_proven_t"));
        // the declared effect already exists: the createTable guard is satisfied
        executeSql("CREATE TABLE matrix_proven_t (id INT)");
        seedPending(running);
        markRunning(V1);
        insertChangeRow(running, 0, LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);

        MigrationValidationResult problems = validate(context(running));
        assertEquals(List.of(RUNNING_MIGRATION), codes(problems));
        assertTrue(problems.getProblems(RUNNING_MIGRATION).get(0).getRepairActions().contains(RESUME),
                "D8: a guard-proven RUNNING attempt exposes RESUME");

        engine.repair(MigrationRepairRequest.of(RESUME, V1), context(running));

        assertEquals(LedgerStates.SUCCEEDED, history(V1).getState());
        assertTrue(validate(context(running)).isClean());
    }

    // ------------------------------------------------------------------
    // repairable codes: construct -> advertised action -> validate clean
    // ------------------------------------------------------------------

    @Test
    void testChecksumMismatchAlignsToACleanValidate() {
        DbMigrationModel migration = migration(V1, createTable("c1", "matrix_align_t"));
        seedHistory(V1, LedgerStates.SUCCEEDED, 1, 1, "stale-history",
                MigrationChecksumAlgorithms.currentVersion());

        MigrationValidationResult before = validate(context(migration));
        assertEquals(List.of(CHECKSUM_MISMATCH), codes(before));
        assertEquals(List.of(ALIGN_CHECKSUM),
                before.getProblems(CHECKSUM_MISMATCH).get(0).getRepairActions());

        engine.repair(MigrationRepairRequest.of(ALIGN_CHECKSUM, V1).withConfirmation(),
                context(migration));

        assertTrue(validate(context(migration)).isClean(),
                "the advertised action repairs the problem");
    }

    @Test
    void testFailedMigrationExposesResumeAndResumeIsAccepted() {
        DbMigrationModel migration = migration(V1, createTable("c1", "matrix_resume_t"));
        seedPending(migration);
        markRunning(V1);
        insertChangeRow(migration, 0, LedgerStates.FAILED, LedgerRunKind.APPLY, 1, 1);
        markFailed(V1);

        MigrationValidationResult problems = validate(context(migration));
        assertEquals(List.of(FAILED_MIGRATION), codes(problems));
        assertTrue(problems.getProblems(FAILED_MIGRATION).get(0).getRepairActions().contains(RESUME),
                "D8: FAILED_MIGRATION exposes RESUME");

        MigrationRepairResult result = engine.repair(
                MigrationRepairRequest.of(RESUME, V1), context(migration));

        assertEquals(RESUME, result.getAction());
        assertEquals(LedgerStates.SUCCEEDED, history(V1).getState());
        assertTrue(validate(context(migration)).isClean(),
                "after the resume the problem is gone");
    }

    @Test
    void testDirtyMigrationExposesMarkAppliedAndRepairIsAccepted() {
        DbMigrationModel migration = migration(V1, createTable("c1", "matrix_mark_t"));
        seedPending(migration);
        markRunning(V1);
        insertChangeRow(migration, 0, LedgerStates.FAILED, LedgerRunKind.APPLY, 1, 1);
        markDirty(V1);

        MigrationValidationResult problems = validate(context(migration));
        assertEquals(List.of(DIRTY_MIGRATION), codes(problems));
        assertTrue(problems.getProblems(DIRTY_MIGRATION).get(0).getRepairActions().contains(MARK_APPLIED),
                "D8: DIRTY_MIGRATION exposes the gate's MARK_APPLIED");

        engine.repair(MigrationRepairRequest.of(MARK_APPLIED, V1).withConfirmation(),
                context(migration));

        assertEquals(LedgerStates.SUCCEEDED, history(V1).getState());
        assertEquals(Boolean.TRUE, history(V1).getFake());
        assertTrue(validate(context(migration)).isClean());
    }

    @Test
    void testInfoCarriesTheSameActionsAsValidateAndClearsThemAfterRepair() {
        DbMigrationModel migration = migration(V1, createTable("c1", "matrix_info_t"));
        seedPending(migration);
        markRunning(V1);
        insertChangeRow(migration, 0, LedgerStates.FAILED, LedgerRunKind.APPLY, 1, 1);
        markFailed(V1);

        MigrationValidationResult problems = validate(context(migration));
        MigrationInfoResult info = info(context(migration));

        assertEquals(FAILED, info.getState(V1));
        assertEquals(problems.getProblems(FAILED_MIGRATION).get(0).getRepairActions(),
                info.getEntry(V1).getRepairActions(),
                "info and validate share the single decision table");
        assertTrue(problems.toText().contains("actions=[RESUME"),
                "the validate text carries the actions: " + problems.toText());
        assertEquals(List.of("RESUME", "MARK_APPLIED", "REMOVE_FAILED"),
                validateJsonActions(problems), "the validate JSON carries the actions");
        assertEquals(List.of("RESUME", "MARK_APPLIED", "REMOVE_FAILED"),
                infoJsonActions(info, V1), "the info JSON carries the same actions");

        engine.repair(MigrationRepairRequest.of(RESUME, V1), context(migration));

        MigrationInfoResult after = info(context(migration));
        assertEquals(APPLIED, after.getState(V1));
        assertEquals(List.of(), after.getEntry(V1).getRepairActions(),
                "an applied row exposes no repair action");
    }

    // ------------------------------------------------------------------
    // unrepairable codes: no action, and the obvious action is rejected
    // ------------------------------------------------------------------

    @Test
    void testMissingMigrationHasNoAction() {
        seedHistory("V9.0.0__gone", LedgerStates.SUCCEEDED, 1, 1, "checksum",
                MigrationChecksumAlgorithms.currentVersion());

        MigrationValidationResult result = validate(context());

        assertEquals(List.of(MISSING_MIGRATION), codes(result));
        assertEquals(List.of(), result.getProblems(MISSING_MIGRATION).get(0).getRepairActions(),
                "D8: restore the migration file, there is no repair action");
    }

    @Test
    void testUnsupportedChecksumVersionHasNoActionAndAlignRejects() {
        DbMigrationModel migration = migration(V1, createTable("c1", "matrix_unsupported_t"));
        seedHistory(V1, LedgerStates.SUCCEEDED, 1, 1, "stale", "V9");

        MigrationValidationResult result = validate(context(migration));

        assertEquals(List.of(UNSUPPORTED_CHECKSUM_VERSION), codes(result));
        assertEquals(List.of(),
                result.getProblems(UNSUPPORTED_CHECKSUM_VERSION).get(0).getRepairActions());
        NopException error = assertThrows(NopException.class, () -> engine.repair(
                MigrationRepairRequest.of(ALIGN_CHECKSUM, V1).withConfirmation(), context(migration)));
        assertEquals(ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE.getErrorCode(), error.getErrorCode());
    }

    @Test
    void testChecksumUnknownHasNoActionAndAlignRejects() {
        DbMigrationModel migration = migration(V1, createTable("c1", "matrix_legacy_t"));
        seedHistory(V1, LedgerStates.SUCCEEDED, 1, 1, "stale", LedgerChecksumVersions.LEGACY_UNKNOWN);

        MigrationValidationResult result = validate(context(migration));

        assertEquals(List.of(CHECKSUM_UNKNOWN), codes(result));
        assertEquals(List.of(), result.getProblems(CHECKSUM_UNKNOWN).get(0).getRepairActions());
        NopException error = assertThrows(NopException.class, () -> engine.repair(
                MigrationRepairRequest.of(ALIGN_CHECKSUM, V1).withConfirmation(), context(migration)));
        assertEquals(ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE.getErrorCode(), error.getErrorCode());
    }

    @Test
    void testBaselineMismatchHasNoAction() {
        DbMigrationModel below = migration(V1, createTable("c1", "matrix_below_t"));
        DbMigrationModel atBaseline = migration(V2, createTable("c2", "matrix_at_t"));
        seedApplied(V1, below);
        seedBaseline(V2, atBaseline);

        MigrationValidationResult result = validate(context(below, atBaseline));

        assertEquals(List.of(BASELINE_MISMATCH), codes(result));
        assertEquals(List.of(), result.getProblems(BASELINE_MISMATCH).get(0).getRepairActions());
    }

    @Test
    void testOutOfOrderHasNoAction() {
        DbMigrationModel appliedHigher = migration(V2, createTable("c2", "matrix_higher_t"));
        seedApplied(V2, appliedHigher);
        DbMigrationModel pendingLower = migration(V1, createTable("c1", "matrix_lower_t"));

        MigrationValidationResult result = validate(context(pendingLower, appliedHigher));

        assertEquals(List.of(OUT_OF_ORDER), codes(result));
        assertEquals(List.of(), result.getProblems(OUT_OF_ORDER).get(0).getRepairActions());
    }

    @Test
    void testDuplicateVersionHasNoAction() {
        DbMigrationModel duplicate = migration("V3.0.0__dup", createTable("c3", "matrix_dup_t"));
        DbMigrationModel duplicateAgain = migration("V3.0.0__dup", createTable("c4", "matrix_dup2_t"));

        MigrationValidationResult result = validate(context(duplicate, duplicateAgain));

        assertEquals(List.of(DUPLICATE_VERSION), codes(result));
        assertEquals(List.of(), result.getProblems(DUPLICATE_VERSION).get(0).getRepairActions());
    }

    @Test
    void testRollbackImpossibleHasNoAction() {
        DbMigrationModel drop = migration("V4.0.0__drop", dropTable("c5", "matrix_drop_t"));
        seedApplied("V4.0.0__drop", drop);

        MigrationValidationResult result = validate(context(drop));

        assertEquals(List.of(ROLLBACK_IMPOSSIBLE), codes(result));
        assertEquals(List.of(), result.getProblems(ROLLBACK_IMPOSSIBLE).get(0).getRepairActions());
    }

    @Test
    void testLedgerSchemaMismatchPointsOnlyToUpgradeLedger() {
        executeSql("ALTER TABLE nop_db_migration_history ADD COLUMN extra_col VARCHAR(10)");

        MigrationValidationResult result = validate(context());

        assertEquals(List.of(LEDGER_SCHEMA_MISMATCH), codes(result));
        MigrationProblem problem = result.getProblems(LEDGER_SCHEMA_MISMATCH).get(0);
        assertEquals(List.of(), problem.getRepairActions(),
                "D8: a ledger schema mismatch is not a repair action");
        assertTrue(problem.getDetail().toLowerCase().contains("upgrade"),
                "the detail names the explicit upgrade path: " + problem.getDetail());
    }

    // ------------------------------------------------------------------
    // the action vocabulary is unique
    // ------------------------------------------------------------------

    @Test
    void testActionVocabularyIsUnique() {
        assertEquals(5, RepairOption.Kind.values().length);
        Set<String> actionNames = new HashSet<>();
        for (RepairOption.Kind kind : RepairOption.Kind.values()) {
            actionNames.add(kind.name());
        }

        // no second action enum hides in the repair / diagnostics surface
        for (Class<?> type : repairSurface()) {
            for (Class<?> nested : type.getDeclaredClasses()) {
                if (!nested.isEnum() || nested == RepairOption.Kind.class) {
                    continue;
                }
                for (Object constant : nested.getEnumConstants()) {
                    assertFalse(actionNames.contains(((Enum<?>) constant).name()),
                            "a second action enum: " + nested + "." + constant);
                }
            }
        }

        // the problem model and the options carry the one vocabulary, not strings
        assertTrue(isKindList(method("getRepairActions", MigrationProblem.class)),
                "MigrationProblem exposes List<RepairOption.Kind>");
        Field options = field("options", RepairOptions.class);
        assertTrue(isKindMap(options), "RepairOptions keys are RepairOption.Kind");
    }

    @Test
    void testUnknownActionTokenIsFixedNoSuchAction() {
        assertNull(MigrationRepairRequest.parseAction("NO_SUCH_ACTION"));
        for (RepairOption.Kind kind : RepairOption.Kind.values()) {
            assertEquals(kind, MigrationRepairRequest.parseAction(kind.name()));
            assertEquals(kind, MigrationRepairRequest.parseAction("--"
                    + kind.name().toLowerCase().replace('_', '-')));
        }
    }

    // ------------------------------------------------------------------
    // helpers: the classifier and the gate probe
    // ------------------------------------------------------------------

    private MigrationRepairActionClassifier classifier(MigrationContext context,
                                                        DbMigrationModel... migrations) {
        return classifier(context, new RecordingRecoveryGate(store, engine.getHandlerRegistry()));
    }

    private MigrationRepairActionClassifier classifier(MigrationContext context,
                                                        MigrationRecoveryGate gate) {
        List<DbMigrationModel> resolved = engine.resolveMigrations(context);
        MigrationLedgerSnapshot snapshot = MigrationLedgerSnapshot.read(store, resolved, context);
        return new MigrationRepairActionClassifier(snapshot, gate, context);
    }

    private static List<RepairOption.Kind> expectedGateActions(RepairOptions options,
                                                                Set<RepairOption.Kind> allowed) {
        List<RepairOption.Kind> expected = new ArrayList<>();
        for (RepairOption option : options.all()) {
            if (allowed.contains(option.getKind()) && option.getAvailability() != UNAVAILABLE) {
                expected.add(option.getKind());
            }
        }
        return expected;
    }

    private static final class RecordingRecoveryGate extends MigrationRecoveryGate {
        private final List<String> ledgerOptionCalls = new ArrayList<>();
        private RepairOptions lastOptions;

        RecordingRecoveryGate(MigrationLedgerStore store, MigrationHandlerRegistry handlers) {
            super(store, handlers);
        }

        @Override
        public RepairOptions ledgerOptions(MigrationLedgerResidue residue) {
            ledgerOptionCalls.add(residue.getVersion());
            lastOptions = super.ledgerOptions(residue);
            return lastOptions;
        }
    }

    // ------------------------------------------------------------------
    // helpers: ledger fixtures
    // ------------------------------------------------------------------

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

    private void seed(String version, String state, DbMigrationModel migration) {
        NopDbMigrationHistory row = history(version, state);
        if (migration != null) {
            row.setChecksum(MigrationChecksumAlgorithms.checksum(
                    MigrationChecksumAlgorithms.currentVersion(), migration));
        }
        row.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        store.insertHistoryIfAbsent(row);
    }

    private void seedApplied(String version, DbMigrationModel migration) {
        seed(version, LedgerStates.SUCCEEDED, migration);
    }

    private void seedBaseline(String version, DbMigrationModel migration) {
        NopDbMigrationHistory row = history(version, LedgerStates.MARKED_RAN);
        row.setBaseline(Boolean.TRUE);
        row.setType("BASELINE");
        store.insertHistoryIfAbsent(row);
    }

    private void seedHistory(String version, String state, int attempt, int applyAttempt,
                             String checksum, String checksumVersion) {
        NopDbMigrationHistory row = history(version, state);
        row.setAttempt(attempt);
        row.setApplyAttempt(applyAttempt);
        row.setChecksum(checksum);
        row.setChecksumVersion(checksumVersion);
        store.insertHistoryIfAbsent(row);
    }

    private void seedPending(DbMigrationModel migration) {
        NopDbMigrationHistory row = history(migration.getVersion(), LedgerStates.PENDING);
        row.setChecksum(MigrationChecksumAlgorithms.checksum(
                MigrationChecksumAlgorithms.currentVersion(), migration));
        row.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        store.insertHistoryIfAbsent(row);
    }

    private void markRunning(String version) {
        store.beginApply(version, LedgerStates.PENDING, 0, false, Map.of());
    }

    private void markDirty(String version) {
        NopDbMigrationHistory row = history(version);
        store.finishApply(version, row.getAttempt(), LedgerStates.DIRTY, 0L, "test", "constructed dirty");
    }

    private void markFailed(String version) {
        NopDbMigrationHistory row = history(version);
        store.finishApply(version, row.getAttempt(), LedgerStates.FAILED, 0L, "test", "constructed failed");
    }

    private NopDbMigrationHistory history(String version) {
        return store.loadHistory(version);
    }

    private NopDbMigrationChange insertChangeRow(DbMigrationModel migration, int order, String state,
                                                 LedgerRunKind runKind, int attempt, int applyAttempt) {
        DbChangeModel modelChange = migration.getChangeset().get(order);
        NopDbMigrationChange row = store.getLedgerModel().newChangeEntity();
        row.setVersion(migration.getVersion());
        row.setAttempt(attempt);
        row.setChangeId(modelChange.getId());
        row.setRunKind(runKind.name());
        row.setApplyAttempt(applyAttempt);
        row.setChangeOrder(order);
        row.setChangeType(modelChange.getType());
        row.setState(state);
        row.setChecksum(MigrationChecksumAlgorithms.changeChecksum(
                MigrationChecksumAlgorithms.currentVersion(), modelChange));
        row.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        row.setInstalledOn(LocalDateTime.now());
        store.insertChange(row);
        return row;
    }

    // ------------------------------------------------------------------
    // helpers: commands and models
    // ------------------------------------------------------------------

    private MigrationValidationResult validate(MigrationContext context) {
        return engine.validate(context);
    }

    private MigrationInfoResult info(MigrationContext context) {
        return engine.info(context);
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
        return context;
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
        change.setColumns(List.of(column));
        return change;
    }

    private DropTableChange dropTable(String id, String tableName) {
        DropTableChange change = new DropTableChange();
        change.setId(id);
        change.setType("dropTable");
        change.setName(tableName);
        return change;
    }

    private static List<MigrationProblemCode> codes(MigrationValidationResult result) {
        List<MigrationProblemCode> codes = new ArrayList<>();
        for (MigrationProblem problem : result.getProblems()) {
            codes.add(problem.getCode());
        }
        return codes;
    }

    private static List<String> validateJsonActions(MigrationValidationResult result) {
        Map<String, Object> json = JsonTool.parseMap(result.toJson());
        List<Map<String, Object>> problems = (List<Map<String, Object>>) json.get("problems");
        return (List<String>) problems.get(0).get("repairActions");
    }

    private static List<String> infoJsonActions(MigrationInfoResult result, String version) {
        List<Map<String, Object>> entries = (List<Map<String, Object>>) JsonTool.parse(result.toJson());
        for (Map<String, Object> entry : entries) {
            if (version.equals(entry.get("version"))) {
                return (List<String>) entry.get("repairActions");
            }
        }
        throw new AssertionError("no info entry for " + version);
    }

    // ------------------------------------------------------------------
    // helpers: reflection over the repair surface
    // ------------------------------------------------------------------

    private static List<Class<?>> repairSurface() {
        return List.of(RepairOption.class, RepairOptions.class, MigrationRepairRequest.class,
                MigrationRepairResult.class, MigrationProblem.class, MigrationProblemCode.class,
                MigrationRecoveryGate.class, MigrationRecoveryClassifier.class,
                MigrationRecoveryDecision.class, MigrationValidator.class,
                MigrationRepairActionClassifier.class);
    }

    private static java.lang.reflect.Method method(String name, Class<?> type) {
        try {
            return type.getDeclaredMethod(name);
        } catch (NoSuchMethodException e) {
            throw new AssertionError(e);
        }
    }

    private static Field field(String name, Class<?> type) {
        try {
            return type.getDeclaredField(name);
        } catch (NoSuchFieldException e) {
            throw new AssertionError(e);
        }
    }

    private static boolean isKindList(java.lang.reflect.Method method) {
        if (!(method.getGenericReturnType() instanceof ParameterizedType parameterized)) {
            return false;
        }
        if (parameterized.getActualTypeArguments().length != 1
                || parameterized.getActualTypeArguments()[0] != RepairOption.Kind.class) {
            return false;
        }
        return method.getReturnType() == List.class;
    }

    private static boolean isKindMap(Field field) {
        if (!(field.getGenericType() instanceof ParameterizedType parameterized)) {
            return false;
        }
        return parameterized.getActualTypeArguments().length == 2
                && parameterized.getActualTypeArguments()[0] == RepairOption.Kind.class
                && parameterized.getActualTypeArguments()[1] == RepairOption.class
                && field.getType() == Map.class;
    }
}
