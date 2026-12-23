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
import io.nop.commons.type.StdSqlType;
import io.nop.core.resource.component.AbstractComponentModel;
import io.nop.dao.dialect.IDialect;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.api.BeforeImage;
import io.nop.db.migration.api.BeforeImageKey;
import io.nop.db.migration.api.BeforeImageRequirement;
import io.nop.db.migration.api.IBeforeImageProvider;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.executor.IChangeExecutor;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationChecksumAlgorithms;
import io.nop.db.migration.ledger.MigrationLedgerResidue;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.AddColumnChange;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateIndexChange;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.DropColumnChange;
import io.nop.db.migration.model.DropTableChange;
import io.nop.db.migration.model.RenameTableChange;
import io.nop.db.migration.model.RollbackDefinition;
import io.nop.db.migration.model.SqlChange;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_REASON;
import static io.nop.db.migration.DbMigrationErrors.ARG_REPAIR_OPTIONS;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_COMPENSATION_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_COMPENSATION_NOT_POSSIBLE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE;
import static io.nop.db.migration.core.RepairOption.Availability.AVAILABLE;
import static io.nop.db.migration.core.RepairOption.Availability.NEEDS_EXTERNAL_EVIDENCE;
import static io.nop.db.migration.core.RepairOption.Availability.REQUIRES_CONFIRMATION;
import static io.nop.db.migration.core.RepairOption.Availability.UNAVAILABLE;
import static io.nop.db.migration.core.RepairOption.Kind.COMPENSATE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The compensation framework and {@code repair --compensate} (plan Phase 3, D3/D4/D5/D6/D10):
 * compensability, stable reverse pairing, explicit skips, per-inverse ledger state, failure
 * semantics, re-entrancy, repeatable scope, before-image consumption and option derivation.
 */
class TestCompensationFramework extends AbstractMigrationTestCase {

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
    // successful compensation
    // ==================================================================

    @Test
    void testCompensablePrefixIsMarkedInReverseOrderAndEndsPending() {
        CreateTableChange c0 = createTable("c0", "comp_ok_a");
        CreateTableChange c1 = createTable("c1", "comp_ok_b");
        CreateTableChange c2 = createTable("c2", "comp_ok_c");
        DropTableChange r0 = dropTable("r0", "comp_ok_a");
        DropTableChange r1 = dropTable("r1", "comp_ok_b");
        DropTableChange r2 = dropTable("r2", "comp_ok_c");
        DbMigrationModel migration = migration("1.0.0", changes(c0, c1, c2), changes(r0, r1, r2));

        executeSql("CREATE TABLE comp_ok_a (id INT)");
        executeSql("CREATE TABLE comp_ok_b (id INT)");
        int attempt = startApply("1.0.0");
        insertChange("1.0.0", c0, 0, LedgerStates.SUCCEEDED, LedgerRunKind.APPLY, attempt, attempt);
        insertChange("1.0.0", c1, 1, LedgerStates.ALREADY_SATISFIED, LedgerRunKind.APPLY,
                attempt, attempt);
        insertChange("1.0.0", c2, 2, LedgerStates.FAILED, LedgerRunKind.APPLY, attempt, attempt);
        finishDirty("1.0.0", attempt);

        // an earlier migration's rows must stay untouched
        seedHistory("0.9.0", LedgerStates.SUCCEEDED, 1, 1, LedgerRunKind.APPLY.name());
        insertChange("0.9.0", createTable("old0", "comp_old_t"), 0, LedgerStates.SUCCEEDED,
                LedgerRunKind.APPLY, 1, 1);

        MigrationContext context = context(migration);
        context.setAllowDestructiveRollback(true);
        MigrationRepairResult result = engine.repair(
                MigrationRepairRequest.of(COMPENSATE, "1.0.0"), context);

        assertEquals(LedgerStates.PENDING, result.getTerminalState());
        assertEquals(LedgerStates.PENDING, history("1.0.0").getState());
        assertEquals(attempt, history("1.0.0").getAttempt(),
                "the history attempt stays the forward APPLY attempt");
        assertEquals(LedgerRunKind.APPLY.name(), history("1.0.0").getAttemptKind());
        assertNotNull(result.getCompensationAttempt());
        assertTrue(result.getCompensationAttempt() > attempt);
        assertTrue(result.isDestructive(), "the LOSSY inverse was explicitly allowed");

        NopDbMigrationChange forward0 = applyRow("1.0.0", attempt, "c0");
        assertEquals(LedgerStates.COMPENSATED, forward0.getState());
        assertEquals(result.getCompensationAttempt(), forward0.getCompensatedByAttempt());
        assertEquals(LedgerStates.ALREADY_SATISFIED, applyRow("1.0.0", attempt, "c1").getState(),
                "ALREADY_SATISFIED is skipped without a state rewrite");
        assertNull(applyRow("1.0.0", attempt, "c1").getCompensatedByAttempt());
        assertEquals(LedgerStates.FAILED, applyRow("1.0.0", attempt, "c2").getState());

        List<NopDbMigrationChange> inverseRows = store.loadChanges("1.0.0",
                result.getCompensationAttempt());
        assertEquals(1, inverseRows.size(), "only the SUCCEEDED prefix position has an inverse");
        NopDbMigrationChange inverse = inverseRows.get(0);
        assertEquals("r0", inverse.getChangeId());
        assertEquals(LedgerStates.SUCCEEDED, inverse.getState());
        assertEquals(LedgerRunKind.ROLLBACK.name(), inverse.getRunKind());
        assertEquals(attempt, inverse.getApplyAttempt());

        assertFalse(tableExists("comp_ok_a"), "the inverse of the executed change ran");
        assertTrue(tableExists("comp_ok_b"), "the skipped ALREADY_SATISFIED position ran nothing");

        // never crosses migrations
        NopDbMigrationChange older = store.loadChanges("0.9.0", 1).get(0);
        assertEquals(LedgerStates.SUCCEEDED, older.getState());
        assertNull(older.getCompensatedByAttempt());

        // the next migrate can run and the attempt allocator jumped over the compensation attempt
        MigrationResult next = engine.migrate(context);
        assertEquals(LedgerStates.SUCCEEDED, history("1.0.0").getState());
        assertEquals(result.getCompensationAttempt() + 1, history("1.0.0").getAttempt());
        assertTrue(next.isSuccess());
    }

    @Test
    void testExactInverseCompensatesWithoutDestructivePermission() {
        RenameTableChange c0 = renameTable("c0", "comp_exact_old", "comp_exact_new");
        RenameTableChange r0 = renameTable("r0", "comp_exact_new", "comp_exact_old");
        DbMigrationModel migration = migration("1.0.0", changes(c0), changes(r0));

        executeSql("CREATE TABLE comp_exact_new (id INT)");
        int attempt = failedApply(migration, c0);

        MigrationRepairResult result = engine.repair(
                MigrationRepairRequest.of(COMPENSATE, "1.0.0"), context(migration));

        assertEquals(LedgerStates.PENDING, result.getTerminalState());
        assertFalse(result.isDestructive());
        assertEquals(LedgerStates.COMPENSATED, applyRow("1.0.0", attempt, "c0").getState());
        assertEquals(LedgerStates.SUCCEEDED,
                store.loadChanges("1.0.0", result.getCompensationAttempt()).get(0).getState());
        assertTrue(tableExists("comp_exact_old"));
        assertFalse(tableExists("comp_exact_new"));
    }

    @Test
    void testGeneratedExactInverseEnablesCompensation() {
        CreateIndexChange c0 = createIndex("c0", "comp_gen_idx", "comp_gen_t", "id");
        DbMigrationModel migration = migration("1.0.0", changes(c0), null);
        executeSql("CREATE TABLE comp_gen_t (id INT)");
        executeSql("CREATE INDEX comp_gen_idx ON comp_gen_t (id)");
        int attempt = failedApply(migration, c0);

        MigrationRepairResult result = engine.repair(
                MigrationRepairRequest.of(COMPENSATE, "1.0.0"), context(migration));

        assertEquals(LedgerStates.PENDING, result.getTerminalState());
        assertFalse(result.isDestructive());
        assertEquals(LedgerStates.COMPENSATED, applyRow("1.0.0", attempt, "c0").getState());
        NopDbMigrationChange inverse = store.loadChanges("1.0.0",
                result.getCompensationAttempt()).get(0);
        assertEquals("inv:c0", inverse.getChangeId(),
                "the inverse registry generated the inverse with its deterministic id");
        assertEquals("dropIndex", inverse.getChangeType());
        assertEquals(LedgerStates.SUCCEEDED, inverse.getState());
    }

    // ==================================================================
    // compensability reasons
    // ==================================================================

    @Test
    void testImpossibleHandlerWithoutDestructivePermissionIsRejected() {
        SqlChange c0 = sql("c0", "CREATE TABLE comp_sql_t (id INT)");
        SqlChange r0 = sql("r0", "DROP TABLE comp_sql_t");
        DbMigrationModel migration = migration("1.0.0", changes(c0), changes(r0));
        executeSql("CREATE TABLE comp_sql_t (id INT)");
        int attempt = failedApply(migration, c0);

        NopException error = compensateRejected("1.0.0", context(migration));

        assertTrue(detail(error).contains(CompensabilityReason.DESTRUCTIVE_NOT_ALLOWED.name()), detail(error));
        assertNoInverseRows("1.0.0", attempt);
        assertEquals(LedgerStates.SUCCEEDED, applyRow("1.0.0", attempt, "c0").getState());
        assertEquals(LedgerStates.DIRTY, history("1.0.0").getState());
    }

    @Test
    void testConditionalChangeWithoutBeforeImageIsRejected() {
        DropColumnChange c0 = dropColumn("c0", "comp_bi_t", "col");
        AddColumnChange r0 = addColumn("r0", "comp_bi_t", "col");
        DbMigrationModel migration = migration("1.0.0", changes(c0), changes(r0));
        executeSql("CREATE TABLE comp_bi_t (id INT)");
        int attempt = failedApply(migration, c0);
        engine = engineWithBeforeImage(new RecordingBeforeImageProvider(
                BeforeImage.notCaptured("the capture policy did not capture this change")));

        NopException error = compensateRejected("1.0.0", context(migration));

        assertTrue(detail(error).contains(CompensabilityReason.BEFORE_IMAGE_REQUIRED.name()), detail(error));
        assertNoInverseRows("1.0.0", attempt);
    }

    @Test
    void testLossyInverseWithoutDestructivePermissionIsRejected() {
        CreateTableChange c0 = createTable("c0", "comp_lossy_t");
        DropTableChange r0 = dropTable("r0", "comp_lossy_t");
        DbMigrationModel migration = migration("1.0.0", changes(c0), changes(r0));
        executeSql("CREATE TABLE comp_lossy_t (id INT)");
        int attempt = failedApply(migration, c0);

        NopException error = compensateRejected("1.0.0", context(migration));

        assertTrue(detail(error).contains(CompensabilityReason.DESTRUCTIVE_NOT_ALLOWED.name()), detail(error));
        assertNoInverseRows("1.0.0", attempt);
    }

    @Test
    void testMissingInverseSourceNeedsExternalEvidence() {
        // dropColumn is CONDITIONAL but its old definition has no readable source, so the
        // inverse generator rejects it with a typed reason (there is no inverse to run)
        DropColumnChange c0 = dropColumn("c0", "comp_idx_t", "id");
        DbMigrationModel migration = migration("1.0.0", changes(c0), null);
        executeSql("CREATE TABLE comp_idx_t (id INT)");
        int attempt = failedApply(migration, c0);

        NopException error = compensateRejected("1.0.0", context(migration));

        assertTrue(detail(error).contains(CompensabilityReason.INVERSE_REGISTRY_UNAVAILABLE.name()),
                detail(error));
        assertNoInverseRows("1.0.0", attempt);
    }

    @Test
    void testFailedChangeThatMayHaveExecutedIsRejected() {
        CreateTableChange c0 = createTable("c0", "comp_maybe_a");
        CreateTableChange c1 = createTable("c1", "comp_maybe_b");
        DropTableChange r0 = dropTable("r0", "comp_maybe_a");
        DropTableChange r1 = dropTable("r1", "comp_maybe_b");
        DbMigrationModel migration = migration("1.0.0", changes(c0, c1), changes(r0, r1));
        executeSql("CREATE TABLE comp_maybe_a (id INT)");
        // the failed change's effect exists: its guard is SATISFIED, so it may have executed
        executeSql("CREATE TABLE comp_maybe_b (id INT)");
        int attempt = startApply("1.0.0");
        insertChange("1.0.0", c0, 0, LedgerStates.SUCCEEDED, LedgerRunKind.APPLY, attempt, attempt);
        insertChange("1.0.0", c1, 1, LedgerStates.FAILED, LedgerRunKind.APPLY, attempt, attempt);
        finishDirty("1.0.0", attempt);

        NopException error = compensateRejected("1.0.0", contextAllowDestructive(migration));

        assertTrue(detail(error).contains(CompensabilityReason.FAILED_CHANGE_MAY_HAVE_EXECUTED.name()),
                detail(error));
        assertNoInverseRows("1.0.0", attempt);
    }

    @Test
    void testRollbackImpossibleIsAlwaysRejected() {
        CreateTableChange c0 = createTable("c0", "comp_impossible_t");
        DropTableChange r0 = dropTable("r0", "comp_impossible_t");
        DbMigrationModel migration = migration("1.0.0", changes(c0), changes(r0));
        migration.getRollback().setImpossible(true);
        executeSql("CREATE TABLE comp_impossible_t (id INT)");
        int attempt = failedApply(migration, c0);

        NopException error = compensateRejected("1.0.0", contextAllowDestructive(migration));

        assertTrue(detail(error).contains(CompensabilityReason.ROLLBACK_IMPOSSIBLE_DECLARED.name()),
                detail(error));
        assertNoInverseRows("1.0.0", attempt);
    }

    @Test
    void testPairingCountMismatchIsRejectedBeforeAnyWrite() {
        CreateTableChange c0 = createTable("c0", "comp_pair_a");
        CreateTableChange c1 = createTable("c1", "comp_pair_b");
        DropTableChange r0 = dropTable("r0", "comp_pair_a");
        DbMigrationModel migration = migration("1.0.0", changes(c0, c1), changes(r0));
        executeSql("CREATE TABLE comp_pair_a (id INT)");
        executeSql("CREATE TABLE comp_pair_b (id INT)");
        int attempt = failedApply(migration, c0, c1);

        NopException error = compensateRejected("1.0.0", contextAllowDestructive(migration));

        assertTrue(detail(error).contains(CompensabilityReason.PAIRING_COUNT_MISMATCH.name()), detail(error));
        assertNoInverseRows("1.0.0", attempt);
    }

    // ==================================================================
    // compensation failure and re-entrancy
    // ==================================================================

    @Test
    void testInverseFailureStopsAndKeepsDirty() {
        CreateTableChange c0 = createTable("c0", "comp_fail_a");
        CreateTableChange c1 = createTable("c1", "comp_fail_b");
        CreateTableChange c2 = createTable("c2", "comp_fail_c");
        DropTableChange r0 = dropTable("r0", "comp_fail_a");
        DropTableChange r1 = dropTable("r1", "comp_fail_b");
        DropTableChange r2 = dropTable("r2", "comp_fail_c");
        DbMigrationModel migration = migration("1.0.0", changes(c0, c1, c2), changes(r0, r1, r2));

        executeSql("CREATE TABLE comp_fail_a (id INT)");
        executeSql("CREATE TABLE comp_fail_b (id INT)");
        // comp_fail_c does not exist: its inverse (executed first) fails
        int attempt = failedApply(migration, c0, c1, c2);

        NopException error = assertThrows(NopException.class,
                () -> engine.repair(MigrationRepairRequest.of(COMPENSATE, "1.0.0"),
                        contextAllowDestructive(migration)));
        assertEquals(ERR_DB_MIGRATION_COMPENSATION_FAILED.getErrorCode(), error.getErrorCode());
        assertEquals("c2", error.getParam(ARG_CHANGE_ID),
                "the error carries the failed forward change id");
        assertTrue(String.valueOf(error.getParam(ARG_DETAIL)).contains("r2"),
                String.valueOf(error.getParam(ARG_DETAIL)));

        int compensationAttempt = maxChangeAttempt("1.0.0");
        List<NopDbMigrationChange> inverseRows = store.loadChanges("1.0.0", compensationAttempt);
        assertEquals(1, inverseRows.size());
        assertEquals("r2", inverseRows.get(0).getChangeId());
        assertEquals(LedgerStates.FAILED, inverseRows.get(0).getState());

        NopDbMigrationChange forward2 = applyRow("1.0.0", attempt, "c2");
        assertEquals(LedgerStates.COMPENSATION_FAILED, forward2.getState());
        assertNull(forward2.getCompensatedByAttempt(),
                "a failed compensation never writes compensated_by_attempt");
        assertEquals(LedgerStates.SUCCEEDED, applyRow("1.0.0", attempt, "c1").getState());
        assertEquals(LedgerStates.SUCCEEDED, applyRow("1.0.0", attempt, "c0").getState());
        assertEquals(LedgerStates.DIRTY, history("1.0.0").getState());
    }

    @Test
    void testSecondCompensateDoesNotRepeatCompletedInverses() {
        CreateTableChange c0 = createTable("c0", "comp_re_a");
        CreateTableChange c1 = createTable("c1", "comp_re_b");
        CreateTableChange c2 = createTable("c2", "comp_re_c");
        CreateTableChange r0 = createTable("r0", "comp_re_inv_a");
        CreateTableChange r1 = createTable("r1", "comp_re_inv_b");
        CreateTableChange r2 = createTable("r2", "comp_re_inv_c");
        DbMigrationModel migration = migration("1.0.0", changes(c0, c1, c2), changes(r0, r1, r2));
        int attempt = failedApply(migration, c0, c1, c2);

        CountingExecutor executor = new CountingExecutor(2);
        engine.registerExecutor("createTable", executor);
        MigrationContext context = contextAllowDestructive(migration);

        assertThrows(NopException.class,
                () -> engine.repair(MigrationRepairRequest.of(COMPENSATE, "1.0.0"), context));
        assertEquals(2, executor.calls);
        assertEquals(LedgerStates.COMPENSATED, applyRow("1.0.0", attempt, "c2").getState());
        assertEquals(LedgerStates.COMPENSATION_FAILED, applyRow("1.0.0", attempt, "c1").getState());
        assertEquals(LedgerStates.SUCCEEDED, applyRow("1.0.0", attempt, "c0").getState());
        assertEquals(LedgerStates.DIRTY, history("1.0.0").getState());

        MigrationRepairResult second = engine.repair(
                MigrationRepairRequest.of(COMPENSATE, "1.0.0"), context);

        assertEquals(4, executor.calls, "the completed inverse is never executed twice");
        assertEquals(LedgerStates.PENDING, second.getTerminalState());
        assertEquals(LedgerStates.COMPENSATED, applyRow("1.0.0", attempt, "c0").getState());
        assertEquals(LedgerStates.COMPENSATED, applyRow("1.0.0", attempt, "c1").getState());
        assertEquals(LedgerStates.PENDING, history("1.0.0").getState());
    }

    // ==================================================================
    // RUNNING inverse (M3)
    // ==================================================================

    @Test
    void testRunningInverseWithSatisfiedGuardIsMarkedCompensatedWithoutExecution() {
        DropTableChange c0 = dropTable("c0", "comp_m3_sat_t");
        CreateTableChange r0 = createTable("r0", "comp_m3_sat_t");
        DbMigrationModel migration = migration("1.0.0", changes(c0), changes(r0));
        executeSql("CREATE TABLE comp_m3_sat_t (id INT)");
        int attempt = failedApply(migration, c0);
        insertChange("1.0.0", r0, 0, LedgerStates.RUNNING, LedgerRunKind.ROLLBACK, 2, attempt);

        MigrationRepairResult result = engine.repair(MigrationRepairRequest.of(COMPENSATE, "1.0.0"),
                contextAllowDestructive(migration));

        assertEquals(LedgerStates.PENDING, result.getTerminalState());
        NopDbMigrationChange old = store.loadChanges("1.0.0", 2).get(0);
        assertEquals(LedgerStates.FAILED, old.getState(), "the crashed inverse is recorded FAILED");
        assertEquals("crashed-inverse", old.getErrorCode());
        assertEquals(LedgerStates.COMPENSATED, applyRow("1.0.0", attempt, "c0").getState());
        assertEquals(2, applyRow("1.0.0", attempt, "c0").getCompensatedByAttempt());
        assertEquals(1, store.loadChanges("1.0.0", 2).size(), "no new inverse row was written");
    }

    @Test
    void testRunningInverseWithUnsatisfiedSingleStatementGuardIsRetried() {
        DropTableChange c0 = dropTable("c0", "comp_m3_retry_t");
        CreateTableChange r0 = createTable("r0", "comp_m3_retry_t");
        DbMigrationModel migration = migration("1.0.0", changes(c0), changes(r0));
        int attempt = failedApply(migration, c0);
        insertChange("1.0.0", r0, 0, LedgerStates.RUNNING, LedgerRunKind.ROLLBACK, 2, attempt);

        MigrationRepairResult result = engine.repair(MigrationRepairRequest.of(COMPENSATE, "1.0.0"),
                contextAllowDestructive(migration));

        assertEquals(LedgerStates.PENDING, result.getTerminalState());
        assertEquals(3, result.getCompensationAttempt(), "the retry runs in a new attempt");
        assertEquals(LedgerStates.FAILED, store.loadChanges("1.0.0", 2).get(0).getState());
        NopDbMigrationChange retried = store.loadChanges("1.0.0", 3).get(0);
        assertEquals(LedgerStates.SUCCEEDED, retried.getState());
        assertEquals(LedgerStates.COMPENSATED, applyRow("1.0.0", attempt, "c0").getState());
        assertEquals(3, applyRow("1.0.0", attempt, "c0").getCompensatedByAttempt());
        assertTrue(tableExists("comp_m3_retry_t"), "the retried inverse really executed");
    }

    @Test
    void testRunningInverseWithUnknownGuardIsRejectedAndListsAlternatives() {
        DropTableChange c0 = dropTable("c0", "comp_m3_unknown_t");
        SqlChange r0 = sql("r0", "SELECT 1");
        DbMigrationModel migration = migration("1.0.0", changes(c0), changes(r0));
        int attempt = failedApply(migration, c0);
        insertChange("1.0.0", r0, 0, LedgerStates.RUNNING, LedgerRunKind.ROLLBACK, 2, attempt);

        NopException error = assertThrows(NopException.class,
                () -> engine.repair(MigrationRepairRequest.of(COMPENSATE, "1.0.0"),
                        contextAllowDestructive(migration)));

        assertEquals(ERR_DB_MIGRATION_COMPENSATION_NOT_POSSIBLE.getErrorCode(), error.getErrorCode());
        assertTrue(String.valueOf(error.getParam(ARG_REASON))
                        .contains(CompensabilityReason.CRASHED_INVERSE_UNRESOLVED.name()),
                String.valueOf(error.getParam(ARG_REASON)));
        String options = String.valueOf(error.getParam(ARG_REPAIR_OPTIONS));
        assertTrue(options.contains("MARK_APPLIED"), options);
        assertTrue(options.contains("REMOVE_FAILED"), options);
        assertEquals(LedgerStates.FAILED, store.loadChanges("1.0.0", 2).get(0).getState());
        assertEquals(LedgerStates.DIRTY, history("1.0.0").getState());
        assertEquals(LedgerStates.SUCCEEDED, applyRow("1.0.0", attempt, "c0").getState());
    }

    // ==================================================================
    // repeatable migration
    // ==================================================================

    @Test
    void testRepeatableCompensatesOnlyTheCurrentApplyAttempt() {
        DbMigrationModel migration = migration("R__comp", changes(createTable("c0", "comp_r_t")),
                changes(dropTable("r0", "comp_r_t")));
        executeSql("CREATE TABLE comp_r_t (id INT)");

        // earlier apply attempt: audit only
        insertChange("R__comp", migration.getChangeset().get(0), 0, LedgerStates.SUCCEEDED,
                LedgerRunKind.APPLY, 1, 1);
        // current apply attempt
        seedHistory("R__comp", LedgerStates.DIRTY, 2, 2, LedgerRunKind.APPLY.name());
        NopDbMigrationChange current = insertChange("R__comp", migration.getChangeset().get(0), 0,
                LedgerStates.SUCCEEDED, LedgerRunKind.APPLY, 2, 2);

        MigrationRepairResult result = engine.repair(MigrationRepairRequest.of(COMPENSATE, "R__comp"),
                contextAllowDestructive(migration));

        assertEquals(LedgerStates.PENDING, result.getTerminalState());
        assertEquals(LedgerStates.COMPENSATED, applyRow("R__comp", 2, "c0").getState());
        NopDbMigrationChange earlier = store.loadChanges("R__comp", 1).get(0);
        assertEquals(LedgerStates.SUCCEEDED, earlier.getState());
        assertNull(earlier.getCompensatedByAttempt(), "an earlier apply attempt is never compensated");
        assertEquals(current.getChangeId(), earlier.getChangeId());
    }

    // ==================================================================
    // before-image consumption
    // ==================================================================

    @Test
    void testCapturedBeforeImageEnablesConditionalCompensationAndProviderIsCalled() {
        DropColumnChange c0 = dropColumn("c0", "comp_bi_cap_t", "col");
        AddColumnChange r0 = addColumn("r0", "comp_bi_cap_t", "col");
        DbMigrationModel migration = migration("1.0.0", changes(c0), changes(r0));
        executeSql("CREATE TABLE comp_bi_cap_t (id INT)");
        int attempt = failedApply(migration, c0);

        RecordingBeforeImageProvider provider = new RecordingBeforeImageProvider(
                BeforeImage.captured(BeforeImageRequirement.STRUCTURE_AND_DATA));
        MigrationEngine engineWithProvider = engineWithBeforeImage(provider);

        Logger logger = (Logger) LoggerFactory.getLogger(MigrationEngine.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        MigrationRepairResult result;
        try {
            result = engineWithProvider.repair(MigrationRepairRequest.of(COMPENSATE, "1.0.0"),
                    context(migration));
        } finally {
            logger.detachAppender(appender);
        }

        assertEquals(LedgerStates.PENDING, result.getTerminalState());
        assertEquals(1, provider.keys.size(), "the provider is really called by the compensator");
        BeforeImageKey key = provider.keys.get(0);
        assertEquals("1.0.0", key.getVersion());
        assertEquals(attempt, key.getApplyAttempt());
        assertEquals("c0", key.getChangeId());
        assertEquals(LedgerStates.SUCCEEDED,
                store.loadChanges("1.0.0", result.getCompensationAttempt()).get(0).getState());

        String audit = appender.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .filter(message -> message.contains("nop.db-migration.repair:"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no repair audit line: " + appender.list));
        assertTrue(audit.contains("action=COMPENSATE"), audit);
        assertTrue(audit.contains("version=1.0.0"), audit);
        assertFalse(audit.contains("before-image"), "the audit never logs before-image content: " + audit);
    }

    @Test
    void testIncompleteBeforeImageIsATypedRejection() {
        DropColumnChange c0 = dropColumn("c0", "comp_bi_none_t", "col");
        AddColumnChange r0 = addColumn("r0", "comp_bi_none_t", "col");
        DbMigrationModel migration = migration("1.0.0", changes(c0), changes(r0));
        executeSql("CREATE TABLE comp_bi_none_t (id INT)");
        int attempt = failedApply(migration, c0);

        // a STRUCTURE-only image does not satisfy a STRUCTURE_AND_DATA requirement
        RecordingBeforeImageProvider provider = new RecordingBeforeImageProvider(
                BeforeImage.captured(BeforeImageRequirement.STRUCTURE));
        engine = engineWithBeforeImage(provider);

        NopException error = compensateRejected("1.0.0", context(migration));

        assertTrue(detail(error).contains(CompensabilityReason.BEFORE_IMAGE_REQUIRED.name()), detail(error));
        assertFalse(provider.keys.isEmpty(),
                "the provider of the command session is consumed by the option gate and the decision");
        for (BeforeImageKey key : provider.keys) {
            assertEquals("c0", key.getChangeId());
        }
        assertNoInverseRows("1.0.0", attempt);
    }

    @Test
    void testUnreadableBeforeImageIsATypedFailure() {
        DropColumnChange c0 = dropColumn("c0", "comp_bi_bad_t", "col");
        AddColumnChange r0 = addColumn("r0", "comp_bi_bad_t", "col");
        DbMigrationModel migration = migration("1.0.0", changes(c0), changes(r0));
        executeSql("CREATE TABLE comp_bi_bad_t (id INT)");
        int attempt = failedApply(migration, c0);

        engine = engineWithBeforeImage(new RecordingBeforeImageProvider(
                BeforeImage.unreadable("the before-image store is offline")));

        NopException error = compensateRejected("1.0.0", context(migration));

        assertTrue(detail(error).contains(CompensabilityReason.BEFORE_IMAGE_UNREADABLE.name()),
                detail(error));
        assertNoInverseRows("1.0.0", attempt);
    }

    @Test
    void testDefaultBeforeImageProviderReportsNoCapturedImage() {
        DropColumnChange c0 = dropColumn("c0", "comp_bi_def_t", "col");
        AddColumnChange r0 = addColumn("r0", "comp_bi_def_t", "col");
        DbMigrationModel migration = migration("1.0.0", changes(c0), changes(r0));
        executeSql("CREATE TABLE comp_bi_def_t (id INT)");
        int attempt = failedApply(migration, c0);

        // the per-command provider is ledger-backed: a row without before-image columns
        // (legacy) is NOT_CAPTURED, not UNREADABLE
        NopException error = compensateRejected("1.0.0", context(migration));

        assertTrue(detail(error).contains(CompensabilityReason.BEFORE_IMAGE_REQUIRED.name()),
                detail(error));
        assertTrue(detail(error).contains("legacy row has no before-image"), detail(error));
        assertNoInverseRows("1.0.0", attempt);
    }

    // ==================================================================
    // option derivation (gate)
    // ==================================================================

    @Test
    void testCompensateOptionIsDerivedFromEvidence() {
        MigrationRecoveryGate gate = new MigrationRecoveryGate(store, engine.getHandlerRegistry());
        MigrationContext context = context();

        // available: an EXACT inverse with an explicit rollback entry
        assertCompensateAvailability(gate, "1.0.0",
                migration("1.0.0", changes(renameTable("c0", "a", "b")),
                        changes(renameTable("r0", "b", "a"))), context, AVAILABLE);

        // needs external evidence: CONDITIONAL without a before-image provider
        assertCompensateAvailability(gate, "2.0.0",
                migration("2.0.0", changes(dropColumn("c0", "t", "col")),
                        changes(addColumn("r0", "t", "col"))), context, NEEDS_EXTERNAL_EVIDENCE);

        // requires confirmation: LOSSY inverse without a destructive permission
        assertCompensateAvailability(gate, "3.0.0",
                migration("3.0.0", changes(createTable("c0", "t")),
                        changes(dropTable("r0", "t"))), context, REQUIRES_CONFIRMATION);

        // unavailable: the migration declares rollback impossible
        DbMigrationModel impossible = migration("4.0.0", changes(createTable("c0", "t")),
                changes(dropTable("r0", "t")));
        impossible.getRollback().setImpossible(true);
        assertCompensateAvailability(gate, "4.0.0", impossible, context, UNAVAILABLE);
    }

    private void assertCompensateAvailability(MigrationRecoveryGate gate, String version,
                                              DbMigrationModel migration,
                                              MigrationContext context,
                                              RepairOption.Availability expected) {
        NopDbMigrationHistory history = seedHistory(version, LedgerStates.DIRTY, 1, 1,
                LedgerRunKind.APPLY.name());
        List<NopDbMigrationChange> rows = new ArrayList<>();
        rows.add(insertChange(version, migration.getChangeset().get(0), 0, LedgerStates.SUCCEEDED,
                LedgerRunKind.APPLY, 1, 1));
        MigrationLedgerResidue residue = new MigrationLedgerResidue(history, rows, Collections.emptyList());
        RepairOptions options = gate.ledgerOptions(residue);
        gate.enrichOptions(residue, migration, options, context);

        assertEquals(expected, options.get(COMPENSATE).getAvailability(),
                version + ": " + options.get(COMPENSATE));
        assertNotNull(options.get(COMPENSATE).getReason());
        assertFalse(options.get(COMPENSATE).getReason().trim().isEmpty());
    }

    // ==================================================================
    // context copy
    // ==================================================================

    @Test
    void testWithJdbcTemplateCopiesTheDestructivePolicy() {
        MigrationContext original = new MigrationContext();
        original.setAllowDestructiveRollback(true);

        MigrationContext copy = original.withJdbcTemplate(jdbcTemplate);

        assertTrue(copy.isAllowDestructiveRollback(), "the copy carries the policy value");
        copy.setAllowDestructiveRollback(false);
        assertTrue(original.isAllowDestructiveRollback(), "modifying the copy never changes the original");
    }

    // ==================================================================
    // helpers
    // ==================================================================

    private MigrationEngine engineWithBeforeImage(IBeforeImageProvider provider) {
        return new MigrationEngine() {
            @Override
            protected MigrationCommandSession newCommandSession(MigrationContext context,
                                                                MigrationLedgerStore store) {
                return new MigrationCommandSession(context, store, provider);
            }
        };
    }

    private static final class RecordingBeforeImageProvider implements IBeforeImageProvider {
        private final BeforeImage answer;
        private final List<BeforeImageKey> keys = new ArrayList<>();

        RecordingBeforeImageProvider(BeforeImage answer) {
            this.answer = answer;
        }

        @Override
        public BeforeImage lookup(BeforeImageKey key, BeforeImageRequirement requirement) {
            keys.add(key);
            return answer;
        }
    }

    private static final class CountingExecutor implements IChangeExecutor {
        private final int failAt;
        private int calls;

        CountingExecutor(int failAt) {
            this.failAt = failAt;
        }

        @Override
        public void execute(AbstractComponentModel change, MigrationContext context, IDialect dialect) {
            calls++;
            if (calls == failAt) {
                throw new IllegalStateException("injected inverse failure at call " + calls);
            }
        }
    }

    private NopException compensateRejected(String version, MigrationContext context) {
        NopException error = assertThrows(NopException.class,
                () -> engine.repair(MigrationRepairRequest.of(COMPENSATE, version), context));
        assertEquals(ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE.getErrorCode(), error.getErrorCode());
        return error;
    }

    private void assertNoInverseRows(String version, int applyAttempt) {
        List<NopDbMigrationChange> inverse = store.loadChangesByApplyAttempt(version, applyAttempt,
                LedgerRunKind.ROLLBACK.name());
        assertTrue(inverse.isEmpty(), "a rejected compensation executes no inverse: " + inverse);
    }

    private String detail(NopException error) {
        Object detail = error.getParam(ARG_DETAIL);
        return detail == null ? "" : detail.toString();
    }

    private int startApply(String version) {
        seedHistory(version, LedgerStates.PENDING, 0, 0, LedgerRunKind.APPLY.name());
        return store.beginApply(version, LedgerStates.PENDING, 0, false, Collections.emptyMap());
    }

    private void finishDirty(String version, int attempt) {
        store.finishApply(version, attempt, LedgerStates.DIRTY, 0L, "test", "constructed dirty");
    }

    /**
     * Seeds a RUNNING attempt with the given forward rows marked SUCCEEDED and finishes it
     * DIRTY (the shape a non-transactional partial failure leaves).
     */
    private int failedApply(DbMigrationModel migration, DbChangeModel... executed) {
        String version = migration.getVersion();
        int attempt = startApply(version);
        for (int i = 0; i < executed.length; i++) {
            insertChange(version, executed[i], i, LedgerStates.SUCCEEDED, LedgerRunKind.APPLY,
                    attempt, attempt);
        }
        finishDirty(version, attempt);
        return attempt;
    }

    private NopDbMigrationHistory seedHistory(String version, String state, int attempt,
                                              int applyAttempt, String attemptKind) {
        NopDbMigrationHistory row = store.getLedgerModel().newHistoryEntity();
        row.setVersion(version);
        row.setState(state);
        row.setAttempt(attempt);
        row.setApplyAttempt(applyAttempt);
        row.setAttemptKind(attemptKind);
        row.setDescription("seeded " + version);
        row.setType(version.startsWith("R__") ? "REPEATABLE" : "VERSIONED");
        row.setChecksum("seed-checksum");
        row.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        row.setInstalledBy("test");
        row.setInstalledOn(LocalDateTime.now());
        row.setCreateTime(LocalDateTime.now());
        row.setUpdateTime(LocalDateTime.now());
        store.insertHistoryIfAbsent(row);
        return row;
    }

    private NopDbMigrationChange insertChange(String version, DbChangeModel change, int order,
                                              String state, LedgerRunKind runKind, int attempt,
                                              int applyAttempt) {
        NopDbMigrationChange row = store.getLedgerModel().newChangeEntity();
        row.setVersion(version);
        row.setAttempt(attempt);
        row.setChangeId(change.getId());
        row.setRunKind(runKind.name());
        row.setApplyAttempt(applyAttempt);
        row.setChangeOrder(order);
        row.setChangeType(change.getType());
        row.setState(state);
        row.setChecksum(MigrationChecksumAlgorithms.changeChecksum(
                MigrationChecksumAlgorithms.currentVersion(), change));
        row.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        row.setInstalledOn(LocalDateTime.now());
        store.insertChange(row);
        return row;
    }

    private NopDbMigrationChange applyRow(String version, int attempt, String changeId) {
        return store.loadChange(version, attempt, changeId);
    }

    private int maxChangeAttempt(String version) {
        int max = 0;
        for (NopDbMigrationChange row : store.loadAllChanges()) {
            if (version.equals(row.getVersion()) && row.getAttempt() != null && row.getAttempt() > max) {
                max = row.getAttempt();
            }
        }
        return max;
    }

    private NopDbMigrationHistory history(String version) {
        return store.loadHistory(version);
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

    private MigrationContext contextAllowDestructive(DbMigrationModel... migrations) {
        MigrationContext context = context(migrations);
        context.setAllowDestructiveRollback(true);
        return context;
    }

    private DbMigrationModel migration(String version, List<DbChangeModel> changes,
                                       List<DbChangeModel> rollbackChanges) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("migration " + version);
        migration.setChangeset(new ArrayList<>(changes));
        if (rollbackChanges != null) {
            RollbackDefinition rollback = new RollbackDefinition();
            rollback.setChanges(new ArrayList<>(rollbackChanges));
            migration.setRollback(rollback);
        }
        return migration;
    }

    private static List<DbChangeModel> changes(DbChangeModel... changes) {
        return new ArrayList<>(Arrays.asList(changes));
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

    private DropTableChange dropTable(String id, String tableName) {
        DropTableChange change = new DropTableChange();
        change.setId(id);
        change.setType("dropTable");
        change.setName(tableName);
        return change;
    }

    private RenameTableChange renameTable(String id, String oldName, String newName) {
        RenameTableChange change = new RenameTableChange();
        change.setId(id);
        change.setType("renameTable");
        change.setOldTableName(oldName);
        change.setNewTableName(newName);
        return change;
    }

    private DropColumnChange dropColumn(String id, String tableName, String columnName) {
        DropColumnChange change = new DropColumnChange();
        change.setId(id);
        change.setType("dropColumn");
        change.setTableName(tableName);
        change.setColumnName(columnName);
        return change;
    }

    private AddColumnChange addColumn(String id, String tableName, String columnName) {
        AddColumnChange change = new AddColumnChange();
        change.setId(id);
        change.setType("addColumn");
        change.setTableName(tableName);
        ColumnDefinition column = new ColumnDefinition();
        column.setName(columnName);
        column.setType(StdSqlType.INTEGER);
        change.setColumns(Collections.singletonList(column));
        return change;
    }

    private CreateIndexChange createIndex(String id, String indexName, String tableName,
                                          String columnName) {
        CreateIndexChange change = new CreateIndexChange();
        change.setId(id);
        change.setType("createIndex");
        change.setName(indexName);
        change.setTableName(tableName);
        change.setColumnNames(new LinkedHashSet<>(Collections.singletonList(columnName)));
        return change;
    }

    private SqlChange sql(String id, String body) {
        SqlChange change = new SqlChange();
        change.setId(id);
        change.setType("sql");
        change.setBody(body);
        change.setReason("test");
        return change;
    }
}
