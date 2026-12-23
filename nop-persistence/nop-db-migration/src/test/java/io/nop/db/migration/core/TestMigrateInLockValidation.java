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
import io.nop.dao.dialect.IDialect;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.DbMigrationErrors;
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
import io.nop.db.migration.model.DropTableChange;
import io.nop.db.migration.model.TableExistsPrecondition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LEDGER_UPGRADE_INCOMPLETE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_MIGRATION_DIRTY;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_VALIDATION_FAILED;
import static io.nop.db.migration.core.MigrationProblemCode.BASELINE_MISMATCH;
import static io.nop.db.migration.core.MigrationProblemCode.CHECKSUM_MISMATCH;
import static io.nop.db.migration.core.MigrationProblemCode.DUPLICATE_VERSION;
import static io.nop.db.migration.core.MigrationProblemCode.OUT_OF_ORDER;
import static io.nop.db.migration.core.MigrationProblemCode.ROLLBACK_IMPOSSIBLE;
import static io.nop.db.migration.core.MigrationProblemCode.UNSUPPORTED_CHECKSUM_VERSION;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The in-lock validate precheck of {@code migrate} (plan Phase 1b, D3):
 *
 * <ul>
 *   <li>the pinned command order (lock → upgrade gate → resolve → bootstrap → residual scan
 *       → precheck → execute) with an order probe,</li>
 *   <li>the error priority of the stages, including the F5 exception (a model failure still
 *       bootstraps and scans; a residue blocks first),</li>
 *   <li>the F14 blocking set: pending/selected versions and global codes block, an ERROR on
 *       an already applied version outside the selection set is a diagnostic,</li>
 *   <li>zero execution and zero seed rows for every blocking case,</li>
 *   <li>the intentional behavior change: {@code validateChecksum=false} can not bypass the
 *       command-level precheck.</li>
 * </ul>
 */
class TestMigrateInLockValidation extends AbstractMigrationTestCase {

    private static final String QS = "default";
    private static final String V1 = "V1.0.0__create_user";
    private static final String V2 = "V2.0.0__create_order";
    private static final String V3 = "V3.0.0__create_item";
    private static final String R1 = "R__view";

    private RecordingEngine engine;
    private MigrationLedgerStore store;

    @BeforeEach
    @Override
    protected void setUp() throws Exception {
        super.setUp();
        engine = new RecordingEngine();
        store = new MigrationLedgerStore(jdbcTemplate, QS);
    }

    // ------------------------------------------------------------------
    // command order and error priority
    // ------------------------------------------------------------------

    @Test
    void testOrderSkeletonLockUpgradeResolveBootstrapRecoveryPrecheckExecute() {
        bootstrapLedger();
        // an applied legacy-checksum row makes the execution loop observable: prepareUnit
        // warns (the execution probe) and returns without executing a statement
        NopDbMigrationHistory row = history(V1, LedgerStates.SUCCEEDED);
        row.setChecksumVersion("LEGACY_UNKNOWN");
        row.setChecksum("legacy-value");
        store.insertHistoryIfAbsent(row);

        engine.migrate(context(migration(V1, createTable("c1", "t_order_probe"))));

        assertEquals(List.of("lock", "upgrade-gate", "resolve", "bootstrap",
                "recovery-scan", "validate", "execute"), engine.calls,
                "the pinned F5 order: lock, read-only upgrade gate, resolve, bootstrap, "
                        + "residual recovery, validate precheck, execution");
    }

    @Test
    void testLockFailureStopsBeforeTheUpgradeGate() {
        engine.failLock = true;

        NopException error = assertThrows(NopException.class, () -> engine.migrate(
                context(migration(V1, createTable("c1", "t_lock")))));

        assertEquals(ERR_DB_MIGRATION_LOCK_FAILED.getErrorCode(), error.getErrorCode());
        assertEquals(List.of("lock"), engine.calls, "the lock is the first stage and nothing follows it");
        assertFalse(tableExists("t_lock"));
    }

    @Test
    void testUpgradeGateOutranksModelResolution() {
        LedgerUpgradeMarkerStore marker = new LedgerUpgradeMarkerStore(jdbcTemplate, QS,
                MigrationLedgerModel.load());
        marker.ensureTable(dialect);
        marker.insert("V1_A", "nop_db_migration_history");

        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(context(invalidModel(V1))));

        assertEquals(ERR_DB_MIGRATION_LEDGER_UPGRADE_INCOMPLETE.getErrorCode(), error.getErrorCode());
        assertEquals(List.of("lock", "upgrade-gate"), engine.calls,
                "an incomplete upgrade rejects before the model is even resolved");
    }

    @Test
    void testModelFailureOutranksBootstrapFailure() {
        engine.bootstrapFailure = new IllegalStateException("bootstrap-probe");

        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(context(invalidModel(V1))));

        assertEquals(ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID.getErrorCode(), error.getErrorCode());
        assertTrue(Arrays.stream(error.getSuppressed())
                        .anyMatch(suppressed -> "bootstrap-probe".equals(suppressed.getMessage())),
                "the bootstrap failure is suppressed, not the primary error");
        assertEquals(List.of("lock", "upgrade-gate", "resolve", "bootstrap"), engine.calls,
                "a model failure still bootstraps (F5 exception) but never scans");
    }

    @Test
    void testBootstrapFailureStopsBeforeTheResidualScan() {
        engine.bootstrapFailure = new IllegalStateException("bootstrap-probe");

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> engine.migrate(context(migration(V1, createTable("c1", "t_boot")))));

        assertEquals("bootstrap-probe", error.getMessage());
        assertEquals(List.of("lock", "upgrade-gate", "resolve", "bootstrap"), engine.calls);
        assertFalse(engine.calls.contains("recovery-scan"));
    }

    @Test
    void testDirtyResidueOutranksThePrecheck() {
        bootstrapLedger();
        seed(V2, LedgerStates.DIRTY, null);

        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(context(migration(V1, createTable("c1", "t_blocked")))));

        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), error.getErrorCode());
        assertFalse(engine.calls.contains("validate"), "the recovery gate blocks before the precheck");
        assertFalse(tableExists("t_blocked"));
        assertNull(store.loadHistory(V1), "no seed row is written");
    }

    @Test
    void testModelFailureWithResidueIsSuppressedByTheResidueBlock() {
        bootstrapLedger();
        seed(V2, LedgerStates.DIRTY, null);

        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(context(invalidModel(V1))));

        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), error.getErrorCode(),
                "a read-only model scan failure never weakens the blocking conclusion (F2)");
        assertTrue(Arrays.stream(error.getSuppressed()).anyMatch(suppressed ->
                        suppressed instanceof NopException && ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID
                                .getErrorCode().equals(((NopException) suppressed).getErrorCode())),
                "the model failure is kept as an enrichment failure");
    }

    // ------------------------------------------------------------------
    // F14: blocking set
    // ------------------------------------------------------------------

    @Test
    void testPendingOutOfOrderUnderFailBlocksWithZeroExecution() {
        bootstrapLedger();
        DbMigrationModel higher = migration(V2, createTable("c2", "t_order"));
        seedApplied(V2, higher);
        DbMigrationModel lower = migration(V1, createTable("c1", "t_user"));

        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(context(lower, higher)));

        assertEquals(ERR_DB_MIGRATION_VALIDATION_FAILED.getErrorCode(), error.getErrorCode());
        assertTrue(String.valueOf(error.getParam(DbMigrationErrors.ARG_PROBLEM_CODES))
                .contains(OUT_OF_ORDER.name()), "OUT_OF_ORDER is one entry of the aggregated codes");
        assertFalse(tableExists("t_user"), "a blocking precheck executes nothing");
        assertNull(store.loadHistory(V1), "a blocking precheck writes no seed row");
    }

    @Test
    void testDuplicateVersionBlocksWithZeroExecution() {
        DbMigrationModel first = migration(V1, createTable("c1", "t_dup_a"));
        DbMigrationModel second = migration(V1, createTable("c2", "t_dup_b"));

        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(context(first, second)));

        assertEquals(ERR_DB_MIGRATION_VALIDATION_FAILED.getErrorCode(), error.getErrorCode());
        assertTrue(String.valueOf(error.getParam(DbMigrationErrors.ARG_PROBLEM_CODES))
                .contains(DUPLICATE_VERSION.name()));
        assertFalse(tableExists("t_dup_a"));
        assertFalse(tableExists("t_dup_b"));
        assertNull(store.loadHistory(V1));
    }

    @Test
    void testBaselineMismatchBlocksWithZeroExecution() {
        bootstrapLedger();
        DbMigrationModel below = migration(V1, createTable("c1", "t_below"));
        DbMigrationModel atBaseline = migration(V2, createTable("c2", "t_base"));
        DbMigrationModel after = migration(V3, createTable("c3", "t_after"));
        seedApplied(V1, below);
        // the baseline row is seeded through the ledger store directly: the baseline command
        // belongs to the next phase and this phase must be provable without it
        seedBaseline(V2, atBaseline);

        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(context(below, atBaseline, after)));

        assertEquals(ERR_DB_MIGRATION_VALIDATION_FAILED.getErrorCode(), error.getErrorCode());
        assertTrue(String.valueOf(error.getParam(DbMigrationErrors.ARG_PROBLEM_CODES))
                .contains(BASELINE_MISMATCH.name()));
        assertFalse(tableExists("t_after"));
        assertNull(store.loadHistory(V3), "the pending version is never seeded");
    }

    @Test
    void testAppliedChecksumDriftIsADiagnosticNotABlock() {
        bootstrapLedger();
        DbMigrationModel higher = migration(V2, createTable("c2", "t_order"));
        seedApplied(V2, higher);
        // the file changed after it was applied: an ERROR on an applied, non-selected version
        mutation(higher).getChangeset().add(createTable("c3", "t_extra"));
        DbMigrationModel lower = migration(V1, createTable("c1", "t_user"));
        MigrationContext context = context(lower, higher);
        context.setOutOfOrderPolicy(MigrationOutOfOrderPolicy.EXECUTE);
        context.setValidateChecksum(false);

        MigrationResult result = engine.migrate(context);

        assertTrue(result.isSuccess(), "an applied checksum drift must not block pending work");
        assertTrue(tableExists("t_user"), "the pending lower version executes");
        assertEquals(1, result.getRecords().size());
        assertEquals(V1, result.getRecords().get(0).getVersion());
        assertNotNull(result.getPrecheck());
        assertFalse(result.getPrecheck().getProblems(CHECKSUM_MISMATCH).isEmpty(),
                "the drift is still judged");
        assertTrue(diagnosticCodes(result).contains(CHECKSUM_MISMATCH),
                "the drift is returned as a diagnostic of the result");
    }

    @Test
    void testWarnOnlyProblemsDoNotBlockMigrate() {
        bootstrapLedger();
        DbMigrationModel applied = migration(V1, dropTable("c1", "t_drop"));
        seedApplied(V1, applied);
        DbMigrationModel pending = migration(V2, createTable("c2", "t_item"));

        MigrationResult result = engine.migrate(context(applied, pending));

        assertTrue(result.isSuccess());
        assertTrue(tableExists("t_item"));
        assertTrue(diagnosticCodes(result).contains(ROLLBACK_IMPOSSIBLE),
                "a WARN problem is reported and does not block");
    }

    @Test
    void testOutOfOrderUnderIgnoreIsWarnOnly() {
        bootstrapLedger();
        DbMigrationModel higher = migration(V2, createTable("c2", "t_order"));
        seedApplied(V2, higher);
        DbMigrationModel lower = migration(V1, createTable("c1", "t_user"));
        MigrationContext context = context(lower, higher);
        context.setOutOfOrderPolicy(MigrationOutOfOrderPolicy.IGNORE);

        MigrationResult result = engine.migrate(context);

        assertTrue(result.isSuccess(), "ignore only warns, so the command is not blocked");
        assertTrue(diagnosticCodes(result).contains(OUT_OF_ORDER));
        assertEquals(MigrationProblem.Severity.WARN,
                result.getPrecheck().getProblems(OUT_OF_ORDER).get(0).getSeverity());
    }

    // ------------------------------------------------------------------
    // the intentional behavior change: validateChecksum can not bypass the precheck
    // ------------------------------------------------------------------

    @Test
    void testValidateChecksumFalseCannotBypassTheBlockingChecksumPrecheck() {
        bootstrapLedger();
        DbMigrationModel repeatable = migration(R1, createTable("c1", "t_view"));
        NopDbMigrationHistory row = history(R1, LedgerStates.SUCCEEDED);
        row.setChecksumVersion("V99");
        row.setChecksum("whatever");
        store.insertHistoryIfAbsent(row);
        MigrationContext context = context(repeatable);
        context.setValidateChecksum(false);

        NopException error = assertThrows(NopException.class, () -> engine.migrate(context));

        assertEquals(ERR_DB_MIGRATION_VALIDATION_FAILED.getErrorCode(), error.getErrorCode(),
                "the command-level precheck does not consult validateChecksum");
        assertTrue(String.valueOf(error.getParam(DbMigrationErrors.ARG_PROBLEM_CODES))
                .contains(UNSUPPORTED_CHECKSUM_VERSION.name()));
        assertFalse(tableExists("t_view"), "nothing executes");
    }

    // ------------------------------------------------------------------
    // wiring: both commands use the single judge
    // ------------------------------------------------------------------

    @Test
    void testMigrateAndValidateUseTheSameJudge() {
        engine.validate(context());
        assertTrue(engine.calls.contains("validate"),
                "the validate command constructs the single judge");

        engine.calls.clear();
        engine.migrate(context());
        assertTrue(engine.calls.contains("validate"),
                "the migrate precheck constructs the same judge, not a second classifier");
    }

    // ------------------------------------------------------------------
    // recording engine
    // ------------------------------------------------------------------

    /**
     * Records the stages of the command and can fail the lock or the bootstrap on demand.
     * The probes are the production seams: the recorded validator is the one that runs.
     */
    static class RecordingEngine extends MigrationEngine {
        final List<String> calls = new ArrayList<>();
        boolean failLock;
        RuntimeException bootstrapFailure;

        @Override
        protected IMigrationLock newCommandLock(MigrationContext context) {
            calls.add("lock");
            if (failLock) {
                throw new NopException(ERR_DB_MIGRATION_LOCK_FAILED);
            }
            return super.newCommandLock(context);
        }

        @Override
        protected void checkLedgerUpgradeGate(MigrationContext context) {
            calls.add("upgrade-gate");
            super.checkLedgerUpgradeGate(context);
        }

        @Override
        List<DbMigrationModel> resolveMigrations(MigrationContext context) {
            calls.add("resolve");
            return super.resolveMigrations(context);
        }

        @Override
        protected void bootstrapLedger(MigrationHistoryManager historyManager, IDialect dialect) {
            calls.add("bootstrap");
            if (bootstrapFailure != null) {
                throw bootstrapFailure;
            }
            super.bootstrapLedger(historyManager, dialect);
        }

        @Override
        protected MigrationRecoveryGate newRecoveryGate(MigrationLedgerStore store,
                                                        MigrationCommandSession session) {
            calls.add("recovery-scan");
            return super.newRecoveryGate(store, session);
        }

        @Override
        protected MigrationValidator newValidator(MigrationContext context, IDialect dialect,
                                                   MigrationLedgerSnapshot snapshot,
                                                   MigrationRecoveryGate recoveryGate) {
            calls.add("validate");
            return super.newValidator(context, dialect, snapshot, recoveryGate);
        }

        @Override
        protected void warnLegacyChecksum(String version, String checksumVersion) {
            calls.add("execute");
            super.warnLegacyChecksum(version, checksumVersion);
        }
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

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

    private DbMigrationModel migration(String version, DbChangeModel... changes) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("migration " + version);
        migration.setChangeset(new ArrayList<>(Arrays.asList(changes)));
        return migration;
    }

    /**
     * A model the command entry rejects: a precondition without an id.
     */
    private DbMigrationModel invalidModel(String version) {
        DbMigrationModel migration = migration(version, createTable("c1", "t_invalid"));
        TableExistsPrecondition precondition = new TableExistsPrecondition();
        precondition.setTableName("t_invalid");
        migration.setPreconditions(new ArrayList<>(List.of(precondition)));
        return migration;
    }

    /** The same migration object, deliberately mutated: it stands for a changed migration file. */
    private static DbMigrationModel mutation(DbMigrationModel migration) {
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

    private DropTableChange dropTable(String id, String tableName) {
        DropTableChange change = new DropTableChange();
        change.setId(id);
        change.setType("dropTable");
        change.setName(tableName);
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
        row.setChecksum(migration == null ? null : MigrationChecksumAlgorithms.checksum(
                MigrationChecksumAlgorithms.currentVersion(), migration));
        row.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        store.insertHistoryIfAbsent(row);
    }

    private static List<MigrationProblemCode> diagnosticCodes(MigrationResult result) {
        List<MigrationProblemCode> codes = new ArrayList<>();
        for (MigrationDiagnostic diagnostic : result.getDiagnostics()) {
            if (diagnostic.getCode() != null && !codes.contains(diagnostic.getCode())) {
                codes.add(diagnostic.getCode());
            }
        }
        return codes;
    }
}
