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
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.api.Atomicity;
import io.nop.db.migration.api.GuardKind;
import io.nop.db.migration.api.ReplayClass;
import io.nop.db.migration.api.Reversibility;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationChecksumAlgorithms;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.InsertDataChange;
import io.nop.db.migration.model.SqlChange;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_UNKNOWN_LEDGER_STATE;
import static io.nop.db.migration.core.MigrationPlanAction.APPLIED;
import static io.nop.db.migration.core.MigrationPlanAction.BASELINE;
import static io.nop.db.migration.core.MigrationPlanAction.EXECUTE;
import static io.nop.db.migration.core.MigrationPlanAction.FAILED;
import static io.nop.db.migration.core.MigrationPlanAction.IGNORED;
import static io.nop.db.migration.core.MigrationPlanAction.MISSING;
import static io.nop.db.migration.core.MigrationPlanAction.NONE;
import static io.nop.db.migration.core.MigrationPlanAction.OUT_OF_ORDER;
import static io.nop.db.migration.core.MigrationPlanReason.ALREADY_APPLIED;
import static io.nop.db.migration.core.MigrationPlanReason.BASELINE_TAKEOVER;
import static io.nop.db.migration.core.MigrationPlanReason.FILTERED;
import static io.nop.db.migration.core.MigrationPlanReason.LEDGER_ONLY;
import static io.nop.db.migration.core.MigrationPlanReason.MARKED_RAN;
import static io.nop.db.migration.core.MigrationPlanReason.MISSING_MODEL;
import static io.nop.db.migration.core.MigrationPlanReason.OUT_OF_ORDER_FAIL;
import static io.nop.db.migration.core.MigrationPlanReason.OUT_OF_ORDER_IGNORE;
import static io.nop.db.migration.core.MigrationPlanReason.PENDING;
import static io.nop.db.migration.core.MigrationPlanReason.REPEATABLE_CHANGED;
import static io.nop.db.migration.core.MigrationPlanReason.RESIDUE_DIRTY;
import static io.nop.db.migration.core.MigrationPlanReason.RESIDUE_FAILED;
import static io.nop.db.migration.core.MigrationPlanReason.RESIDUE_RUNNING;
import static io.nop.db.migration.core.MigrationPlanReason.ROLLED_BACK_WOULD_RESET;
import static io.nop.db.migration.core.MigrationProblemCode.LEDGER_SCHEMA_MISMATCH;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The read-only {@code plan} command (plan D1, design 01 §5.2): the seven views plus the
 * explicit {@code NONE}, the exact {@code {action, reason, executable}} mapping, the summary
 * vocabulary, the M3 change metadata, the v1/unknown/mismatched ledger behaviour and the
 * zero-write guarantee.
 */
class TestMigrationPlan extends AbstractMigrationTestCase {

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
    // the seven views + NONE, exact mapping
    // ------------------------------------------------------------------

    @Test
    void testSevenViewsAndTheExplicitNoneHaveAnExactMapping() {
        bootstrapLedger();
        // baseline row
        seedBaseline("V0.5.0__baseline");
        // applied with matching checksum
        DbMigrationModel applied = migration("V1.0.0__applied");
        seedApplied("V1.0.0__applied", applied);
        // repeatable applied with a stale checksum: rerun signal
        DbMigrationModel repeatable = migration("R__view");
        seed("R__view", LedgerStates.SUCCEEDED, "stale-checksum", repeatable, null);
        // residuals
        DbMigrationModel failed = migration("V2.0.0__failed");
        seed("V2.0.0__failed", LedgerStates.FAILED, checksumOf(failed), failed, null);
        DbMigrationModel dirty = migration("V2.5.0__dirty");
        seed("V2.5.0__dirty", LedgerStates.DIRTY, checksumOf(dirty), dirty, null);
        DbMigrationModel running = migration("V3.0.0__running");
        seed("V3.0.0__running", LedgerStates.RUNNING, checksumOf(running), running, null);
        // ledger-only applied row below the highest resolved version
        seed("V3.5.0__missing", LedgerStates.SUCCEEDED, null, null, null);
        // marked ran
        DbMigrationModel marked = migration("V4.0.0__marked");
        seed("V4.0.0__marked", LedgerStates.MARKED_RAN, checksumOf(marked), marked, null);
        // rolled back with a model
        DbMigrationModel rolledBack = migration("V4.5.0__rolled_back");
        seed("V4.5.0__rolled_back", LedgerStates.ROLLED_BACK, checksumOf(rolledBack), rolledBack, null);
        // ignored
        DbMigrationModel ignored = migration("V5.0.0__ignored");
        ignored.setIgnore(true);
        // highest applied version: everything unapplied below it is out of order
        DbMigrationModel highestApplied = migration("V8.0.0__applied");
        seedApplied("V8.0.0__applied", highestApplied);
        // out of order candidate
        DbMigrationModel outOfOrder = migration("V7.0.0__out_of_order");
        // pending versions above the highest applied one
        DbMigrationModel pending = migration("V9.0.0__pending");
        DbMigrationModel highest = migration("V10.0.0__highest");
        // ledger-only orphans
        seed("V0.1.0__orphan_pending", LedgerStates.PENDING, null, null, null);
        seed("V0.2.0__orphan_rolled_back", LedgerStates.ROLLED_BACK, null, null, null);

        MigrationPlanResult result = plan(context(applied, repeatable, failed, dirty, running,
                marked, rolledBack, ignored, highestApplied, outOfOrder, pending, highest));

        assertEntry(result, "V0.1.0__orphan_pending", NONE, LEDGER_ONLY, false, false);
        assertEntry(result, "V0.2.0__orphan_rolled_back", NONE, LEDGER_ONLY, false, false);
        assertEntry(result, "V0.5.0__baseline", BASELINE, BASELINE_TAKEOVER, false, false);
        assertEntry(result, "V1.0.0__applied", APPLIED, ALREADY_APPLIED, false, false);
        // the changed repeatable is selected, but the global residue below blocks it
        assertEntry(result, "R__view", EXECUTE, REPEATABLE_CHANGED, true, false);
        assertEntry(result, "V2.0.0__failed", FAILED, RESIDUE_FAILED, false, false);
        assertEntry(result, "V2.5.0__dirty", FAILED, RESIDUE_DIRTY, false, false);
        assertEntry(result, "V3.0.0__running", FAILED, RESIDUE_RUNNING, false, false);
        assertEntry(result, "V3.5.0__missing", MISSING, MISSING_MODEL, false, false);
        assertEntry(result, "V4.0.0__marked", APPLIED, MARKED_RAN, false, false);
        assertEntry(result, "V4.5.0__rolled_back", EXECUTE, OUT_OF_ORDER_FAIL, false, false);
        assertEntry(result, "V5.0.0__ignored", IGNORED, FILTERED, false, false);
        assertEntry(result, "V7.0.0__out_of_order", OUT_OF_ORDER, OUT_OF_ORDER_FAIL, false, false);
        assertEntry(result, "V8.0.0__applied", APPLIED, ALREADY_APPLIED, false, false);
        assertEntry(result, "V9.0.0__pending", EXECUTE, PENDING, true, false);
        assertEntry(result, "V10.0.0__highest", EXECUTE, PENDING, true, false);

        assertEquals(EnumSet.allOf(MigrationPlanAction.class),
                EnumSet.copyOf(result.getActions()),
                "every view (and NONE) has a constructed case and no case invents a view");

        MigrationPlanSummary summary = result.getSummary();
        assertEquals(4, summary.getExecute(), "R__view, V4.5.0, V9.0.0, V10.0.0");
        assertEquals(3, summary.getApplied(), "V1.0.0, V4.0.0, V8.0.0");
        assertEquals(2, summary.getFailed(), "V2.0.0, V2.5.0 (the RUNNING row is counted separately)");
        assertEquals(1, summary.getRunning(), "V3.0.0 is refined out of failed");
        assertEquals(1, summary.getMissing());
        assertEquals(1, summary.getOutOfOrder());
        assertEquals(1, summary.getBaseline());
        assertEquals(1, summary.getIgnored());
        assertEquals(2, summary.getNone());
        assertEquals(16, summary.getExecute() + summary.getApplied() + summary.getFailed()
                + summary.getRunning() + summary.getMissing() + summary.getOutOfOrder()
                + summary.getBaseline() + summary.getIgnored() + summary.getNone(),
                "the nine counters partition every version key");
        assertTrue(summary.getChanges() > 0);
        assertEquals(0, summary.getStatements(), "no SQL is rendered in this phase");
        assertFalse(summary.isRendered());
    }

    @Test
    void testNoneIsNotMissing() {
        bootstrapLedger();
        seed("V0.1.0__orphan_pending", LedgerStates.PENDING, null, null, null);
        seed("V2.0.0__missing_file", LedgerStates.SUCCEEDED, null, null, null);
        DbMigrationModel highest = migration("V3.0.0__highest");

        MigrationPlanResult result = plan(context(highest));

        assertEquals(NONE, result.getAction("V0.1.0__orphan_pending"),
                "a ledger-only PENDING orphan has no model to plan");
        assertEquals(LEDGER_ONLY, result.getEntry("V0.1.0__orphan_pending").getReason());
        assertEquals(MISSING, result.getAction("V2.0.0__missing_file"),
                "a ledger row whose file is gone is MISSING");
        assertEquals(MISSING_MODEL, result.getEntry("V2.0.0__missing_file").getReason());
    }

    @Test
    void testFutureLedgerOnlyRowIsMissing() {
        bootstrapLedger();
        seed("V9.0.0__future", LedgerStates.SUCCEEDED, null, null, null);
        DbMigrationModel highest = migration("V2.0.0__highest");

        MigrationPlanEntry entry = plan(context(highest)).getEntry("V9.0.0__future");

        assertEquals(MigrationInfoState.FUTURE, entry.getState(),
                "a ledger row above every resolved version is FUTURE");
        assertEquals(MISSING, entry.getAction());
        assertEquals(MISSING_MODEL, entry.getReason());
    }

    @Test
    void testAllTwelveInfoStatesHaveAConstructedCase() {
        bootstrapLedger();
        seedBaseline("V0.5.0__baseline");
        DbMigrationModel applied = migration("V1.0.0__applied");
        seedApplied("V1.0.0__applied", applied);
        DbMigrationModel failed = migration("V2.0.0__failed");
        seed("V2.0.0__failed", LedgerStates.FAILED, checksumOf(failed), failed, null);
        DbMigrationModel dirty = migration("V2.5.0__dirty");
        seed("V2.5.0__dirty", LedgerStates.DIRTY, checksumOf(dirty), dirty, null);
        DbMigrationModel running = migration("V3.0.0__running");
        seed("V3.0.0__running", LedgerStates.RUNNING, checksumOf(running), running, null);
        seed("V3.5.0__missing", LedgerStates.SUCCEEDED, null, null, null);
        DbMigrationModel marked = migration("V4.0.0__marked");
        seed("V4.0.0__marked", LedgerStates.MARKED_RAN, checksumOf(marked), marked, null);
        DbMigrationModel rolledBack = migration("V4.5.0__rolled_back");
        seed("V4.5.0__rolled_back", LedgerStates.ROLLED_BACK, checksumOf(rolledBack), rolledBack, null);
        DbMigrationModel ignored = migration("V5.0.0__ignored");
        ignored.setIgnore(true);
        seed("V11.0.0__future", LedgerStates.SUCCEEDED, null, null, null);
        DbMigrationModel outOfOrder = migration("V10.0.0__out_of_order");
        DbMigrationModel pending = migration("R__view");

        MigrationPlanResult result = plan(context(applied, failed, dirty, running, marked,
                rolledBack, ignored, outOfOrder, pending));
        java.util.EnumSet<MigrationInfoState> states = java.util.EnumSet.noneOf(MigrationInfoState.class);
        for (MigrationPlanEntry entry : result.getEntries()) {
            states.add(entry.getState());
        }

        assertEquals(java.util.EnumSet.allOf(MigrationInfoState.class), states,
                "every one of the twelve info states has a constructed case");
    }

    @Test
    void testChangedRepeatableIsExecutableOnACleanLedger() {
        bootstrapLedger();
        DbMigrationModel repeatable = migration("R__view");
        seed("R__view", LedgerStates.SUCCEEDED, "stale-checksum", repeatable, null);

        MigrationPlanEntry entry = plan(context(repeatable)).getEntry("R__view");

        assertEquals(EXECUTE, entry.getAction());
        assertEquals(REPEATABLE_CHANGED, entry.getReason());
        assertTrue(entry.isExecutable(), "no global problem: the rerun signal is executable");
        assertFalse(entry.isBlocked());
    }

    @Test
    void testOutOfOrderPoliciesChangeOnlyTheAction() {
        bootstrapLedger();
        DbMigrationModel higher = migration("V2.0.0__higher");
        seedApplied("V2.0.0__higher", higher);
        DbMigrationModel lower = migration("V1.0.0__lower");

        MigrationContext fail = context(lower, higher);
        fail.setOutOfOrderPolicy(MigrationOutOfOrderPolicy.FAIL);
        MigrationPlanEntry failEntry = plan(fail).getEntry("V1.0.0__lower");
        assertEquals(OUT_OF_ORDER, failEntry.getAction());
        assertEquals(OUT_OF_ORDER_FAIL, failEntry.getReason());
        assertFalse(failEntry.isExecutable());

        MigrationContext ignore = context(lower, higher);
        ignore.setOutOfOrderPolicy(MigrationOutOfOrderPolicy.IGNORE);
        MigrationPlanEntry ignoreEntry = plan(ignore).getEntry("V1.0.0__lower");
        assertEquals(OUT_OF_ORDER, ignoreEntry.getAction());
        assertEquals(OUT_OF_ORDER_IGNORE, ignoreEntry.getReason());
        assertFalse(ignoreEntry.isExecutable());

        MigrationContext execute = context(lower, higher);
        execute.setOutOfOrderPolicy(MigrationOutOfOrderPolicy.EXECUTE);
        MigrationPlanEntry executeEntry = plan(execute).getEntry("V1.0.0__lower");
        assertEquals(EXECUTE, executeEntry.getAction());
        assertEquals(MigrationPlanReason.OUT_OF_ORDER_EXECUTE, executeEntry.getReason());
        assertTrue(executeEntry.isExecutable(), "the execute policy is the only one that runs it");
    }

    // ------------------------------------------------------------------
    // the executable truth table
    // ------------------------------------------------------------------

    @Test
    void testExecutableTruthTableIsExhaustive() {
        List<MigrationUnitDecision> decisions = List.of(
                MigrationUnitDecision.execute(MigrationDecisionReason.PENDING),
                MigrationUnitDecision.skip(MigrationDecisionReason.ALREADY_APPLIED),
                MigrationUnitDecision.error(
                        io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CHECKSUM_MISMATCH, "x"));
        int rows = 0;
        for (boolean selected : List.of(false, true)) {
            for (MigrationUnitDecision decision : decisions) {
                for (boolean blocked : List.of(false, true)) {
                    boolean expected = selected && decision.isExecute() && !blocked;
                    assertEquals(expected,
                            MigrationPlanClassifier.executableOf(selected, decision, blocked),
                            "selected=" + selected + " decision=" + decision + " blocked=" + blocked);
                    rows++;
                }
            }
        }
        assertEquals(12, rows, "the whole 2 x 3 x 2 product is covered");
        assertTrue(MigrationPlanClassifier.executableOf(true, decisions.get(0), false),
                "the only executable row is selected + EXECUTE + not blocked");
    }

    // ------------------------------------------------------------------
    // M3 change metadata
    // ------------------------------------------------------------------

    @Test
    void testEveryChangeCarriesTheDeclaredMetadata() {
        DbMigrationModel migration = migration("V1.0.0__metadata");
        InsertDataChange insert = new InsertDataChange();
        insert.setId("c-insert");
        insert.setType("insertData");
        migration.setChangeset(new ArrayList<>(List.of(migration.getChangeset().get(0), insert)));

        MigrationPlanEntry entry = plan(context(migration)).getEntry("V1.0.0__metadata");

        assertEquals(2, entry.getChanges().size());
        MigrationChangePlan create = entry.getChanges().get(0);
        assertEquals("createTable", create.getChangeType());
        assertEquals(GuardKind.EXISTS, create.getGuard().getKind());
        assertNotNull(create.getGuard().getDescriptor());
        assertEquals(ReplayClass.GUARDED, create.getReplayClass());
        assertEquals(Atomicity.SINGLE_STATEMENT, create.getAtomicity());
        assertEquals(Reversibility.LOSSY, create.getReversibility());
        assertNotNull(create.getInverseSummary());
        assertEquals("dropTable", create.getInverseSummary().getInverseChangeType());
        assertEquals("inv:c-V1.0.0__metadata", create.getInverseSummary().getInverseChangeId());
        assertTrue(create.hasRiskFlag(MigrationRiskFlag.DESTRUCTIVE_INVERSE));

        MigrationChangePlan data = entry.getChanges().get(1);
        assertEquals(GuardKind.NONE, data.getGuard().getKind());
        assertEquals(ReplayClass.NON_REPLAYABLE, data.getReplayClass());
        assertTrue(data.hasRiskFlag(MigrationRiskFlag.NON_REPLAYABLE));
        assertTrue(data.hasRiskFlag(MigrationRiskFlag.BEFORE_IMAGE_REQUIRED));
    }

    @Test
    void testEscapeHatchAndEqlFlags() {
        MigrationContext context = context();
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        SqlChange sql = new SqlChange();
        sql.setId("c-sql");
        sql.setType("sql");
        sql.setBody("SELECT 1");
        DbMigrationModel migration = migration("V1.0.0__flags");
        migration.setChangeset(new ArrayList<>(List.of(sql)));

        MigrationChangePlan change = plan(context, migration).getEntry("V1.0.0__flags")
                .getChanges().get(0);

        assertTrue(change.hasRiskFlag(MigrationRiskFlag.UNSAFE_SQL));
        assertTrue(change.hasRiskFlag(MigrationRiskFlag.MULTI_STATEMENT));
        assertTrue(change.hasRiskFlag(MigrationRiskFlag.MANUAL));
    }

    @Test
    void testExplicitRollbackIsTheInverseSource() {
        DbMigrationModel migration = migration("V1.0.0__explicit");
        io.nop.db.migration.model.RollbackDefinition rollback =
                new io.nop.db.migration.model.RollbackDefinition();
        SqlChange inverse = new SqlChange();
        inverse.setId("explicit-drop");
        inverse.setType("sql");
        inverse.setBody("DROP TABLE t");
        rollback.setChanges(new ArrayList<>(List.of(inverse)));
        migration.setRollback(rollback);

        MigrationChangePlan change = plan(context(), migration)
                .getEntry("V1.0.0__explicit").getChanges().get(0);

        assertEquals("explicit-drop", change.getInverseSummary().getInverseChangeId());
        assertEquals("sql", change.getInverseSummary().getInverseChangeType());
        assertNull(change.getInverseSummary().getImpossibleReason());
    }

    // ------------------------------------------------------------------
    // ledger edge cases
    // ------------------------------------------------------------------

    @Test
    void testEmptyLedgerPlan() {
        MigrationPlanResult result = plan(context());

        assertTrue(result.isEmpty());
        assertEquals("summary: execute=0 applied=0 failed=0 running=0 missing=0 outOfOrder=0 "
                + "baseline=0 ignored=0 none=0 blocked=0 attention=0 changes=0 statements=0 "
                + "rendered=false", result.getSummary().toText());
        assertTrue(result.getValidation().isClean());
    }

    @Test
    void testUnknownLedgerTokenIsATypedFailure() {
        bootstrapLedger();
        executeSql("INSERT INTO nop_db_migration_history (version, state) VALUES ('V9.0.0__bogus', 'BOGUS')");

        NopException error = assertThrows(NopException.class, () -> plan(context()));

        assertEquals(ERR_DB_MIGRATION_UNKNOWN_LEDGER_STATE.getErrorCode(), error.getErrorCode());
    }

    @Test
    void testLedgerStructureMismatchIsReportedNotThrown() {
        bootstrapLedger();
        executeSql("ALTER TABLE nop_db_migration_history ADD COLUMN extra_col VARCHAR(10)");
        DbMigrationModel migration = migration("V1.0.0__pending");

        MigrationPlanResult result = plan(context(migration));

        assertFalse(result.getValidation().getProblems(LEDGER_SCHEMA_MISMATCH).isEmpty(),
                "the structural mismatch is a problem, not a raw SQL error");
        assertEquals(LEDGER_SCHEMA_MISMATCH,
                result.getValidation().getProblems(LEDGER_SCHEMA_MISMATCH).get(0).getCode());
        MigrationPlanEntry entry = result.getEntry("V1.0.0__pending");
        assertFalse(entry.isExecutable(), "a ledger mismatch blocks every entry");
        assertTrue(entry.isBlocked());
        assertEquals(PENDING, entry.getReason(),
                "the reason describes the version; the global problem flips blocked/executable only");
    }

    @Test
    void testV1ShapeAIsReportedAsSchemaMismatchWithZeroWrites() {
        executeSql("CREATE TABLE nop_db_migration_history ("
                + "version VARCHAR(200) NOT NULL PRIMARY KEY, description VARCHAR(500), "
                + "type VARCHAR(20), checksum VARCHAR(100), installed_on TIMESTAMP, "
                + "execution_time BIGINT, success BOOLEAN, installed_by VARCHAR(100))");
        executeSql("INSERT INTO nop_db_migration_history (version, success) "
                + "VALUES ('1.0.0', TRUE)");
        DbMigrationModel migration = migration("V2.0.0__pending");
        Set<String> tables = tableNames();

        MigrationPlanResult result = plan(context(migration));

        assertFalse(result.getValidation().getProblems(LEDGER_SCHEMA_MISMATCH).isEmpty(),
                "a v1 ledger is a typed structural problem, not a raw SQL error");
        assertEquals(1, result.getValidation().getProblems(LEDGER_SCHEMA_MISMATCH).size());
        assertEquals(EXECUTE, result.getAction("V2.0.0__pending"));
        assertEquals(tables, tableNames(), "the plan creates and drops nothing");
        assertEquals(1, countRows("nop_db_migration_history"), "the v1 rows are untouched");
    }

    @Test
    void testV1ShapeBIsReportedAsSchemaMismatchWithZeroWrites() {
        executeSql("CREATE TABLE nop_db_migration_history ("
                + "id VARCHAR(36) NOT NULL PRIMARY KEY, version VARCHAR(100) NOT NULL, "
                + "description VARCHAR(500), type VARCHAR(20) NOT NULL, checksum VARCHAR(64), "
                + "installed_on TIMESTAMP NOT NULL, execution_time INTEGER NOT NULL, "
                + "success BOOLEAN NOT NULL, installed_by VARCHAR(100), context VARCHAR(100), "
                + "labels VARCHAR(500), error_message CLOB, create_time TIMESTAMP, "
                + "CONSTRAINT uk_version UNIQUE (version))");
        executeSql("INSERT INTO nop_db_migration_history "
                + "(id, version, type, installed_on, execution_time, success) VALUES "
                + "('id-1', '1.0.0', 'VERSIONED', TIMESTAMP '2024-02-01 10:00:00', 7, TRUE)");
        Set<String> tables = tableNames();

        MigrationPlanResult result = plan(context(migration("V2.0.0__pending")));

        assertFalse(result.getValidation().getProblems(LEDGER_SCHEMA_MISMATCH).isEmpty());
        assertEquals(tables, tableNames());
        assertEquals(1, countRows("nop_db_migration_history"));
    }

    // ------------------------------------------------------------------
    // zero writes / no bootstrap
    // ------------------------------------------------------------------

    @Test
    void testPlanDoesNotCreateTheLedger() {
        assertFalse(tableExists("nop_db_migration_history"));

        plan(context(migration("V1.0.0__pending")));

        assertFalse(tableExists("nop_db_migration_history"), "the read-only command never bootstraps");
        assertFalse(tableExists("nop_db_migration_change"));
        assertFalse(tableExists("nop_db_migration_ledger_upgrade"));
    }

    @Test
    void testPlanWritesNothing() {
        bootstrapLedger();
        DbMigrationModel applied = migration("V1.0.0__applied");
        seedApplied("V1.0.0__applied", applied);
        DbMigrationModel pending = migration("V2.0.0__pending");
        String history = fingerprint("nop_db_migration_history");
        String change = fingerprint("nop_db_migration_change");
        Set<String> tables = tableNames();
        RecordingJdbcTemplate recording = new RecordingJdbcTemplate(jdbcTemplate);

        MigrationContext context = context(applied, pending);
        context.setJdbcTemplate(recording.proxy());
        plan(context);

        assertEquals(history, fingerprint("nop_db_migration_history"), "history rows are untouched");
        assertEquals(change, fingerprint("nop_db_migration_change"), "change rows are untouched");
        assertEquals(tables, tableNames(), "no table is created or dropped");
        assertTrue(recording.updates.isEmpty(),
                "no DDL/DML is issued by plan: " + recording.updates);
    }

    @Test
    void testPlanTakesNoCommandLock() {
        RecordingResourceLockManager locks = new RecordingResourceLockManager(
                new io.nop.commons.concurrent.lock.impl.LocalResourceLockManager());
        engine.setResourceLockManager(locks);

        plan(context(migration("V1.0.0__pending")));

        assertTrue(locks.resourceIds.isEmpty(),
                "plan is a NON_COMMAND: it never acquires the whole-command lock " + locks.resourceIds);
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private void assertEntry(MigrationPlanResult result, String version, MigrationPlanAction action,
                             MigrationPlanReason reason, boolean selected, boolean executable) {
        MigrationPlanEntry entry = result.getEntry(version);
        assertNotNull(entry, "no entry for " + version);
        assertEquals(action, entry.getAction(), version + " action");
        assertEquals(reason, entry.getReason(), version + " reason");
        assertEquals(selected, entry.isSelected(), version + " selected");
        assertEquals(executable, entry.isExecutable(), version + " executable");
    }

    private MigrationPlanResult plan(MigrationContext context) {
        return engine.plan(context);
    }

    private MigrationPlanResult plan(MigrationContext context, DbMigrationModel... migrations) {
        context.setMigrations(new ArrayList<>(Arrays.asList(migrations)));
        return plan(context);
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

    private DbMigrationModel migration(String version) {
        CreateTableChange change = new CreateTableChange();
        change.setId("c-" + version);
        change.setType("createTable");
        change.setName("t_" + version.replaceAll("[^A-Za-z0-9]", "_"));
        ColumnDefinition column = new ColumnDefinition();
        column.setName("id");
        column.setType(StdSqlType.INTEGER);
        column.setPrimaryKey(true);
        column.setNullable(false);
        change.setColumns(new ArrayList<>(List.of(column)));
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("migration " + version);
        migration.setChangeset(new ArrayList<>(Arrays.asList(change)));
        return migration;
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

    private void seed(String version, String state, String checksum, DbMigrationModel migration,
                      Boolean baseline) {
        NopDbMigrationHistory row = history(version, state);
        row.setChecksum(checksum == null && migration != null ? checksumOf(migration) : checksum);
        row.setChecksumVersion(checksum == null ? null : MigrationChecksumAlgorithms.currentVersion());
        row.setBaseline(baseline);
        store.insertHistoryIfAbsent(row);
    }

    private void seedApplied(String version, DbMigrationModel migration) {
        seed(version, LedgerStates.SUCCEEDED, migration == null ? null : checksumOf(migration),
                migration, null);
    }

    private void seedBaseline(String version) {
        NopDbMigrationHistory row = history(version, LedgerStates.MARKED_RAN);
        row.setBaseline(Boolean.TRUE);
        row.setType("BASELINE");
        store.insertHistoryIfAbsent(row);
    }

    private static String checksumOf(DbMigrationModel migration) {
        return MigrationChecksumAlgorithms.checksum(
                MigrationChecksumAlgorithms.currentVersion(), migration);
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

    private Set<String> tableNames() {
        Set<String> names = new TreeSet<>();
        jdbcTemplate.executeQuery(SQL.begin().querySpace(QS).name("test-tables")
                .sql("SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA = 'PUBLIC'")
                .end(), dataSet -> {
            for (IDataRow row : dataSet) {
                names.add(String.valueOf(row.getFieldValues()[0]));
            }
            return null;
        });
        return names;
    }

    /** Recording proxy over the JDBC seam: it records every executed write statement. */
    static final class RecordingJdbcTemplate implements InvocationHandler {
        private final io.nop.dao.jdbc.IJdbcTemplate target;
        final List<String> updates = new ArrayList<>();

        RecordingJdbcTemplate(io.nop.dao.jdbc.IJdbcTemplate target) {
            this.target = target;
        }

        io.nop.dao.jdbc.IJdbcTemplate proxy() {
            return (io.nop.dao.jdbc.IJdbcTemplate) Proxy.newProxyInstance(
                    io.nop.dao.jdbc.IJdbcTemplate.class.getClassLoader(),
                    new Class<?>[]{io.nop.dao.jdbc.IJdbcTemplate.class}, this);
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if (method.getDeclaringClass() == Object.class) {
                return method.invoke(target, args);
            }
            if (("executeUpdate".equals(method.getName())
                    || "executeMultiSql".equals(method.getName())) && args != null) {
                for (Object arg : args) {
                    if (arg instanceof SQL) {
                        updates.add(((SQL) arg).getText());
                    }
                }
            }
            try {
                return method.invoke(target, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }
    }

    /** Delegating lock manager that records every requested resource id. */
    static final class RecordingResourceLockManager
            implements io.nop.commons.concurrent.lock.IResourceLockManager {
        private final io.nop.commons.concurrent.lock.IResourceLockManager delegate;
        final List<String> resourceIds = new ArrayList<>();

        RecordingResourceLockManager(io.nop.commons.concurrent.lock.IResourceLockManager delegate) {
            this.delegate = delegate;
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
        public io.nop.commons.concurrent.lock.IResourceLock getLock(
                @jakarta.annotation.Nonnull String resourceId, String holderId) {
            resourceIds.add(resourceId);
            return delegate.getLock(resourceId, holderId);
        }

        @Override
        public io.nop.commons.concurrent.lock.IResourceLockState getLockState(
                @jakarta.annotation.Nonnull String resourceId) {
            return delegate.getLockState(resourceId);
        }

        @Override
        public boolean forceUnlock(String resourceId) {
            return delegate.forceUnlock(resourceId);
        }
    }
}
