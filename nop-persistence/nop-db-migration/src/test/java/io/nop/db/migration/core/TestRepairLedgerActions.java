/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.exceptions.ErrorCode;
import io.nop.commons.type.StdSqlType;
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
import io.nop.db.migration.model.SqlChange;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CHECKSUM_MISMATCH;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_MIGRATION_DIRTY;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_REPAIR_CONFIRMATION_REQUIRED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE;
import static io.nop.db.migration.core.RepairOption.Availability.REQUIRES_CONFIRMATION;
import static io.nop.db.migration.core.RepairOption.Kind.ALIGN_CHECKSUM;
import static io.nop.db.migration.core.RepairOption.Kind.MARK_APPLIED;
import static io.nop.db.migration.core.RepairOption.Kind.REMOVE_FAILED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The ledger-only repair actions of plan Phase 2:
 *
 * <ul>
 *   <li>{@code --mark-applied}: {@code DIRTY} + confirmation -> {@code SUCCEEDED} + {@code fake=true},
 *       no business statement, change rows kept;</li>
 *   <li>{@code --align-checksum}: recomputes with the stored checksum version and writes only
 *       checksum values; state, attempt and checksum version stay unchanged;</li>
 *   <li>{@code --remove-failed}: deletes the failed APPLY attempt rows and their compensation
 *       rows and returns the history row to {@code PENDING}.</li>
 * </ul>
 *
 * <p>Every negative case asserts a typed error and an unchanged ledger; the actions are always
 * reached through the one public repair entry, never by calling the ledger methods directly.</p>
 */
class TestRepairLedgerActions extends AbstractMigrationTestCase {

    private static final String QS = "default";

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

    // ==================================================================
    // --mark-applied
    // ==================================================================

    @Test
    void testMarkAppliedMarksDirtyAsFakeSucceeded() {
        executeSql("CREATE TABLE mark_applied_counter (n INT)");
        DbMigrationModel migration = migration("1.0.0",
                sql("c1", "INSERT INTO mark_applied_counter(n) VALUES (1)"));
        seedPending(migration);
        markRunning("1.0.0");
        insertModelChange(migration, 0, LedgerStates.FAILED, LedgerRunKind.APPLY, 1, 1);
        markDirty("1.0.0");

        MigrationRepairResult result = engine.repair(
                MigrationRepairRequest.of(MARK_APPLIED, "1.0.0").withConfirmation(), context(migration));

        NopDbMigrationHistory history = history("1.0.0");
        assertEquals(LedgerStates.SUCCEEDED, history.getState());
        assertEquals(Boolean.TRUE, history.getFake());
        assertNull(history.getErrorCode());
        assertNull(history.getErrorMessage());
        assertEquals(Integer.valueOf(1), history.getAttempt(), "the attempt is kept, not reallocated");
        assertEquals(0, countRows("mark_applied_counter"), "mark-applied executes no DML probe");
        assertEquals(1, changeRows("1.0.0", 1).size(), "the change rows are kept as audit");
        assertEquals(MARK_APPLIED, result.getAction());
        assertEquals(LedgerStates.DIRTY, result.getSourceState());
        assertEquals(LedgerStates.SUCCEEDED, result.getTerminalState());
        assertTrue(result.isFake());

        engine.migrate(context(migration));
        assertEquals(0, countRows("mark_applied_counter"),
                "the fake-applied version is skipped by the next migrate, never executed");
        assertHistory("1.0.0", LedgerStates.SUCCEEDED, 1);
    }

    @Test
    void testMarkAppliedRequiresConfirmation() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "mark_confirm_t"));
        seedPending(migration);
        markRunning("1.0.0");
        insertModelChange(migration, 0, LedgerStates.FAILED, LedgerRunKind.APPLY, 1, 1);
        markDirty("1.0.0");

        assertRepairRejected(MigrationRepairRequest.of(MARK_APPLIED, "1.0.0"),
                ERR_DB_MIGRATION_REPAIR_CONFIRMATION_REQUIRED, context(migration));

        assertHistory("1.0.0", LedgerStates.DIRTY, 1);
        assertEquals(1, changeRows("1.0.0", 1).size());
    }

    @Test
    void testMarkAppliedRejectsRunningChangeRow() {
        DbMigrationModel migration = migration("1.0.0",
                createTable("c1", "mark_running_a_t"), createTable("c2", "mark_running_b_t"));
        seedPending(migration);
        markRunning("1.0.0");
        insertModelChange(migration, 0, LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);
        markDirty("1.0.0");

        NopException error = assertRepairRejected(
                MigrationRepairRequest.of(MARK_APPLIED, "1.0.0").withConfirmation(),
                ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE, context(migration));
        assertTrue(String.valueOf(error.getParam(ARG_DETAIL)).contains("RUNNING"),
                String.valueOf(error.getParam(ARG_DETAIL)));

        assertHistory("1.0.0", LedgerStates.DIRTY, 1);
        assertEquals(LedgerStates.RUNNING, changeRows("1.0.0", 1).get(0).getState());
    }

    @Test
    void testMarkAppliedRejectsCompensatedForwardRow() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "mark_compensated_t"));
        seedPending(migration);
        markRunning("1.0.0");
        insertModelChange(migration, 0, LedgerStates.COMPENSATED, LedgerRunKind.APPLY, 1, 1);
        markDirty("1.0.0");

        assertRepairRejected(MigrationRepairRequest.of(MARK_APPLIED, "1.0.0").withConfirmation(),
                ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE, context(migration));

        assertHistory("1.0.0", LedgerStates.DIRTY, 1);
        assertEquals(LedgerStates.COMPENSATED, changeRows("1.0.0", 1).get(0).getState());
    }

    @Test
    void testMarkAppliedRejectsUnfinishedInverseRow() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "mark_inverse_t"));
        seedPending(migration);
        markRunning("1.0.0");
        insertModelChange(migration, 0, LedgerStates.FAILED, LedgerRunKind.APPLY, 1, 1);
        insertRawChange("1.0.0", 2, "inv-c1", "createTable", 0, LedgerStates.RUNNING,
                LedgerRunKind.ROLLBACK, 1, "inv-checksum");
        markDirty("1.0.0");

        assertRepairRejected(MigrationRepairRequest.of(MARK_APPLIED, "1.0.0").withConfirmation(),
                ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE, context(migration));

        assertHistory("1.0.0", LedgerStates.DIRTY, 1);
        assertEquals(1, changeRows("1.0.0", 2).size());
    }

    @Test
    void testMarkAppliedRejectsNonDirtyState() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "mark_failed_t"));
        seedPending(migration);
        markRunning("1.0.0");
        insertModelChange(migration, 0, LedgerStates.FAILED, LedgerRunKind.APPLY, 1, 1);
        markFailed("1.0.0");

        assertRepairRejected(MigrationRepairRequest.of(MARK_APPLIED, "1.0.0").withConfirmation(),
                ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE, context(migration));

        assertHistory("1.0.0", LedgerStates.FAILED, 1);
    }

    @Test
    void testMarkAppliedSecondCallIsTypedNoOp() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "mark_twice_t"));
        seedPending(migration);
        markRunning("1.0.0");
        insertModelChange(migration, 0, LedgerStates.FAILED, LedgerRunKind.APPLY, 1, 1);
        markDirty("1.0.0");
        MigrationRepairRequest request = MigrationRepairRequest.of(MARK_APPLIED, "1.0.0").withConfirmation();
        engine.repair(request, context(migration));

        assertRepairRejected(request, ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE, context(migration));

        assertHistory("1.0.0", LedgerStates.SUCCEEDED, 1);
        assertEquals(Boolean.TRUE, history("1.0.0").getFake());
    }

    @Test
    void testMarkAppliedOnRepeatableMigration() {
        DbMigrationModel migration = migration("R__seed_rows", createTable("c1", "mark_repeatable_t"));
        seedPending(migration);
        markRunning("R__seed_rows");
        // the repeatable identity is the version key of the history row
        NopDbMigrationHistory row = history("R__seed_rows");
        assertEquals("R__seed_rows", row.getVersion());
        insertModelChange(migration, 0, LedgerStates.FAILED, LedgerRunKind.APPLY, 1, 1);
        markDirty("R__seed_rows");

        MigrationRepairResult result = engine.repair(
                MigrationRepairRequest.of(MARK_APPLIED, "R__seed_rows").withConfirmation(), context(migration));

        assertEquals(LedgerStates.SUCCEEDED, history("R__seed_rows").getState());
        assertEquals(Boolean.TRUE, history("R__seed_rows").getFake());
        assertTrue(result.isFake());
    }

    @Test
    void testMarkAppliedAuditLineIsStructured() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "mark_audit_t"));
        seedPending(migration);
        markRunning("1.0.0");
        insertModelChange(migration, 0, LedgerStates.FAILED, LedgerRunKind.APPLY, 1, 1);
        markDirty("1.0.0");

        String audit = captureRepairAudit(() -> engine.repair(
                MigrationRepairRequest.of(MARK_APPLIED, "1.0.0").withConfirmation(), context(migration)));

        assertTrue(audit.contains("action=MARK_APPLIED"), audit);
        assertTrue(audit.contains("version=1.0.0"), audit);
        assertTrue(audit.contains("sourceState=DIRTY"), audit);
        assertTrue(audit.contains("terminalState=SUCCEEDED"), audit);
        assertTrue(audit.contains("fake=true"), audit);
        assertTrue(audit.contains("confirmed=true"), audit);
        assertTrue(audit.contains("installedBy=test-user"), audit);
        assertFalse(audit.contains("before-image"), "the audit never logs before-image content: " + audit);
    }

    // ==================================================================
    // --align-checksum
    // ==================================================================

    @Test
    void testAlignChecksumRewritesOnlyChecksumValues() {
        DbMigrationModel migration = migration("1.0.0",
                createTable("c1", "align_a_t"), createTable("c2", "align_b_t"), createTable("c3", "align_c_t"));
        seedHistory("1.0.0", LedgerStates.SUCCEEDED, 1, 1, "stale-history", MigrationChecksumAlgorithms.currentVersion());
        insertModelChangeWithChecksum(migration, 0, LedgerStates.SUCCEEDED, LedgerRunKind.APPLY, 1, 1, "stale-0");
        insertModelChangeWithChecksum(migration, 1, LedgerStates.ALREADY_SATISFIED, LedgerRunKind.APPLY, 1, 1, "stale-1");
        insertModelChangeWithChecksum(migration, 2, LedgerStates.FAILED, LedgerRunKind.APPLY, 1, 1, "keep-failed");

        MigrationRepairResult result = engine.repair(
                MigrationRepairRequest.of(ALIGN_CHECKSUM, "1.0.0").withConfirmation(), context(migration));

        NopDbMigrationHistory history = history("1.0.0");
        assertEquals(MigrationChecksumAlgorithms.checksum(
                MigrationChecksumAlgorithms.currentVersion(), migration), history.getChecksum());
        assertEquals(MigrationChecksumAlgorithms.currentVersion(), history.getChecksumVersion(),
                "the checksum version is never upgraded by an alignment");
        assertEquals(LedgerStates.SUCCEEDED, history.getState());
        assertEquals(Integer.valueOf(1), history.getAttempt());
        assertEquals(Integer.valueOf(1), history.getApplyAttempt());

        List<NopDbMigrationChange> rows = changeRows("1.0.0", 1);
        assertEquals(changeChecksum(migration, 0), rows.get(0).getChecksum());
        assertEquals(changeChecksum(migration, 1), rows.get(1).getChecksum());
        assertEquals("keep-failed", rows.get(2).getChecksum(),
                "a FAILED row keeps the failure evidence");
        assertEquals(MigrationChecksumAlgorithms.currentVersion(), rows.get(0).getChecksumVersion());
        assertFalse(tableExists("align_a_t"), "align-checksum executes no business statement");
        assertEquals(ALIGN_CHECKSUM, result.getAction());
        assertEquals(LedgerStates.SUCCEEDED, result.getTerminalState());
    }

    @Test
    void testAlignChecksumForMarkedRanWithoutApplyRows() {
        DbMigrationModel migration = migration("2.0.0", createTable("c1", "align_marked_t"));
        seedHistory("2.0.0", LedgerStates.MARKED_RAN, null, null, "stale-history",
                MigrationChecksumAlgorithms.currentVersion());

        engine.repair(MigrationRepairRequest.of(ALIGN_CHECKSUM, "2.0.0").withConfirmation(),
                context(migration));

        NopDbMigrationHistory history = history("2.0.0");
        assertEquals(MigrationChecksumAlgorithms.checksum(
                MigrationChecksumAlgorithms.currentVersion(), migration), history.getChecksum());
        assertEquals(LedgerStates.MARKED_RAN, history.getState());
        assertNull(history.getAttempt(), "a row without an attempt keeps its absent attempt");
        assertTrue(store.loadAllChanges().isEmpty(), "no change row is fabricated for a MARKED_RAN row");
    }

    @Test
    void testAlignChecksumUnblocksMigrate() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "align_e2e_t"));
        seedHistory("1.0.0", LedgerStates.SUCCEEDED, 1, 1, "stale-history",
                MigrationChecksumAlgorithms.currentVersion());
        insertModelChange(migration, 0, LedgerStates.SUCCEEDED, LedgerRunKind.APPLY, 1, 1);

        NopException mismatch = assertThrows(NopException.class, () -> engine.migrate(context(migration)));
        assertEquals(ERR_DB_MIGRATION_CHECKSUM_MISMATCH.getErrorCode(), mismatch.getErrorCode());

        engine.repair(MigrationRepairRequest.of(ALIGN_CHECKSUM, "1.0.0").withConfirmation(),
                context(migration));

        assertEquals(0, engine.migrate(context(migration)).getExecutedCount(),
                "after the alignment the applied row is accepted without re-execution");
        assertHistory("1.0.0", LedgerStates.SUCCEEDED, 1);
    }

    @Test
    void testAlignChecksumRequiresConfirmation() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "align_confirm_t"));
        seedHistory("1.0.0", LedgerStates.SUCCEEDED, 1, 1, "stale-history",
                MigrationChecksumAlgorithms.currentVersion());

        assertRepairRejected(MigrationRepairRequest.of(ALIGN_CHECKSUM, "1.0.0"),
                ERR_DB_MIGRATION_REPAIR_CONFIRMATION_REQUIRED, context(migration));

        assertEquals("stale-history", history("1.0.0").getChecksum());
    }

    @Test
    void testAlignChecksumRejectsRepeatableMigration() {
        DbMigrationModel migration = migration("R__align_repeatable", createTable("c1", "align_rep_t"));
        seedHistory("R__align_repeatable", LedgerStates.SUCCEEDED, 1, 1, "stale-history",
                MigrationChecksumAlgorithms.currentVersion());

        assertRepairRejected(MigrationRepairRequest.of(ALIGN_CHECKSUM, "R__align_repeatable").withConfirmation(),
                ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE, context(migration));

        assertEquals("stale-history", history("R__align_repeatable").getChecksum());
    }

    @Test
    void testAlignChecksumRejectsAlreadyEqual() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "align_equal_t"));
        seedHistory("1.0.0", LedgerStates.SUCCEEDED, 1, 1,
                MigrationChecksumAlgorithms.checksum(MigrationChecksumAlgorithms.currentVersion(), migration),
                MigrationChecksumAlgorithms.currentVersion());

        NopException error = assertRepairRejected(
                MigrationRepairRequest.of(ALIGN_CHECKSUM, "1.0.0").withConfirmation(),
                ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE, context(migration));
        assertTrue(String.valueOf(error.getParam(ARG_DETAIL)).contains("already"),
                String.valueOf(error.getParam(ARG_DETAIL)));
    }

    @Test
    void testAlignChecksumSecondCallIsTypedNoOp() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "align_twice_t"));
        seedHistory("1.0.0", LedgerStates.SUCCEEDED, 1, 1, "stale-history",
                MigrationChecksumAlgorithms.currentVersion());
        MigrationRepairRequest request = MigrationRepairRequest.of(ALIGN_CHECKSUM, "1.0.0").withConfirmation();
        engine.repair(request, context(migration));

        assertRepairRejected(request, ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE, context(migration));

        assertEquals(MigrationChecksumAlgorithms.checksum(
                MigrationChecksumAlgorithms.currentVersion(), migration), history("1.0.0").getChecksum());
    }

    @Test
    void testAlignChecksumAuditLineShowsBeforeAndAfter() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "align_audit_t"));
        seedHistory("1.0.0", LedgerStates.SUCCEEDED, 1, 1, "stale-history",
                MigrationChecksumAlgorithms.currentVersion());

        String audit = captureRepairAudit(() -> engine.repair(
                MigrationRepairRequest.of(ALIGN_CHECKSUM, "1.0.0").withConfirmation(), context(migration)));

        assertTrue(audit.contains("action=ALIGN_CHECKSUM"), audit);
        assertTrue(audit.contains("version=1.0.0"), audit);
        assertTrue(audit.contains("checksumBefore=stale-history"), audit);
        assertTrue(audit.contains("checksumAfter=" + MigrationChecksumAlgorithms.checksum(
                MigrationChecksumAlgorithms.currentVersion(), migration)), audit);
        assertTrue(audit.contains("confirmed=true"), audit);
    }

    @Test
    void testAlignChecksumRejectsLegacyOrUnregisteredVersion() {
        DbMigrationModel legacy = migration("1.0.0", createTable("c1", "align_legacy_t"));
        seedHistory("1.0.0", LedgerStates.SUCCEEDED, 1, 1, "stale-history",
                LedgerChecksumVersions.LEGACY_UNKNOWN);
        assertRepairRejected(MigrationRepairRequest.of(ALIGN_CHECKSUM, "1.0.0").withConfirmation(),
                ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE, context(legacy));
        assertEquals("stale-history", history("1.0.0").getChecksum());

        DbMigrationModel unknown = migration("2.0.0", createTable("c1", "align_unknown_t"));
        seedHistory("2.0.0", LedgerStates.SUCCEEDED, 1, 1, "stale-history", "V9");
        assertRepairRejected(MigrationRepairRequest.of(ALIGN_CHECKSUM, "2.0.0").withConfirmation(),
                ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE, context(unknown));
        assertEquals("stale-history", history("2.0.0").getChecksum());
    }

    @Test
    void testAlignChecksumRejectsRunningChangeRow() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "align_running_t"));
        seedHistory("1.0.0", LedgerStates.DIRTY, 1, 1, "stale-history",
                MigrationChecksumAlgorithms.currentVersion());
        insertModelChange(migration, 0, LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);

        assertRepairRejected(MigrationRepairRequest.of(ALIGN_CHECKSUM, "1.0.0").withConfirmation(),
                ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE, context(migration));

        assertEquals("stale-history", history("1.0.0").getChecksum());
        assertEquals(LedgerStates.RUNNING, changeRows("1.0.0", 1).get(0).getState());
    }

    @Test
    void testAlignChecksumRejectsRunningOrRolledBackHistory() {
        DbMigrationModel running = migration("1.0.0", createTable("c1", "align_state_running_t"));
        seedHistory("1.0.0", LedgerStates.RUNNING, 1, 1, "stale-history",
                MigrationChecksumAlgorithms.currentVersion());
        assertRepairRejected(MigrationRepairRequest.of(ALIGN_CHECKSUM, "1.0.0").withConfirmation(),
                ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE, context(running));

        DbMigrationModel rolledBack = migration("2.0.0", createTable("c1", "align_state_rolled_t"));
        seedHistory("2.0.0", LedgerStates.ROLLED_BACK, 2, 1, "stale-history",
                MigrationChecksumAlgorithms.currentVersion());
        assertRepairRejected(MigrationRepairRequest.of(ALIGN_CHECKSUM, "2.0.0").withConfirmation(),
                ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE, context(rolledBack));

        assertEquals("stale-history", history("1.0.0").getChecksum());
        assertEquals("stale-history", history("2.0.0").getChecksum());
    }

    @Test
    void testAlignChecksumRejectsMissingRowOrModel() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "align_missing_t"));

        assertRepairRejected(MigrationRepairRequest.of(ALIGN_CHECKSUM, "1.0.0").withConfirmation(),
                ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE, context(migration));

        seedHistory("1.0.0", LedgerStates.SUCCEEDED, 1, 1, "stale-history",
                MigrationChecksumAlgorithms.currentVersion());
        assertRepairRejected(MigrationRepairRequest.of(ALIGN_CHECKSUM, "1.0.0").withConfirmation(),
                ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE, context());

        assertEquals("stale-history", history("1.0.0").getChecksum());
    }

    @Test
    void testAlignChecksumOptionIsOnlyGeneratedWhenD13Holds() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "align_option_t"));
        MigrationRecoveryGate gate = new MigrationRecoveryGate(store, engine.getHandlerRegistry());

        RepairOptions options = new RepairOptions();
        gate.enrichOptions(residue(historyEntity("1.0.0", LedgerStates.DIRTY, 1, 1, "stale-history",
                MigrationChecksumAlgorithms.currentVersion())), migration, options, context(migration));
        assertTrue(options.has(ALIGN_CHECKSUM));
        assertEquals(REQUIRES_CONFIRMATION, options.get(ALIGN_CHECKSUM).getAvailability());

        RepairOptions equal = new RepairOptions();
        gate.enrichOptions(residue(historyEntity("1.0.0", LedgerStates.DIRTY, 1, 1,
                        MigrationChecksumAlgorithms.checksum(
                                MigrationChecksumAlgorithms.currentVersion(), migration),
                        MigrationChecksumAlgorithms.currentVersion())),
                migration, equal, context(migration));
        assertFalse(equal.has(ALIGN_CHECKSUM), "nothing to align is not an option");

        RepairOptions repeatable = new RepairOptions();
        gate.enrichOptions(residue(historyEntity("R__repeat", LedgerStates.DIRTY, 1, 1, "stale-history",
                        MigrationChecksumAlgorithms.currentVersion())),
                migration("R__repeat", createTable("c1", "align_option_t")),
                repeatable, context(migration));
        assertFalse(repeatable.has(ALIGN_CHECKSUM));

        RepairOptions runningRow = new RepairOptions();
        gate.enrichOptions(residue(historyEntity("1.0.0", LedgerStates.DIRTY, 1, 1, "stale-history",
                        MigrationChecksumAlgorithms.currentVersion()),
                        Collections.singletonList(rawChange("1.0.0", 1, "c1", LedgerStates.RUNNING,
                                LedgerRunKind.APPLY, 1, 0))),
                migration, runningRow, context(migration));
        assertFalse(runningRow.has(ALIGN_CHECKSUM), "a RUNNING change row blocks the alignment");
    }

    // ==================================================================
    // --remove-failed
    // ==================================================================

    @Test
    void testRemoveFailedDeletesAttemptAndReturnsToPending() {
        DbMigrationModel migration = migration("1.0.0",
                createTable("c1", "remove_a_t"), createTable("c2", "remove_b_t"));
        seedHistory("1.0.0", LedgerStates.DIRTY, 2, 2, "ledger-checksum",
                MigrationChecksumAlgorithms.currentVersion());
        insertModelChange(migration, 0, LedgerStates.SUCCEEDED, LedgerRunKind.APPLY, 1, 1);
        insertModelChange(migration, 0, LedgerStates.FAILED, LedgerRunKind.APPLY, 2, 2);
        insertModelChange(migration, 1, LedgerStates.SKIPPED, LedgerRunKind.APPLY, 2, 2);

        MigrationRepairResult result = engine.repair(
                MigrationRepairRequest.of(REMOVE_FAILED, "1.0.0").withConfirmation(), context(migration));

        NopDbMigrationHistory history = history("1.0.0");
        assertEquals(LedgerStates.PENDING, history.getState());
        assertEquals(Integer.valueOf(2), history.getAttempt(), "the attempt sequence is kept");
        assertNull(history.getErrorCode());
        assertNull(history.getErrorMessage());
        assertTrue(changeRows("1.0.0", 2).isEmpty(), "the failed attempt rows are deleted");
        assertEquals(1, changeRows("1.0.0", 1).size(), "another attempt is not touched");
        assertEquals(REMOVE_FAILED, result.getAction());
        assertEquals(LedgerStates.PENDING, result.getTerminalState());

        engine.migrate(context(migration));
        assertEquals(LedgerStates.SUCCEEDED, history("1.0.0").getState());
        assertEquals(Integer.valueOf(3), history("1.0.0").getAttempt(),
                "the next apply continues the attempt sequence instead of reusing the deleted one");
        assertTrue(tableExists("remove_a_t"));
        assertTrue(tableExists("remove_b_t"));
    }

    @Test
    void testRemoveFailedAllowsCompensatedPrefixAndDeletesInverseRows() {
        DbMigrationModel migration = migration("1.0.0",
                createTable("c1", "remove_comp_a_t"), createTable("c2", "remove_comp_b_t"));
        seedHistory("1.0.0", LedgerStates.DIRTY, 1, 1, "ledger-checksum",
                MigrationChecksumAlgorithms.currentVersion());
        insertModelChange(migration, 0, LedgerStates.COMPENSATED, LedgerRunKind.APPLY, 1, 1);
        insertModelChange(migration, 1, LedgerStates.ALREADY_SATISFIED, LedgerRunKind.APPLY, 1, 1);
        insertRawChange("1.0.0", 2, "inv-c1", "createTable", 0, LedgerStates.SUCCEEDED,
                LedgerRunKind.ROLLBACK, 1, "inv-checksum");

        engine.repair(MigrationRepairRequest.of(REMOVE_FAILED, "1.0.0").withConfirmation(),
                context(migration));

        assertEquals(LedgerStates.PENDING, history("1.0.0").getState());
        assertTrue(store.loadAllChanges().isEmpty(),
                "the APPLY rows and the inverse rows that compensated them are deleted");
    }

    @Test
    void testRemoveFailedOnRepeatableMigration() {
        DbMigrationModel migration = migration("R__remove_repeatable", createTable("c1", "remove_rep_t"));
        seedHistory("R__remove_repeatable", LedgerStates.FAILED, 1, 1, "ledger-checksum",
                MigrationChecksumAlgorithms.currentVersion());
        insertModelChange(migration, 0, LedgerStates.FAILED, LedgerRunKind.APPLY, 1, 1);

        engine.repair(MigrationRepairRequest.of(REMOVE_FAILED, "R__remove_repeatable").withConfirmation(),
                context(migration));

        assertEquals(LedgerStates.PENDING, history("R__remove_repeatable").getState());
        assertTrue(changeRows("R__remove_repeatable", 1).isEmpty());
    }

    @Test
    void testRemoveFailedWorksWithoutAMigrationModel() {
        // the ledger knows the version even when its migration file is gone: removing a failed
        // attempt is a ledger-only action and does not require the model
        seedHistory("9.9.9", LedgerStates.DIRTY, 1, 1, "ledger-checksum",
                MigrationChecksumAlgorithms.currentVersion());
        insertRawChange("9.9.9", 1, "c1", "createTable", 0, LedgerStates.FAILED,
                LedgerRunKind.APPLY, 1, "row-checksum");

        engine.repair(MigrationRepairRequest.of(REMOVE_FAILED, "9.9.9").withConfirmation(), context());

        assertEquals(LedgerStates.PENDING, history("9.9.9").getState());
        assertTrue(changeRows("9.9.9", 1).isEmpty());
    }

    @Test
    void testRemoveFailedRequiresConfirmation() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "remove_confirm_t"));
        seedHistory("1.0.0", LedgerStates.DIRTY, 1, 1, "ledger-checksum",
                MigrationChecksumAlgorithms.currentVersion());
        insertModelChange(migration, 0, LedgerStates.FAILED, LedgerRunKind.APPLY, 1, 1);

        assertRepairRejected(MigrationRepairRequest.of(REMOVE_FAILED, "1.0.0"),
                ERR_DB_MIGRATION_REPAIR_CONFIRMATION_REQUIRED, context(migration));

        assertHistory("1.0.0", LedgerStates.DIRTY, 1);
        assertEquals(1, changeRows("1.0.0", 1).size());
    }

    @Test
    void testRemoveFailedRejectsUncompensatedSucceededRow() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "remove_success_t"));
        seedHistory("1.0.0", LedgerStates.DIRTY, 1, 1, "ledger-checksum",
                MigrationChecksumAlgorithms.currentVersion());
        insertModelChange(migration, 0, LedgerStates.SUCCEEDED, LedgerRunKind.APPLY, 1, 1);

        assertRepairRejected(MigrationRepairRequest.of(REMOVE_FAILED, "1.0.0").withConfirmation(),
                ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE, context(migration));

        assertHistory("1.0.0", LedgerStates.DIRTY, 1);
        assertEquals(1, changeRows("1.0.0", 1).size());
    }

    @Test
    void testRemoveFailedRejectsCompensationFailed() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "remove_comp_failed_t"));
        seedHistory("1.0.0", LedgerStates.DIRTY, 1, 1, "ledger-checksum",
                MigrationChecksumAlgorithms.currentVersion());
        insertModelChange(migration, 0, LedgerStates.COMPENSATION_FAILED, LedgerRunKind.APPLY, 1, 1);

        assertRepairRejected(MigrationRepairRequest.of(REMOVE_FAILED, "1.0.0").withConfirmation(),
                ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE, context(migration));

        assertHistory("1.0.0", LedgerStates.DIRTY, 1);
    }

    @Test
    void testRemoveFailedRejectsRunningRow() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "remove_running_t"));
        seedHistory("1.0.0", LedgerStates.DIRTY, 1, 1, "ledger-checksum",
                MigrationChecksumAlgorithms.currentVersion());
        insertModelChange(migration, 0, LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);

        assertRepairRejected(MigrationRepairRequest.of(REMOVE_FAILED, "1.0.0").withConfirmation(),
                ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE, context(migration));

        assertHistory("1.0.0", LedgerStates.DIRTY, 1);
    }

    @Test
    void testRemoveFailedRejectsUnfinishedInverseRow() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "remove_inverse_t"));
        seedHistory("1.0.0", LedgerStates.DIRTY, 1, 1, "ledger-checksum",
                MigrationChecksumAlgorithms.currentVersion());
        insertModelChange(migration, 0, LedgerStates.FAILED, LedgerRunKind.APPLY, 1, 1);
        insertRawChange("1.0.0", 2, "inv-c1", "createTable", 0, LedgerStates.FAILED,
                LedgerRunKind.ROLLBACK, 1, "inv-checksum");

        assertRepairRejected(MigrationRepairRequest.of(REMOVE_FAILED, "1.0.0").withConfirmation(),
                ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE, context(migration));

        assertHistory("1.0.0", LedgerStates.DIRTY, 1);
        assertEquals(1, changeRows("1.0.0", 1).size());
        assertEquals(1, changeRows("1.0.0", 2).size());
    }

    @Test
    void testRemoveFailedSecondCallIsTypedNoOp() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "remove_twice_t"));
        seedHistory("1.0.0", LedgerStates.DIRTY, 1, 1, "ledger-checksum",
                MigrationChecksumAlgorithms.currentVersion());
        insertModelChange(migration, 0, LedgerStates.FAILED, LedgerRunKind.APPLY, 1, 1);
        MigrationRepairRequest request = MigrationRepairRequest.of(REMOVE_FAILED, "1.0.0").withConfirmation();
        engine.repair(request, context(migration));

        assertRepairRejected(request, ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE, context(migration));

        assertEquals(LedgerStates.PENDING, history("1.0.0").getState());
    }

    // ==================================================================
    // repair-only edges never leak into the normal command surface
    // ==================================================================

    @Test
    void testMigrateStillBlocksDirtyRow() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "migrate_dirty_t"));
        seedHistory("1.0.0", LedgerStates.DIRTY, 1, 1, "ledger-checksum",
                MigrationChecksumAlgorithms.currentVersion());
        insertModelChange(migration, 0, LedgerStates.FAILED, LedgerRunKind.APPLY, 1, 1);

        NopException error = assertThrows(NopException.class, () -> engine.migrate(context(migration)));

        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), error.getErrorCode());
        assertHistory("1.0.0", LedgerStates.DIRTY, 1);
        assertFalse(tableExists("migrate_dirty_t"));
    }

    // ==================================================================
    // helpers
    // ==================================================================

    private NopException assertRepairRejected(MigrationRepairRequest request, ErrorCode code,
                                              MigrationContext context) {
        NopException error = assertThrows(NopException.class, () -> engine.repair(request, context));
        assertEquals(code.getErrorCode(), error.getErrorCode());
        return error;
    }

    private String captureRepairAudit(Runnable action) {
        Logger logger = (Logger) LoggerFactory.getLogger(MigrationEngine.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            action.run();
        } finally {
            logger.detachAppender(appender);
        }
        return appender.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .filter(message -> message.contains("nop.db-migration.repair:"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no repair audit line: " + appender.list));
    }

    private void assertHistory(String version, String state, int attempt) {
        NopDbMigrationHistory row = history(version);
        assertEquals(state, row.getState());
        assertEquals(Integer.valueOf(attempt), row.getAttempt());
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
        change.setColumns(Collections.singletonList(column));
        return change;
    }

    private SqlChange sql(String id, String body) {
        SqlChange change = new SqlChange();
        change.setId(id);
        change.setType("sql");
        change.setBody(body);
        return change;
    }

    private NopDbMigrationHistory history(String version) {
        return store.loadHistory(version);
    }

    private List<NopDbMigrationChange> changeRows(String version, int attempt) {
        return store.loadChanges(version, attempt);
    }

    private void seedPending(DbMigrationModel migration) {
        seedHistory(migration.getVersion(), LedgerStates.PENDING, 0, 0,
                MigrationChecksumAlgorithms.checksum(MigrationChecksumAlgorithms.currentVersion(), migration),
                MigrationChecksumAlgorithms.currentVersion());
    }

    private NopDbMigrationHistory seedHistory(String version, String state, Integer attempt,
                                              Integer applyAttempt, String checksum, String checksumVersion) {
        NopDbMigrationHistory row = historyEntity(version, state, attempt, applyAttempt, checksum, checksumVersion);
        store.insertHistoryIfAbsent(row);
        return row;
    }

    private NopDbMigrationHistory historyEntity(String version, String state, Integer attempt,
                                                Integer applyAttempt, String checksum, String checksumVersion) {
        NopDbMigrationHistory row = store.getLedgerModel().newHistoryEntity();
        row.setVersion(version);
        row.setState(state);
        row.setAttempt(attempt);
        row.setAttemptKind(LedgerRunKind.APPLY.name());
        row.setApplyAttempt(applyAttempt);
        row.setDescription("constructed " + version);
        row.setType(MigrationVersionComparator.isRepeatable(version) ? "REPEATABLE" : "VERSIONED");
        row.setChecksum(checksum);
        row.setChecksumVersion(checksumVersion);
        row.setInstalledBy("test");
        row.setInstalledOn(LocalDateTime.now());
        row.setCreateTime(LocalDateTime.now());
        row.setUpdateTime(LocalDateTime.now());
        return row;
    }

    private void markRunning(String version) {
        store.beginApply(version, LedgerStates.PENDING, 0, false, Collections.emptyMap());
    }

    private void markDirty(String version) {
        NopDbMigrationHistory row = history(version);
        store.finishApply(version, row.getAttempt(), LedgerStates.DIRTY, 0L, "test", "constructed dirty");
    }

    private void markFailed(String version) {
        NopDbMigrationHistory row = history(version);
        store.finishApply(version, row.getAttempt(), LedgerStates.FAILED, 0L, "test", "constructed failed");
    }

    private NopDbMigrationChange insertModelChange(DbMigrationModel migration, int order, String state,
                                                   LedgerRunKind runKind, int attempt, int applyAttempt) {
        DbChangeModel modelChange = migration.getChangeset().get(order);
        return insertChange(migration.getVersion(), attempt, modelChange.getId(), modelChange.getType(),
                order, state, runKind, applyAttempt,
                MigrationChecksumAlgorithms.changeChecksum(
                        MigrationChecksumAlgorithms.currentVersion(), modelChange));
    }

    private NopDbMigrationChange insertModelChangeWithChecksum(DbMigrationModel migration, int order,
                                                               String state, LedgerRunKind runKind,
                                                               int attempt, int applyAttempt, String checksum) {
        DbChangeModel modelChange = migration.getChangeset().get(order);
        return insertChange(migration.getVersion(), attempt, modelChange.getId(), modelChange.getType(),
                order, state, runKind, applyAttempt, checksum);
    }

    private NopDbMigrationChange insertRawChange(String version, int attempt, String changeId,
                                                 String changeType, int order, String state,
                                                 LedgerRunKind runKind, Integer applyAttempt,
                                                 String checksum) {
        return insertChange(version, attempt, changeId, changeType, order, state, runKind,
                applyAttempt, checksum);
    }

    private NopDbMigrationChange insertChange(String version, int attempt, String changeId,
                                              String changeType, int order, String state,
                                              LedgerRunKind runKind, Integer applyAttempt,
                                              String checksum) {
        NopDbMigrationChange row = store.getLedgerModel().newChangeEntity();
        row.setVersion(version);
        row.setAttempt(attempt);
        row.setChangeId(changeId);
        row.setRunKind(runKind.name());
        row.setApplyAttempt(applyAttempt);
        row.setChangeOrder(order);
        row.setChangeType(changeType);
        row.setState(state);
        row.setChecksum(checksum);
        row.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        row.setInstalledOn(LocalDateTime.now());
        store.insertChange(row);
        return row;
    }

    private NopDbMigrationChange rawChange(String version, int attempt, String changeId, String state,
                                           LedgerRunKind runKind, int applyAttempt, int order) {
        NopDbMigrationChange row = store.getLedgerModel().newChangeEntity();
        row.setVersion(version);
        row.setAttempt(attempt);
        row.setChangeId(changeId);
        row.setRunKind(runKind.name());
        row.setApplyAttempt(applyAttempt);
        row.setChangeOrder(order);
        row.setChangeType("createTable");
        row.setState(state);
        row.setChecksum("row-checksum");
        row.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        row.setInstalledOn(LocalDateTime.now());
        return row;
    }

    private MigrationLedgerResidue residue(NopDbMigrationHistory history) {
        return residue(history, Collections.emptyList());
    }

    private MigrationLedgerResidue residue(NopDbMigrationHistory history,
                                           List<NopDbMigrationChange> attemptChanges) {
        return new MigrationLedgerResidue(history, attemptChanges, Collections.emptyList());
    }

    private String changeChecksum(DbMigrationModel migration, int order) {
        return MigrationChecksumAlgorithms.changeChecksum(
                MigrationChecksumAlgorithms.currentVersion(), migration.getChangeset().get(order));
    }
}
