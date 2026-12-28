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
import io.nop.core.lang.sql.SQL;
import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dataset.IDataRow;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.DbMigrationErrors;
import io.nop.db.migration.api.IMigrationRenderer;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationChecksumAlgorithms;
import io.nop.db.migration.ledger.MigrationLedgerModel;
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
import java.util.Map;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_DIALECT_UNSUPPORTED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_UNKNOWN_LEDGER_STATE;
import static io.nop.db.migration.core.MigrationProblemCode.BASELINE_MISMATCH;
import static io.nop.db.migration.core.MigrationProblemCode.CHECKSUM_MISMATCH;
import static io.nop.db.migration.core.MigrationProblemCode.CHECKSUM_UNKNOWN;
import static io.nop.db.migration.core.MigrationProblemCode.DIALECT_UNSUPPORTED;
import static io.nop.db.migration.core.MigrationProblemCode.DIRTY_MIGRATION;
import static io.nop.db.migration.core.MigrationProblemCode.DUPLICATE_VERSION;
import static io.nop.db.migration.core.MigrationProblemCode.EXISTING_SCHEMA_WITHOUT_LEDGER;
import static io.nop.db.migration.core.MigrationProblemCode.FAILED_MIGRATION;
import static io.nop.db.migration.core.MigrationProblemCode.LEDGER_SCHEMA_MISMATCH;
import static io.nop.db.migration.core.MigrationProblemCode.MISSING_MIGRATION;
import static io.nop.db.migration.core.MigrationProblemCode.OUT_OF_ORDER;
import static io.nop.db.migration.core.MigrationProblemCode.ROLLBACK_IMPOSSIBLE;
import static io.nop.db.migration.core.MigrationProblemCode.SOURCE_FINGERPRINT_MISMATCH;
import static io.nop.db.migration.core.MigrationProblemCode.RUNNING_MIGRATION;
import static io.nop.db.migration.core.MigrationProblemCode.UNSUPPORTED_CHECKSUM_VERSION;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The validate problem vocabulary, the single judge and the read-only command (plan D1/D2,
 * design 04 §7.1). Every problem code of the D1 table has a named positive case and its
 * exemptions have a negative case; the output shapes and the read-only guarantee are pinned
 * here as well.
 */
class TestMigrationValidate extends AbstractMigrationTestCase {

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
    // the vocabulary itself
    // ------------------------------------------------------------------

    @Test
    void testVocabularyHasTheThirteenDesignCodesPlusTheExtensionInPriorityOrder() {
        List<MigrationProblemCode> codes = MigrationProblemCode.ordered();

        assertEquals(15, codes.size(), "13 design codes plus the non-design extension plus the v3 source fingerprint code");
        assertEquals(List.of(
                RUNNING_MIGRATION, DIRTY_MIGRATION, FAILED_MIGRATION,
                CHECKSUM_MISMATCH, UNSUPPORTED_CHECKSUM_VERSION, CHECKSUM_UNKNOWN,
                MISSING_MIGRATION, DUPLICATE_VERSION, OUT_OF_ORDER, DIALECT_UNSUPPORTED,
                LEDGER_SCHEMA_MISMATCH, EXISTING_SCHEMA_WITHOUT_LEDGER, BASELINE_MISMATCH,
                ROLLBACK_IMPOSSIBLE, SOURCE_FINGERPRINT_MISMATCH), codes,
                "the declaration order is the single priority order (state, checksum, other)");
        assertEquals(MigrationProblem.Severity.WARN, CHECKSUM_UNKNOWN.getSeverity(),
                "CHECKSUM_UNKNOWN is the non-design extension and only warns");
        assertEquals(MigrationProblem.Severity.WARN, EXISTING_SCHEMA_WITHOUT_LEDGER.getSeverity());
        assertEquals(MigrationProblem.Severity.WARN, ROLLBACK_IMPOSSIBLE.getSeverity());
        for (MigrationProblemCode code : codes) {
            if (code != OUT_OF_ORDER && code != CHECKSUM_UNKNOWN
                    && code != EXISTING_SCHEMA_WITHOUT_LEDGER && code != ROLLBACK_IMPOSSIBLE) {
                assertEquals(MigrationProblem.Severity.ERROR, code.getSeverity(), code.name());
            }
            assertNotNull(code.getMessage(), code.name());
        }
    }

    // ------------------------------------------------------------------
    // state problems
    // ------------------------------------------------------------------

    @Test
    void testRunningMigrationIsReported() {
        bootstrapLedger();
        DbMigrationModel first = migration(V1, createTable("c1", "t_user"));
        DbMigrationModel second = migration(V2, createTable("c2", "t_order"));
        seed(V1, LedgerStates.RUNNING, first);
        seed(V2, LedgerStates.ROLLING_BACK, second);

        MigrationValidationResult result = validate(context(first, second));

        assertEquals(List.of(RUNNING_MIGRATION), codesOf(result, V1));
        assertEquals(List.of(RUNNING_MIGRATION), codesOf(result, V2),
                "ROLLING_BACK is a running residue too");
        assertEquals(MigrationProblem.Severity.ERROR, result.getProblems(RUNNING_MIGRATION).get(0).getSeverity());
        for (MigrationProblem problem : result.getProblems(RUNNING_MIGRATION)) {
            assertEquals(List.of(), problem.getRepairActions(),
                    "an unproven RUNNING residue exposes no action (D8: RESUME only when the "
                            + "decision table proves it safe)");
        }
    }

    @Test
    void testDirtyMigrationIsReported() {
        bootstrapLedger();
        DbMigrationModel migration = migration(V1, createTable("c1", "t_user"));
        seed(V1, LedgerStates.DIRTY, migration);

        MigrationValidationResult result = validate(context(migration));

        assertEquals(List.of(DIRTY_MIGRATION), codesOf(result, V1));
        assertTrue(result.getProblems(DIRTY_MIGRATION).get(0).getRepairActions()
                .contains(RepairOption.Kind.MARK_APPLIED));
    }

    @Test
    void testFailedMigrationIsReported() {
        bootstrapLedger();
        DbMigrationModel migration = migration(V1, createTable("c1", "t_user"));
        seed(V1, LedgerStates.FAILED, migration);

        MigrationValidationResult result = validate(context(migration));

        assertEquals(List.of(FAILED_MIGRATION), codesOf(result, V1));
    }

    @Test
    void testCleanLedgerAndResolvedSetHasNoProblem() {
        bootstrapLedger();
        DbMigrationModel migration = migration(V1, createTable("c1", "t_user"));
        seedApplied(V1, migration);

        MigrationValidationResult result = validate(context(migration));

        assertTrue(result.isClean(), result.toText());
        assertEquals(0, result.getErrorCount());
        assertEquals(0, result.getWarningCount());
    }

    // ------------------------------------------------------------------
    // checksum problems
    // ------------------------------------------------------------------

    @Test
    void testChecksumMismatchIsReported() {
        bootstrapLedger();
        DbMigrationModel migration = migration(V1, createTable("c1", "t_user"));
        seedApplied(V1, migration);
        // the file changed after it was applied: same version, different content
        mutation(migration).getChangeset().add(createTable("c2", "t_extra"));

        MigrationValidationResult result = validate(context(migration));

        assertEquals(List.of(CHECKSUM_MISMATCH), codesOf(result, V1));
        assertTrue(result.getProblems(CHECKSUM_MISMATCH).get(0).getDetail().contains("checksumVersion=V2"));
    }

    @Test
    void testChecksumMismatchExemptions() {
        bootstrapLedger();
        DbMigrationModel pending = migration(V1, createTable("c1", "t_user"));
        seed(V1, LedgerStates.PENDING, pending);
        DbMigrationModel repeatable = migration(R1, createTable("c2", "t_view"));
        seedApplied(R1, repeatable);
        mutation(repeatable).getChangeset().add(createTable("c3", "t_other"));
        DbMigrationModel markedRan = migration(V2, createTable("c4", "t_order"));
        seedHistory(V2, LedgerStates.MARKED_RAN, markedRan, false);
        DbMigrationModel baseline = migration(V3, createTable("c5", "t_item"));
        seedBaseline(V3, baseline);
        mutation(baseline).getChangeset().add(createTable("c6", "t_extra"));

        MigrationValidationResult result = validate(context(pending, repeatable, markedRan, baseline));

        assertTrue(result.getProblems(CHECKSUM_MISMATCH).isEmpty(),
                "PENDING is not applied, a repeatable change is a rerun signal, MARKED_RAN and baseline "
                        + "were never executed: " + result.toText());
    }

    @Test
    void testUnsupportedChecksumVersionIsReported() {
        bootstrapLedger();
        DbMigrationModel migration = migration(V1, createTable("c1", "t_user"));
        NopDbMigrationHistory row = history(V1, LedgerStates.SUCCEEDED);
        row.setChecksumVersion("V99");
        row.setChecksum("whatever");
        store.insertHistoryIfAbsent(row);

        MigrationValidationResult result = validate(context(migration));

        assertEquals(List.of(UNSUPPORTED_CHECKSUM_VERSION), codesOf(result, V1));
    }

    @Test
    void testLegacyChecksumIsWarnedWithItsOwnCodeAndNeverCompared() {
        bootstrapLedger();
        DbMigrationModel migration = migration(V1, createTable("c1", "t_user"));
        NopDbMigrationHistory row = history(V1, LedgerStates.SUCCEEDED);
        row.setChecksumVersion("LEGACY_UNKNOWN");
        row.setChecksum("legacy-value");
        store.insertHistoryIfAbsent(row);

        MigrationValidationResult result = validate(context(migration));

        assertEquals(List.of(CHECKSUM_UNKNOWN), codesOf(result, V1),
                "a legacy checksum is its own WARN code, not UNSUPPORTED and not a mismatch");
        assertEquals(MigrationProblem.Severity.WARN, result.getProblems(CHECKSUM_UNKNOWN).get(0).getSeverity());
    }

    @Test
    void testMissingModelAndUnregisteredChecksumNeverProduceAChecksumMismatch() {
        bootstrapLedger();
        NopDbMigrationHistory row = history(V1, LedgerStates.SUCCEEDED);
        row.setChecksumVersion("V99");
        row.setChecksum("whatever");
        store.insertHistoryIfAbsent(row);

        MigrationValidationResult result = validate(context());

        assertEquals(List.of(UNSUPPORTED_CHECKSUM_VERSION, MISSING_MIGRATION), codesOf(result, V1),
                "the checksum class reports at most one code (the version problem), the missing "
                        + "model is a separate problem and no mismatch is ever computed");
        assertTrue(result.getProblems(CHECKSUM_MISMATCH).isEmpty());
    }

    @Test
    void testBaselineWithoutChecksumIsExemptFromChecksumProblems() {
        bootstrapLedger();
        NopDbMigrationHistory row = history(V1, LedgerStates.MARKED_RAN);
        row.setBaseline(Boolean.TRUE);
        row.setType("BASELINE");
        row.setChecksumVersion(null);
        row.setChecksum(null);
        store.insertHistoryIfAbsent(row);

        MigrationValidationResult result = validate(context());

        assertTrue(result.getProblems(CHECKSUM_UNKNOWN).isEmpty(), result.toText());
        assertTrue(result.getProblems(UNSUPPORTED_CHECKSUM_VERSION).isEmpty(), result.toText());
    }

    // ------------------------------------------------------------------
    // missing and duplicate
    // ------------------------------------------------------------------

    @Test
    void testMissingMigrationIsReportedForAppliedAndResidualRows() {
        bootstrapLedger();
        seedApplied(V1, null);
        seed(V2, LedgerStates.FAILED, null);

        MigrationValidationResult result = validate(context());

        assertEquals(List.of(MISSING_MIGRATION), codesOf(result, V1));
        assertEquals(List.of(FAILED_MIGRATION, MISSING_MIGRATION), codesOf(result, V2),
                "a residual row without a file reports both, in priority order");
    }

    @Test
    void testMissingMigrationExemptions() {
        bootstrapLedger();
        seed(V1, LedgerStates.PENDING, null);
        seed(V2, LedgerStates.ROLLED_BACK, null);
        NopDbMigrationHistory baseline = history(V3, LedgerStates.MARKED_RAN);
        baseline.setBaseline(Boolean.TRUE);
        baseline.setType("BASELINE");
        store.insertHistoryIfAbsent(baseline);

        MigrationValidationResult result = validate(context());

        assertTrue(result.getProblems(MISSING_MIGRATION).isEmpty(),
                "PENDING / ROLLED_BACK orphans and baseline rows are not missing migrations: "
                        + result.toText());
    }

    @Test
    void testDuplicateVersionIsReportedOnce() {
        DbMigrationModel first = migration(V1, createTable("c1", "t_user"));
        DbMigrationModel second = migration(V1, createTable("c2", "t_other"));

        MigrationValidationResult result = validate(context(first, second));

        assertEquals(1, result.getProblems(DUPLICATE_VERSION).size(),
                "the duplicate is reported once per version key");
        assertEquals(List.of(DUPLICATE_VERSION), codesOf(result, V1));
    }

    // ------------------------------------------------------------------
    // out-of-order: severity matrix and exemptions
    // ------------------------------------------------------------------

    @Test
    void testOutOfOrderSeverityMatrix() {
        bootstrapLedger();
        seedApplied(V2, migration(V2, createTable("c2", "t_order")));
        DbMigrationModel lower = migration(V1, createTable("c1", "t_user"));

        assertEquals(List.of(OUT_OF_ORDER),
                codesOf(validate(context(lower)), V1));
        assertEquals(MigrationProblem.Severity.ERROR,
                validate(context(lower)).getProblems(OUT_OF_ORDER).get(0).getSeverity(),
                "fail is the default and blocks");

        MigrationContext ignore = context(lower);
        ignore.setOutOfOrderPolicy(MigrationOutOfOrderPolicy.IGNORE);
        assertEquals(MigrationProblem.Severity.WARN,
                validate(ignore).getProblems(OUT_OF_ORDER).get(0).getSeverity());

        MigrationContext execute = context(lower);
        execute.setOutOfOrderPolicy(MigrationOutOfOrderPolicy.EXECUTE);
        assertEquals(MigrationProblem.Severity.WARN,
                validate(execute).getProblems(OUT_OF_ORDER).get(0).getSeverity());
    }

    @Test
    void testOutOfOrderExemptions() {
        bootstrapLedger();
        seedApplied(V2, migration(V2, createTable("c2", "t_order")));
        DbMigrationModel appliedLower = migration(V1, createTable("c1", "t_user"));
        seedApplied(V1, appliedLower);
        DbMigrationModel filtered = migration("V1.0.1__ignored", createTable("c3", "t_x"));
        filtered.setIgnore(true);
        DbMigrationModel belowBaseline = migration("V1.0.2__below", createTable("c4", "t_y"));
        NopDbMigrationHistory baseline = history(V3, LedgerStates.MARKED_RAN);
        baseline.setBaseline(Boolean.TRUE);
        baseline.setType("BASELINE");
        store.insertHistoryIfAbsent(baseline);
        DbMigrationModel repeatable = migration(R1, createTable("c5", "t_view"));

        MigrationValidationResult result = validate(context(appliedLower, filtered, belowBaseline, repeatable));

        assertTrue(result.getProblems(OUT_OF_ORDER).isEmpty(),
                "applied, filtered, below-baseline and repeatable migrations are not out of order: "
                        + result.toText());
    }

    // ------------------------------------------------------------------
    // dialect capability
    // ------------------------------------------------------------------

    @Test
    void testDialectUnsupportedIsReportedPerChange() {
        DbMigrationModel migration = migration(V1, createTable("c1", "t_user"), createTable("c2", "t_order"));
        MigrationEngine rejecting = new MigrationEngine() {
            @Override
            protected IMigrationRenderer newRenderer(MigrationContext context, IDialect dialect) {
                IMigrationRenderer delegate = super.newRenderer(context, dialect);
                return (change, version, order) -> {
                    if ("c2".equals(change.getId())) {
                        throw new NopException(ERR_DB_MIGRATION_DIALECT_UNSUPPORTED)
                                .param(DbMigrationErrors.ARG_CAPABILITY, "createTable");
                    }
                    return delegate.render(change, version, order);
                };
            }
        };

        MigrationValidationResult result = rejecting.validate(context(migration));

        assertEquals(List.of(DIALECT_UNSUPPORTED), codesOf(result, V1));
        assertTrue(result.getProblems(DIALECT_UNSUPPORTED).get(0).getDetail().contains("c2"),
                "the detail names the change");
    }

    @Test
    void testRenderableMigrationIsNotReportedAsDialectUnsupported() {
        DbMigrationModel migration = migration(V1, createTable("c1", "t_user"));

        MigrationValidationResult result = validate(context(migration));

        assertTrue(result.getProblems(DIALECT_UNSUPPORTED).isEmpty(), result.toText());
    }

    // ------------------------------------------------------------------
    // ledger structure problems
    // ------------------------------------------------------------------

    @Test
    void testLedgerSchemaMismatchIsReported() {
        bootstrapLedger();
        executeSql("ALTER TABLE nop_db_migration_history ADD COLUMN extra_col VARCHAR(10)");

        MigrationValidationResult result = validate(context());

        assertEquals(List.of(LEDGER_SCHEMA_MISMATCH), codesOf(result, null));
        assertTrue(result.getProblems(LEDGER_SCHEMA_MISMATCH).get(0).getDetail()
                .toLowerCase().contains("extra_col"));
    }

    @Test
    void testIncompleteUpgradeMarkerIsReported() {
        new io.nop.db.migration.ledger.LedgerUpgradeMarkerStore(jdbcTemplate, QS,
                MigrationLedgerModel.load()).ensureTable(dialect);
        new io.nop.db.migration.ledger.LedgerUpgradeMarkerStore(jdbcTemplate, QS,
                MigrationLedgerModel.load()).insert("V1_A", "nop_db_migration_history");

        MigrationValidationResult result = validate(context());

        assertEquals(List.of(LEDGER_SCHEMA_MISMATCH), codesOf(result, null));
        assertTrue(result.getProblems(LEDGER_SCHEMA_MISMATCH).get(0).getDetail().contains("DETECTED"));
    }

    @Test
    void testHealableLedgerIsNotAMismatch() {
        bootstrapLedger();
        executeSql("DROP INDEX idx_nop_db_migration_history_installed_on");

        MigrationValidationResult result = validate(context());

        assertTrue(result.getProblems(LEDGER_SCHEMA_MISMATCH).isEmpty(),
                "a healable ledger is healed by migrate, not a structural mismatch: " + result.toText());
    }

    @Test
    void testExistingSchemaWithoutLedgerIsWarned() {
        executeSql("CREATE TABLE t_user (id INTEGER PRIMARY KEY)");
        DbMigrationModel migration = migration(V1, createTable("c1", "t_user"));

        MigrationValidationResult result = validate(context(migration));

        assertEquals(List.of(EXISTING_SCHEMA_WITHOUT_LEDGER), codesOf(result, null));
        assertEquals(MigrationProblem.Severity.WARN,
                result.getProblems(EXISTING_SCHEMA_WITHOUT_LEDGER).get(0).getSeverity());
    }

    @Test
    void testEmptySchemaWithLedgerAbsentHasNoExistingSchemaProblem() {
        DbMigrationModel migration = migration(V1, createTable("c1", "t_user"));

        MigrationValidationResult result = validate(context(migration));

        assertTrue(result.getProblems(EXISTING_SCHEMA_WITHOUT_LEDGER).isEmpty(), result.toText());
    }

    // ------------------------------------------------------------------
    // baseline and rollback problems
    // ------------------------------------------------------------------

    @Test
    void testBaselineMismatchIsReportedForAppliedRowsBelowTheBaseline() {
        bootstrapLedger();
        DbMigrationModel below = migration(V1, createTable("c1", "t_user"));
        DbMigrationModel atBaseline = migration(V2, createTable("c2", "t_order"));
        DbMigrationModel above = migration(V3, createTable("c3", "t_item"));
        seedApplied(V1, below);
        NopDbMigrationHistory baseline = history(V2, LedgerStates.MARKED_RAN);
        baseline.setBaseline(Boolean.TRUE);
        baseline.setType("BASELINE");
        store.insertHistoryIfAbsent(baseline);
        seedApplied(V3, above);

        MigrationValidationResult result = validate(context(below, atBaseline, above));

        assertEquals(List.of(BASELINE_MISMATCH), codesOf(result, V1));
        assertEquals(1, result.getProblems(BASELINE_MISMATCH).size());
        assertNull(result.getPrimaryProblem(V2), "the baseline row itself is exempt");
        assertNull(result.getPrimaryProblem(V3), "an applied row above the baseline is fine");
    }

    @Test
    void testRollbackImpossibleIsWarnedForAnAppliedMigration() {
        bootstrapLedger();
        DbMigrationModel migration = migration(V1, dropTable("c1", "t_user"));
        seedApplied(V1, migration);

        MigrationValidationResult result = validate(context(migration));

        assertEquals(List.of(ROLLBACK_IMPOSSIBLE), codesOf(result, V1));
        assertEquals(MigrationProblem.Severity.WARN,
                result.getProblems(ROLLBACK_IMPOSSIBLE).get(0).getSeverity());
    }

    @Test
    void testRollbackImpossibleExemptions() {
        bootstrapLedger();
        DbMigrationModel withExplicitRollback = migration(V1, dropTable("c1", "t_user"));
        RollbackDefinition rollback = new RollbackDefinition();
        rollback.setChanges(new ArrayList<>(List.of(createTable("r1", "t_user"))));
        withExplicitRollback.setRollback(rollback);
        seedApplied(V1, withExplicitRollback);
        DbMigrationModel notApplied = migration(V2, dropTable("c2", "t_order"));

        MigrationValidationResult result = validate(context(withExplicitRollback, notApplied));

        assertTrue(result.getProblems(ROLLBACK_IMPOSSIBLE).isEmpty(),
                "an explicit rollback covers the position and an unapplied migration is not judged: "
                        + result.toText());
    }

    // ------------------------------------------------------------------
    // priority, display state and failure modes
    // ------------------------------------------------------------------

    @Test
    void testPriorityOrderIsTheDeclarationOrderAndTheFirstProblemOwnsTheAction() {
        bootstrapLedger();
        seed(V1, LedgerStates.DIRTY, null);

        MigrationValidationResult result = validate(context());

        List<MigrationProblemCode> codes = new ArrayList<>();
        for (MigrationProblem problem : result.getProblems()) {
            codes.add(problem.getCode());
        }
        assertEquals(List.of(DIRTY_MIGRATION, MISSING_MIGRATION), codes,
                "one version can carry several problems, ordered by declaration");
        assertEquals(DIRTY_MIGRATION, result.getPrimaryProblem(V1).getCode(),
                "the primary action is the first problem's action");
    }

    @Test
    void testEmptyResolvedSetShowsEveryLedgerRowAsFuture() {
        bootstrapLedger();
        seedApplied(V1, null);
        seed(V2, LedgerStates.DIRTY, null);
        seed(V3, LedgerStates.PENDING, null);

        MigrationValidationResult result = validate(context());

        MigrationLedgerSnapshot snapshot = snapshot(context());
        assertEquals(MigrationLedgerSnapshot.FUTURE, snapshot.ledgerOnlyDisplayState(V1));
        assertEquals(MigrationLedgerSnapshot.FUTURE, snapshot.ledgerOnlyDisplayState(V2));
        assertEquals(MigrationLedgerSnapshot.PENDING, snapshot.ledgerOnlyDisplayState(V3),
                "a PENDING orphan is not a missing migration");
        assertTrue(result.getProblems(MISSING_MIGRATION).size() == 2,
                "the two applied/residual rows are still reported (strict), the PENDING one is not");
    }

    @Test
    void testLedgerRowBelowTheHighestResolvedVersionIsMissingNotFuture() {
        bootstrapLedger();
        seedApplied(V1, null);

        MigrationLedgerSnapshot snapshot = snapshot(context(migration(V2, createTable("c1", "t_user"))));

        assertEquals(MigrationLedgerSnapshot.MISSING, snapshot.ledgerOnlyDisplayState(V1));
    }

    @Test
    void testUnknownLedgerStateTokenIsATypedFailure() {
        bootstrapLedger();
        executeSql("INSERT INTO nop_db_migration_history (version, state) VALUES ('V9.0.0__bogus', 'BOGUS')");

        NopException error = assertThrows(NopException.class, () -> validate(context()));

        assertEquals(ERR_DB_MIGRATION_UNKNOWN_LEDGER_STATE.getErrorCode(), error.getErrorCode());
    }

    // ------------------------------------------------------------------
    // read-only guarantee
    // ------------------------------------------------------------------

    @Test
    void testValidateWritesNothing() {
        bootstrapLedger();
        DbMigrationModel migration = migration(V1, createTable("c1", "t_user"));
        seedApplied(V1, migration);
        mutation(migration).getChangeset().add(createTable("c2", "t_extra"));
        String history = fingerprint("nop_db_migration_history");
        String changes = fingerprint("nop_db_migration_change");

        validate(context(migration));

        assertEquals(history, fingerprint("nop_db_migration_history"), "history rows are untouched");
        assertEquals(changes, fingerprint("nop_db_migration_change"), "change rows are untouched");
    }

    @Test
    void testValidateDoesNotCreateTheLedger() {
        assertFalse(tableExists("nop_db_migration_history"));
        DbMigrationModel migration = migration(V1, createTable("c1", "t_user"));

        validate(context(migration));

        assertFalse(tableExists("nop_db_migration_history"),
                "the read-only command never bootstraps the ledger");
        assertFalse(tableExists("nop_db_migration_change"));
        assertFalse(tableExists("nop_db_migration_ledger_upgrade"));
    }

    // ------------------------------------------------------------------
    // output shapes
    // ------------------------------------------------------------------

    @Test
    void testEmptyProblemSetShape() {
        MigrationValidationResult result = validate(context());

        assertEquals("errors=0 warnings=0", result.toText());
        Map<String, Object> json = json(result);
        assertEquals("default", json.get("querySpace"));
        assertEquals(List.of(), json.get("problems"));
        assertEquals(0, json.get("errorCount"));
        assertEquals(0, json.get("warningCount"));
        assertEquals("fail", json.get("outOfOrderPolicy"));
    }

    @Test
    void testWarnOnlyShape() {
        bootstrapLedger();
        NopDbMigrationHistory row = history(V1, LedgerStates.SUCCEEDED);
        row.setChecksumVersion("LEGACY_UNKNOWN");
        store.insertHistoryIfAbsent(row);

        MigrationValidationResult result = validate(context(migration(V1, createTable("c1", "t_user"))));

        assertEquals(1, result.getWarningCount());
        assertEquals(0, result.getErrorCount());
        assertTrue(result.toText().startsWith("[WARN] CHECKSUM_UNKNOWN version=" + V1), result.toText());
    }

    @Test
    void testMultipleErrorShapeIsDeterministic() {
        bootstrapLedger();
        DbMigrationModel v1Model = migration(V1, createTable("c1", "t_user"));
        DbMigrationModel v2Model = migration(V2, createTable("c2", "t_order"));
        DbMigrationModel v3Model = migration(V3, createTable("c3", "t_item"));
        seed(V3, LedgerStates.DIRTY, v3Model);
        seed(V1, LedgerStates.FAILED, v1Model);
        seed(V2, LedgerStates.RUNNING, v2Model);

        MigrationValidationResult result = validate(context(v1Model, v2Model, v3Model));

        List<String> versions = new ArrayList<>();
        for (MigrationProblem problem : result.getProblems()) {
            if (!versions.contains(problem.getVersion())) {
                versions.add(problem.getVersion());
            }
        }
        assertEquals(List.of(V1, V2, V3), versions, "the problems are ordered by the version comparator");
        Map<String, Object> json = json(result);
        assertEquals(3, json.get("errorCount"));
        assertEquals(0, json.get("warningCount"));
        List<?> problems = (List<?>) json.get("problems");
        Map<?, ?> first = (Map<?, ?>) problems.get(0);
        assertEquals("FAILED_MIGRATION", first.get("code"));
        assertTrue(first.containsKey("repairActions"), "the fixed field set includes the actions");
        assertTrue(first.containsKey("source"));
        assertTrue(first.containsKey("detail"));
    }

    @Test
    void testBlockingErrorCarriesTheProblemCodes() {
        bootstrapLedger();
        seed(V1, LedgerStates.DIRTY, null);

        NopException error = validate(context()).toBlockingError();

        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_VALIDATION_FAILED.getErrorCode(),
                error.getErrorCode());
        assertTrue(error.getParam(DbMigrationErrors.ARG_PROBLEM_CODES).toString()
                .contains(DIRTY_MIGRATION.name()));
    }

    @Test
    void testOutOfOrderPolicyIsParsedStrictly() {
        assertEquals(MigrationOutOfOrderPolicy.FAIL, MigrationOutOfOrderPolicy.parse(null));
        assertEquals(MigrationOutOfOrderPolicy.FAIL, MigrationOutOfOrderPolicy.parse(""));
        assertEquals(MigrationOutOfOrderPolicy.IGNORE, MigrationOutOfOrderPolicy.parse("ignore"));
        assertEquals(MigrationOutOfOrderPolicy.EXECUTE, MigrationOutOfOrderPolicy.parse("EXECUTE"));
        NopException error = assertThrows(NopException.class,
                () -> MigrationOutOfOrderPolicy.parse("sometimes"));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_ENTRY_CONFIG_INVALID.getErrorCode(),
                error.getErrorCode());

        MigrationEntryConfig config = new MigrationEntryConfig();
        config.setOutOfOrder("execute");
        assertEquals(MigrationOutOfOrderPolicy.EXECUTE, config.getOutOfOrderPolicy());
        config.setOutOfOrder("nope");
        assertThrows(NopException.class, config::getOutOfOrderPolicy);
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private MigrationValidationResult validate(MigrationContext context) {
        return engine.validate(context);
    }

    private MigrationLedgerSnapshot snapshot(MigrationContext context) {
        List<DbMigrationModel> resolved = engine.resolveMigrations(context);
        return MigrationLedgerSnapshot.read(store, resolved, context);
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

    private DbMigrationModel migration(String version, DbChangeModel... changes) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("migration " + version);
        migration.setChangeset(new ArrayList<>(Arrays.asList(changes)));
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

    private void seedHistory(String version, String state, DbMigrationModel migration, boolean baseline) {
        NopDbMigrationHistory row = history(version, state);
        row.setChecksum(migration == null ? null
                : MigrationChecksumAlgorithms.checksum(MigrationChecksumAlgorithms.currentVersion(), migration));
        row.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        row.setBaseline(baseline);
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

    private static List<MigrationProblemCode> codesOf(MigrationValidationResult result, String version) {
        List<MigrationProblemCode> codes = new ArrayList<>();
        for (MigrationProblem problem : result.getProblems()) {
            boolean sameVersion = version == null
                    ? problem.getVersion() == null : version.equals(problem.getVersion());
            if (sameVersion) {
                codes.add(problem.getCode());
                if (problem.getCode() != OUT_OF_ORDER) {
                    // every collected problem pins its exact severity to the vocabulary;
                    // OUT_OF_ORDER is policy dependent and asserted by the policy matrix
                    assertEquals(problem.getCode().severityFor(MigrationOutOfOrderPolicy.FAIL),
                            problem.getSeverity(), problem.getCode().name());
                }
            }
        }
        return codes;
    }

    private Map<String, Object> json(MigrationValidationResult result) {
        return JsonTool.parseMap(result.toJson());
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
