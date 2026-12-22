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
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.DbMigrationErrors;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationChecksumAlgorithms;
import io.nop.db.migration.ledger.MigrationLedgerResidue;
import io.nop.db.migration.ledger.MigrationLedgerResidueScanner;
import io.nop.db.migration.ledger.MigrationLedgerScan;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.RollbackDefinition;
import io.nop.db.migration.model.SqlChange;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static io.nop.db.migration.DbMigrationErrors.ARG_ATTEMPT;
import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_REPAIR_OPTIONS;
import static io.nop.db.migration.DbMigrationErrors.ARG_STATE;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LEDGER_INCONSISTENT;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_MIGRATION_DIRTY;
import static io.nop.db.migration.core.RepairOption.Availability.AVAILABLE;
import static io.nop.db.migration.core.RepairOption.Availability.NEEDS_EXTERNAL_EVIDENCE;
import static io.nop.db.migration.core.RepairOption.Availability.REQUIRES_CONFIRMATION;
import static io.nop.db.migration.core.RepairOption.Availability.UNAVAILABLE;
import static io.nop.db.migration.core.RepairOption.Kind.COMPENSATE;
import static io.nop.db.migration.core.RepairOption.Kind.MARK_APPLIED;
import static io.nop.db.migration.core.RepairOption.Kind.RESUME;
import static io.nop.db.migration.core.RepairOption.Stage.LEDGER;
import static io.nop.db.migration.core.RepairOption.Stage.MODEL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 1 of the recovery work item: the read-only residual scan, the global blocking gate
 * and the two-stage repair-option generation. No repair action is executed here; a residual
 * row always blocks the command with a typed error.
 */
class TestRecoveryBlockingGate extends AbstractMigrationTestCase {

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

    @AfterEach
    @Override
    protected void tearDown() throws Exception {
        super.tearDown();
    }

    // ------------------------------------------------------------------
    // residual read surface
    // ------------------------------------------------------------------

    @Test
    void testResidueScanEmptyLedger() {
        MigrationLedgerScan scan = new MigrationLedgerResidueScanner(store).scan();

        assertFalse(scan.hasResidues(), "a missing ledger has no residue");
        assertNull(scan.getScanFailure());
    }

    @Test
    void testResidueScanNoResiduesIgnoresSucceededMarkedRanAndPending() {
        bootstrapLedger();
        seedHistory("1.0.0");
        markRunning("1.0.0");
        store.finishApply("1.0.0", 1, LedgerStates.SUCCEEDED, 0L, null, null);
        insertChange("1.0.0", 1, "c1", "sql", 0, LedgerStates.SUCCEEDED, LedgerRunKind.APPLY, 1);

        seedHistory("1.1.0");
        seedHistory("1.2.0");
        executeSql("UPDATE nop_db_migration_history SET state = 'MARKED_RAN' WHERE version = '1.2.0'");

        MigrationLedgerScan scan = new MigrationLedgerResidueScanner(store).scan();

        assertFalse(scan.hasResidues(),
                "SUCCEEDED / MARKED_RAN / PENDING are not residual rows: " + scan.getResidues());
        assertNull(scan.getScanFailure());
    }

    @Test
    void testResidueScanSingleResidue() {
        bootstrapLedger();
        markDirty("1.0.0");
        insertChange("1.0.0", 1, "c1", "sql", 0, LedgerStates.SUCCEEDED, LedgerRunKind.APPLY, 1);
        insertChange("1.0.0", 1, "c2", "sql", 1, LedgerStates.FAILED, LedgerRunKind.APPLY, 1);

        MigrationLedgerScan scan = new MigrationLedgerResidueScanner(store).scan();

        assertEquals(1, scan.getResidues().size());
        MigrationLedgerResidue residue = scan.getResidues().get(0);
        assertEquals("1.0.0", residue.getVersion());
        assertEquals(LedgerStates.DIRTY, residue.getState());
        assertEquals(Integer.valueOf(1), residue.getAttempt());
        assertEquals(2, residue.getAttemptChanges().size());
        assertEquals(1, residue.getSuccessPrefixCount());
        assertTrue(scan.hasDirty());
    }

    @Test
    void testResidueScanMultipleResidues() {
        bootstrapLedger();
        markDirty("2.0.0");
        markRollingBack("1.0.0");
        seedHistory("1.5.0");
        markRunning("1.5.0");

        MigrationLedgerScan scan = new MigrationLedgerResidueScanner(store).scan();

        assertEquals(3, scan.getResidues().size());
        assertTrue(scan.hasDirty());
    }

    @Test
    void testResidueScanDetectsUnknownHistoryStateWithoutWritingDirty() {
        bootstrapLedger();
        seedHistory("1.0.0");
        executeSql("UPDATE nop_db_migration_history SET state = 'BOGUS' WHERE version = '1.0.0'");

        NopException error = assertThrows(NopException.class,
                () -> new MigrationLedgerResidueScanner(store).scan());

        assertEquals(ERR_DB_MIGRATION_LEDGER_INCONSISTENT.getErrorCode(), error.getErrorCode());
        assertEquals("BOGUS", error.getParam(ARG_STATE));
        assertEquals("1.0.0", error.getParam(ARG_VERSION));
        assertEquals("BOGUS", store.loadHistory("1.0.0").getState(),
                "an unknown token is reported, never rewritten to DIRTY by the scan");
    }

    @Test
    void testResidueScanDetectsUnknownChangeState() {
        bootstrapLedger();
        markDirty("1.0.0");
        insertChange("1.0.0", 1, "c1", "sql", 0, "WEIRD", LedgerRunKind.APPLY, 1);

        NopException error = assertThrows(NopException.class,
                () -> new MigrationLedgerResidueScanner(store).scan());

        assertEquals(ERR_DB_MIGRATION_LEDGER_INCONSISTENT.getErrorCode(), error.getErrorCode());
        assertEquals("WEIRD", error.getParam(ARG_STATE));
        assertEquals("c1", error.getParam(ARG_CHANGE_ID));
    }

    @Test
    void testResidualRowWithMissingAttemptIsMarkedDirtyAndBlocks() {
        bootstrapLedger();
        seedHistory("1.0.0");
        markRunning("1.0.0");
        executeSql("UPDATE nop_db_migration_history SET attempt = NULL WHERE version = '1.0.0'");

        DbMigrationModel migration = migration("1.0.0", sql("c1", "CREATE TABLE shape_t (id INT)"));
        NopException error = assertThrows(NopException.class, () -> engine.migrate(context(migration)));

        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), error.getErrorCode(),
                "a known state with a malformed attempt is marked DIRTY, then the command stops");
        assertEquals(LedgerStates.DIRTY, store.loadHistory("1.0.0").getState(),
                "the malformed row is conditionally updated to DIRTY (its attempt is left as observed)");
        assertNull(store.loadHistory("1.0.0").getAttempt());
        assertFalse(tableExists("shape_t"), "nothing is executed");

        NopException next = assertThrows(NopException.class,
                () -> engine.migrate(context(migration)));
        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), next.getErrorCode(),
                "the following command is rejected by the global DIRTY contract");
    }

    @Test
    void testChangeReadFailureOnCleanLedgerIsPropagated() {
        bootstrapLedger();
        seedHistory("1.0.0");

        MigrationRecoveryGate gate = new MigrationRecoveryGate(
                new FailingChangeReadStore(jdbcTemplate, QS), engine.getHandlerRegistry());
        NopException error = assertThrows(NopException.class, gate::scan);

        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_HISTORY_QUERY_FAILED.getErrorCode(),
                error.getErrorCode(),
                "without a known residue a failed read can not be reported as a clean ledger");
    }

    @Test
    void testResidueScanExposesCrossAttemptRunningChangeAndGateRejectsIt() {
        bootstrapLedger();
        seedHistory("1.0.0");
        markRunning("1.0.0");
        insertChange("1.0.0", 1, "c1", "sql", 0, LedgerStates.RUNNING, LedgerRunKind.APPLY, 1);
        insertChange("1.0.0", 0, "c0", "sql", 0, LedgerStates.RUNNING, LedgerRunKind.APPLY, 0);

        MigrationLedgerScan scan = new MigrationLedgerResidueScanner(store).scan();
        assertEquals(1, scan.getResidues().size());
        assertEquals(1, scan.getResidues().get(0).getForeignAttemptRunningChanges().size(),
                "a RUNNING row of another attempt is exposed by the read surface");

        MigrationRecoveryGate gate = new MigrationRecoveryGate(store, engine.getHandlerRegistry());
        assertEquals(1, gate.scan().getResidues().size(),
                "the shape problem of a known state is left to the decision table, not thrown away");

        DbMigrationModel migration = migration("1.0.0",
                sql("c1", "CREATE TABLE cross_attempt_t (id INT)"));
        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(context(migration)));
        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), error.getErrorCode());
        assertEquals(LedgerStates.DIRTY, store.loadHistory("1.0.0").getState());
        assertFalse(tableExists("cross_attempt_t"));
    }

    @Test
    void testShapeInconsistencyOfKnownStateIsMarkedDirtyAndBlocks() {
        bootstrapLedger();
        seedHistory("1.0.0");
        markRunning("1.0.0");
        // a RUNNING row after a non-success row violates the success-prefix invariant
        insertChange("1.0.0", 1, "c1", "sql", 0, LedgerStates.SKIPPED, LedgerRunKind.APPLY, 1);
        insertChange("1.0.0", 1, "c2", "sql", 1, LedgerStates.RUNNING, LedgerRunKind.APPLY, 1);

        DbMigrationModel migration = migration("1.0.0",
                sql("c1", "CREATE TABLE shape_a_t (id INT)"),
                sql("c2", "CREATE TABLE shape_b_t (id INT)"));
        NopException error = assertThrows(NopException.class, () -> engine.migrate(context(migration)));

        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), error.getErrorCode());
        assertEquals(LedgerStates.DIRTY, store.loadHistory("1.0.0").getState());
        assertFalse(tableExists("shape_a_t"));
        assertFalse(tableExists("shape_b_t"));

        NopException next = assertThrows(NopException.class,
                () -> engine.migrate(context(migration)));
        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), next.getErrorCode(),
                "the following command is rejected by the global DIRTY contract");
    }

    // ------------------------------------------------------------------
    // global DIRTY gate
    // ------------------------------------------------------------------

    @Test
    void testLaterDirtyBlocksEarlierPendingMigration() {
        bootstrapLedger();
        markDirty("2.0.0");

        DbMigrationModel earlier = migration("1.0.0", sql("e1", "CREATE TABLE earlier_t (id INT)"));
        earlier.setFailOnError(false);
        DbMigrationModel dirtyVersion = migration("2.0.0",
                sql("d1", "CREATE TABLE after_dirty_t (id INT)"));
        MigrationContext context = context(earlier, dirtyVersion);
        context.setFailFast(false);

        NopException error = assertThrows(NopException.class, () -> engine.migrate(context));

        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), error.getErrorCode());
        assertEquals("2.0.0", error.getParam(ARG_VERSION));
        assertEquals(LedgerStates.DIRTY, error.getParam(ARG_STATE));
        assertNotNull(error.getParam(ARG_REPAIR_OPTIONS));
        assertTrue(String.valueOf(error.getParam(ARG_REPAIR_OPTIONS)).contains("no RUNNING row exists"),
                "the model-dependent stage refined the ledger options: "
                        + error.getParam(ARG_REPAIR_OPTIONS));
        assertEquals(Integer.valueOf(1), store.loadHistory("2.0.0").getAttempt(),
                "the dirty row is not modified by the blocked command");
        assertNull(store.loadHistory("1.0.0"),
                "the earlier pending migration is never seeded: no attempt is allocated");
        assertTrue(store.loadChanges("1.0.0", 1).isEmpty(), "no change row of the earlier migration");
        assertFalse(tableExists("earlier_t"), "no DDL of the earlier migration");
        assertFalse(tableExists("after_dirty_t"), "no DDL of the dirty version either");
    }

    @Test
    void testRunningResidueIsBlockedAndNeverReplayed() {
        bootstrapLedger();
        seedHistory("1.0.0");
        markRunning("1.0.0");
        insertChange("1.0.0", 1, "c1", "sql", 0, LedgerStates.RUNNING, LedgerRunKind.APPLY, 1);

        NopException error = assertThrows(NopException.class, () -> engine.migrate(
                context(migration("1.0.0", sql("c1", "CREATE TABLE replay_t (id INT)")))));

        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), error.getErrorCode());
        // Phase 3 recovery classifies the residue: a RUNNING sql change has no guard, so the row
        // is marked DIRTY immediately (the residual state is preserved in the detail).
        assertEquals(LedgerStates.DIRTY, error.getParam(ARG_STATE));
        assertEquals(Integer.valueOf(1), error.getParam(ARG_ATTEMPT));
        assertEquals("c1", error.getParam(ARG_CHANGE_ID));
        assertFalse(tableExists("replay_t"), "a RUNNING residue is never replayed");
        assertEquals(LedgerStates.DIRTY, store.loadHistory("1.0.0").getState());
        assertEquals(LedgerStates.RUNNING, store.loadChanges("1.0.0", 1).get(0).getState());
        assertEquals(1, store.loadChanges("1.0.0", 1).size(), "no new change row is written");
    }

    @Test
    void testRollingBackResidueIsBlocked() {
        bootstrapLedger();
        markRollingBack("1.0.0");
        insertChange("1.0.0", 2, "inv1", "sql", 0, LedgerStates.RUNNING, LedgerRunKind.ROLLBACK, 1);

        NopException error = assertThrows(NopException.class, () -> engine.migrate(
                context(migration("1.0.0", sql("c1", "CREATE TABLE rb_t (id INT)")))));

        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), error.getErrorCode());
        assertEquals(LedgerStates.DIRTY, error.getParam(ARG_STATE));
        assertEquals(Integer.valueOf(2), error.getParam(ARG_ATTEMPT));
        assertEquals(LedgerStates.DIRTY, store.loadHistory("1.0.0").getState(),
                "an unprovable rollback residue is finished as DIRTY");
        assertFalse(tableExists("rb_t"));
    }

    // ------------------------------------------------------------------
    // rollback keeps its own blocking check and writes nothing
    // ------------------------------------------------------------------

    @Test
    void testRollbackRejectsRunningRollingBackAndDirtyWithZeroWrites() {
        bootstrapLedger();
        List<String> states = Arrays.asList(LedgerStates.RUNNING, LedgerStates.ROLLING_BACK, LedgerStates.DIRTY);
        for (int i = 0; i < states.size(); i++) {
            String state = states.get(i);
            String version = "1.0." + i;
            seedHistory(version);
            if (LedgerStates.RUNNING.equals(state)) {
                markRunning(version);
            } else if (LedgerStates.DIRTY.equals(state)) {
                markDirty(version);
            } else {
                markRollingBack(version);
            }

            DbMigrationModel migration = migration(version, sql("c1", "CREATE TABLE rollback_t_" + i + " (id INT)"));
            RollbackDefinition rollback = new RollbackDefinition();
            rollback.setChanges(new ArrayList<>(Collections.singletonList(
                    sql("r1", "DROP TABLE rollback_t_" + i))));
            migration.setRollback(rollback);

            long historyRows = countRows("nop_db_migration_history");
            long changeRows = countRows("nop_db_migration_change");

            NopException error = assertThrows(NopException.class,
                    () -> engine.rollback(migration, context()),
                    "rollback must reject the " + state + " residue");

            assertNotNull(error.getErrorCode());
            assertEquals(state, store.loadHistory(version).getState(), "the residue row is not overwritten");
            assertEquals(historyRows, countRows("nop_db_migration_history"), "zero history writes");
            assertEquals(changeRows, countRows("nop_db_migration_change"), "zero change writes");
            assertFalse(tableExists("rollback_t_" + i), "no DDL was executed");
        }
    }

    // ------------------------------------------------------------------
    // two-stage repair options
    // ------------------------------------------------------------------

    @Test
    void testTwoStageRepairOptionsForExistingDirty() {
        bootstrapLedger();
        markDirty("1.0.0");
        insertChange("1.0.0", 1, "c1", "createTable", 0, LedgerStates.RUNNING, LedgerRunKind.APPLY, 1);
        executeSql("CREATE TABLE probe_stage_t (id INT)");

        DbMigrationModel migration = migration("1.0.0", createTable("c1", "probe_stage_t"));
        MigrationRecoveryGate gate = new MigrationRecoveryGate(store, engine.getHandlerRegistry());

        // stage 1: ledger only
        MigrationRecoveryScan scan = gate.scan();
        RepairOptions stage1 = scan.getOptions("1.0.0");
        assertEquals(NEEDS_EXTERNAL_EVIDENCE, stage1.get(RESUME).getAvailability());
        assertEquals(LEDGER, stage1.get(RESUME).getStage());
        assertEquals(REQUIRES_CONFIRMATION, stage1.get(MARK_APPLIED).getAvailability());
        assertEquals(UNAVAILABLE, stage1.get(COMPENSATE).getAvailability(),
                "there is no successful prefix to compensate");

        // stage 2: model + handler + live guard
        gate.enrich(scan, Collections.singletonList(migration), context());
        RepairOptions stage2 = scan.getOptions("1.0.0");
        assertEquals(AVAILABLE, stage2.get(RESUME).getAvailability(),
                "a single RUNNING change whose guard is satisfied is provably resumable: "
                        + stage2.get(RESUME));
        assertEquals(MODEL, stage2.get(RESUME).getStage());
        assertTrue(stage2.get(RESUME).getReason().contains("guard-proven"));
        assertEquals(REQUIRES_CONFIRMATION, stage2.get(MARK_APPLIED).getAvailability());
    }

    @Test
    void testGuardWithoutEvidenceRefinesResumeToUnavailable() {
        bootstrapLedger();
        markDirty("1.0.0");
        insertChange("1.0.0", 1, "s1", "sql", 0, LedgerStates.RUNNING, LedgerRunKind.APPLY, 1);

        MigrationRecoveryGate gate = new MigrationRecoveryGate(store, engine.getHandlerRegistry());
        MigrationRecoveryScan scan = gate.scan();
        gate.enrich(scan, Collections.singletonList(
                migration("1.0.0", sql("s1", "CREATE TABLE no_guard_t (id INT)"))), context());

        RepairOption resume = scan.getOptions("1.0.0").get(RESUME);
        assertEquals(UNAVAILABLE, resume.getAvailability());
        assertEquals(MODEL, resume.getStage());
        assertTrue(resume.getReason().contains("no guard"), resume.getReason());
    }

    @Test
    void testGuardConflictRefinesResumeToUnavailableWithExpectedAndActual() {
        bootstrapLedger();
        markDirty("1.0.0");
        insertChange("1.0.0", 1, "c1", "createTable", 0, LedgerStates.RUNNING, LedgerRunKind.APPLY, 1);
        // the table exists with a different column type: the guard is CONFLICT
        executeSql("CREATE TABLE probe_conflict_t (id VARCHAR(36))");

        MigrationRecoveryGate gate = new MigrationRecoveryGate(store, engine.getHandlerRegistry());
        MigrationRecoveryScan scan = gate.scan();
        gate.enrich(scan, Collections.singletonList(
                migration("1.0.0", createTable("c1", "probe_conflict_t"))), context());

        RepairOption resume = scan.getOptions("1.0.0").get(RESUME);
        assertEquals(UNAVAILABLE, resume.getAvailability());
        assertTrue(resume.getReason().contains("CONFLICT"), resume.getReason());
        assertTrue(resume.getReason().contains("expected"), resume.getReason());
        assertTrue(resume.getReason().contains("actual"), resume.getReason());
    }

    @Test
    void testScanAndEnrichPerformZeroWrites() {
        bootstrapLedger();
        markDirty("1.0.0");
        insertChange("1.0.0", 1, "c1", "createTable", 0, LedgerStates.RUNNING, LedgerRunKind.APPLY, 1);
        executeSql("CREATE TABLE probe_nowrite_t (id INT)");

        NoWriteLedgerStore noWrite = new NoWriteLedgerStore(jdbcTemplate, QS);
        MigrationRecoveryGate gate = new MigrationRecoveryGate(noWrite, engine.getHandlerRegistry());
        MigrationRecoveryScan scan = gate.scan();
        gate.enrich(scan, Collections.singletonList(
                migration("1.0.0", createTable("c1", "probe_nowrite_t"))), context());

        assertEquals(0, noWrite.getWriteAttempts(), "the gate never writes to the ledger");
    }

    @Test
    void testReadOnlyChangeScanFailureStillBlocksDirtyAndRecordsReason() {
        bootstrapLedger();
        markDirty("1.0.0");

        MigrationRecoveryGate gate = new MigrationRecoveryGate(
                new FailingChangeReadStore(jdbcTemplate, QS), engine.getHandlerRegistry());
        MigrationRecoveryScan scan = gate.scan();

        assertTrue(scan.hasResidues(), "the known DIRTY row still blocks");
        assertNotNull(scan.getScanFailure(), "the read failure is recorded");
        NopException error = gate.blockingError(scan);
        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), error.getErrorCode());
        assertTrue(String.valueOf(error.getParam(ARG_DETAIL)).contains("read-only change scan failed"),
                String.valueOf(error.getParam(ARG_DETAIL)));
        assertEquals(LedgerStates.DIRTY, store.loadHistory("1.0.0").getState());
    }

    // ------------------------------------------------------------------
    // wiring
    // ------------------------------------------------------------------

    @Test
    void testRecoveryGateIsWiredIntoMigrate() {
        RecordingRecoveryGate gate = new RecordingRecoveryGate(store, engine.getHandlerRegistry());
        MigrationEngine recordingEngine = new MigrationEngine() {
            @Override
            protected MigrationRecoveryGate newRecoveryGate(MigrationLedgerStore ledgerStore) {
                return gate;
            }
        };

        recordingEngine.migrate(context(migration("1.0.0", sql("c1", "CREATE TABLE wired_t (id INT)"))));
        assertEquals(1, gate.scans, "the residual scan runs for every migrate");
        assertEquals(0, gate.enrichments, "a clean ledger needs no enrichment");
        assertEquals(0, gate.errors, "a clean ledger is not blocked");

        bootstrapLedger();
        markDirty("2.0.0");
        NopException error = assertThrows(NopException.class, () -> recordingEngine.migrate(
                context(migration("2.0.0", sql("d1", "CREATE TABLE never_wired_t (id INT)")))));
        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), error.getErrorCode());
        assertEquals(2, gate.scans);
        assertEquals(1, gate.enrichments, "a residual row triggers the read-only enrichment");
        assertEquals(1, gate.errors);
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private void bootstrapLedger() {
        new MigrationHistoryManager(jdbcTemplate, QS).ensureHistoryTableExists(dialect);
    }

    private void seedHistory(String version) {
        NopDbMigrationHistory row = store.getLedgerModel().newHistoryEntity();
        row.setVersion(version);
        row.setState(LedgerStates.PENDING);
        row.setAttempt(0);
        row.setAttemptKind(LedgerRunKind.APPLY.name());
        row.setApplyAttempt(0);
        row.setDescription("constructed " + version);
        row.setType("VERSIONED");
        row.setChecksum("checksum-" + version);
        row.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        row.setInstalledBy("test");
        row.setInstalledOn(LocalDateTime.now());
        row.setCreateTime(LocalDateTime.now());
        row.setUpdateTime(LocalDateTime.now());
        store.insertHistoryIfAbsent(row);
    }

    private void markRunning(String version) {
        if (store.loadHistory(version) == null) {
            seedHistory(version);
        }
        store.beginApply(version, LedgerStates.PENDING, 0, false, Collections.emptyMap());
    }

    private void markDirty(String version) {
        markRunning(version);
        store.finishApply(version, 1, LedgerStates.DIRTY, 0L, "test", "constructed dirty");
    }

    private void markRollingBack(String version) {
        markRunning(version);
        store.finishApply(version, 1, LedgerStates.SUCCEEDED, 0L, null, null);
        store.beginRollback(version, 1, Collections.emptyMap());
    }

    private void insertChange(String version, int attempt, String changeId, String changeType,
                              int order, String state, LedgerRunKind runKind, int applyAttempt) {
        NopDbMigrationChange row = store.getLedgerModel().newChangeEntity();
        row.setVersion(version);
        row.setAttempt(attempt);
        row.setChangeId(changeId);
        row.setRunKind(runKind.name());
        row.setApplyAttempt(applyAttempt);
        row.setChangeOrder(order);
        row.setChangeType(changeType);
        row.setState(state);
        row.setChecksum("change-checksum-" + changeId);
        row.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        row.setInstalledOn(LocalDateTime.now());
        store.insertChange(row);
    }

    private MigrationContext context(DbMigrationModel... migrations) {
        MigrationContext context = new MigrationContext();
        // this test deliberately uses the <sql> escape hatch / legacy SQL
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

    private SqlChange sql(String id, String body) {
        SqlChange change = new SqlChange();
        change.setId(id);
        change.setType("sql");
        change.setBody(body);
        return change;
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
        change.setColumns(Collections.singletonList(column));
        return change;
    }

    /**
     * Ledger store that fails the test on any write: the recovery gate must only read.
     */
    private static final class NoWriteLedgerStore extends MigrationLedgerStore {
        private int writeAttempts;

        NoWriteLedgerStore(IJdbcTemplate jdbcTemplate, String querySpace) {
            super(jdbcTemplate, querySpace);
        }

        int getWriteAttempts() {
            return writeAttempts;
        }

        @Override
        public void insertHistoryIfAbsent(NopDbMigrationHistory seed) {
            writeAttempts++;
            throw new AssertionError("the recovery gate must not insert a history row");
        }

        @Override
        public int beginApply(String version, String expectedState, int expectedAttempt,
                              boolean repeatable, Map<String, Object> metadata) {
            writeAttempts++;
            throw new AssertionError("the recovery gate must not begin an attempt");
        }

        @Override
        public void finishApply(String version, int attempt, String terminalState, long executionTime,
                                String errorCode, String errorMessage) {
            writeAttempts++;
            throw new AssertionError("the recovery gate must not finish an attempt");
        }

        @Override
        public int beginRollback(String version, int expectedAttempt, Map<String, Object> metadata) {
            writeAttempts++;
            throw new AssertionError("the recovery gate must not begin a rollback");
        }

        @Override
        public void finishRollback(String version, int attempt, String terminalState,
                                   long executionTime, String errorCode, String errorMessage) {
            writeAttempts++;
            throw new AssertionError("the recovery gate must not finish a rollback");
        }

        @Override
        public void resetToPending(String version, int attempt) {
            writeAttempts++;
            throw new AssertionError("the recovery gate must not reset a row");
        }

        @Override
        public void insertChange(NopDbMigrationChange row) {
            writeAttempts++;
            throw new AssertionError("the recovery gate must not insert a change row");
        }

        @Override
        public void finishChange(NopDbMigrationChange row, String newState, Long executionTime,
                                 String errorCode, String errorMessage) {
            writeAttempts++;
            throw new AssertionError("the recovery gate must not finish a change");
        }
    }

    /**
     * Ledger store whose change-row read fails: a known DIRTY history row must still block.
     */
    private static final class FailingChangeReadStore extends MigrationLedgerStore {
        FailingChangeReadStore(IJdbcTemplate jdbcTemplate, String querySpace) {
            super(jdbcTemplate, querySpace);
        }

        @Override
        public List<NopDbMigrationChange> loadAllChanges() {
            throw new NopException(DbMigrationErrors.ERR_DB_MIGRATION_HISTORY_QUERY_FAILED);
        }
    }

    /**
     * Gate that records which stage ran, to prove the scan is wired into migrate and not only
     * a standalone method.
     */
    private static final class RecordingRecoveryGate extends MigrationRecoveryGate {
        private int scans;
        private int enrichments;
        private int errors;

        RecordingRecoveryGate(MigrationLedgerStore store, MigrationHandlerRegistry handlers) {
            super(store, handlers);
        }

        @Override
        public MigrationRecoveryScan scan() {
            scans++;
            return super.scan();
        }

        @Override
        public void enrich(MigrationRecoveryScan scan, List<DbMigrationModel> migrations,
                           MigrationContext context) {
            enrichments++;
            super.enrich(scan, migrations, context);
        }

        @Override
        public NopException blockingError(MigrationRecoveryScan scan) {
            errors++;
            return super.blockingError(scan);
        }
    }
}
