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
import io.nop.db.migration.PreconditionExpect;
import io.nop.db.migration.PreconditionOnFail;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationChecksumAlgorithms;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.SqlChange;
import io.nop.db.migration.model.TableExistsPrecondition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_MARK_RAN_NOT_APPLICABLE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ROLLBACK_STATE_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_MIGRATION_DIRTY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI12 Phase 3: the {@code MARK_RAN} precondition action writes the {@code MARKED_RAN}
 * history row (no attempt, no change row), the row counts as applied for the planning
 * projection, its checksum is not compared, and the action is rejected where it would
 * skip a migration that must run (repeatable, allocated attempt, resumed attempt).
 *
 * <p>It also pins the HALT state matrix of D12 for the rows that Phase 2 did not cover:
 * {@code PENDING} with a non-zero attempt keeps its state, a resumed {@code RUNNING} row is
 * fail-closed to {@code DIRTY}.</p>
 */
class TestMarkRanPrecondition extends AbstractMigrationTestCase {

    private static final String MARK_RAN_LOCATION = "/nop/db-migration/preconditions-v2/mark-ran";

    private MigrationEngine engine;

    @BeforeEach
    void setUpEngine() {
        engine = new MigrationEngine();
    }

    // ------------------------------------------------------------------
    // MARK_RAN writes the ledger row and skips the changeset
    // ------------------------------------------------------------------

    @Test
    void testMarkRanWritesMarkedRanAndExecutesNoChange() {
        DbMigrationModel migration = createTableMigration("1.0.0", "mark_ran_skipped_t");
        migration.setPreconditions(List.of(tableExists("pre-mark-ran", "mark_ran_missing_t",
            PreconditionOnFail.MARK_RAN)));

        MigrationResult result = engine.migrate(context(List.of(migration)));

        assertFalse(tableExists("mark_ran_skipped_t"),
            "the changeset of a MARK_RAN migration never runs");

        MigrationLedgerStore store = ledgerStore();
        NopDbMigrationHistory row = store.loadHistory("1.0.0");
        assertNotNull(row);
        assertEquals(LedgerStates.MARKED_RAN, row.getState());
        assertEquals(Integer.valueOf(0), row.getAttempt(),
            "MARK_RAN allocates no APPLY attempt");
        assertEquals(LedgerRunKind.APPLY.name(), row.getAttemptKind(),
            "the seed row keeps its APPLY attempt kind");
        assertEquals(Integer.valueOf(0), row.getApplyAttempt());
        assertFalse(Boolean.TRUE.equals(row.getFake()),
            "MARKED_RAN is its own signal: it is not fake, baseline or SUCCEEDED");
        assertTrue(store.loadAllChanges().isEmpty(), "no change row is written");

        assertEquals(1, result.getRecords().size());
        MigrationRecord record = result.getRecords().get(0);
        assertEquals(LedgerStates.MARKED_RAN, record.getState(),
            "the result record carries the MARKED_RAN state");
        assertTrue(record.isSuccess(),
            "the applied-derived view stays true (it is not a proof of execution)");
        assertEquals(0, result.getExecutedCount(),
            "MARKED_RAN is a skip, not an execution: it never counts as executed");
    }

    @Test
    void testMarkRanExecutesNoChangesetStatement() {
        int[] calls = {0};
        engine.registerExecutor("probe", (change, context, dialect) -> calls[0]++);

        DbMigrationModel migration = createTableMigration("1.0.0", "mark_ran_probe_t");
        SqlChange probe = new SqlChange();
        probe.setId("probe-change");
        probe.setType("probe");
        probe.setBody("SELECT 1");
        migration.setChangeset(List.of(probe));
        migration.setPreconditions(List.of(tableExists("pre-mark-ran", "mark_ran_missing_t",
            PreconditionOnFail.MARK_RAN)));

        engine.migrate(context(List.of(migration)));

        assertEquals(0, calls[0], "no changeset statement runs under MARK_RAN");
        assertEquals(LedgerStates.MARKED_RAN, ledgerStore().loadHistory("1.0.0").getState());
    }

    @Test
    void testSecondMigrateIsANoOpAndTheAppliedProjectionSeesMarkedRan() {
        DbMigrationModel migration = createTableMigration("1.0.0", "mark_ran_noop_t");
        migration.setPreconditions(List.of(tableExists("pre-mark-ran", "mark_ran_missing_t",
            PreconditionOnFail.MARK_RAN)));
        engine.migrate(context(List.of(migration)));
        NopDbMigrationHistory before = ledgerStore().loadHistory("1.0.0");

        MigrationResult second = engine.migrate(context(List.of(migration)));

        assertTrue(second.getRecords().isEmpty(), "an applied version is not executed again");
        NopDbMigrationHistory after = ledgerStore().loadHistory("1.0.0");
        assertEquals(before.getState(), after.getState());
        assertEquals(before.getAttempt(), after.getAttempt(), "no new attempt is allocated");
        assertEquals(before.getChecksum(), after.getChecksum());

        // the applied-state projection is the predicate the future `validate` command
        // must expose (D14): MARKED_RAN is applied, not pending
        MigrationCommandSession session = new MigrationCommandSession(
            context(Collections.emptyList()), ledgerStore());
        assertTrue(session.isApplied("1.0.0"));
        assertEquals(LedgerStates.MARKED_RAN, session.getHistoryState("1.0.0"),
            "the info state token is preserved as MARKED_RAN (display belongs to WI13)");
        MigrationHistoryManager historyManager = new MigrationHistoryManager(jdbcTemplate, "default");
        assertTrue(historyManager.getExecutedVersions().contains("1.0.0"));
        assertEquals(LedgerStates.MARKED_RAN,
            historyManager.getMigrationByVersion("1.0.0").getState());
    }

    @Test
    void testMarkedRanSkipsChecksumComparison() {
        DbMigrationModel original = createTableMigration("1.0.0", "mark_ran_checksum_a_t");
        original.setPreconditions(List.of(tableExists("pre-mark-ran", "mark_ran_missing_t",
            PreconditionOnFail.MARK_RAN)));
        engine.migrate(context(List.of(original)));

        // same version, different content: a MARKED_RAN row must not block on the checksum
        DbMigrationModel changed = createTableMigration("1.0.0", "mark_ran_checksum_b_t");
        changed.setPreconditions(List.of(tableExists("pre-mark-ran", "mark_ran_missing_t",
            PreconditionOnFail.MARK_RAN)));
        MigrationContext validateContext = context(List.of(changed));
        validateContext.setValidateChecksum(true);

        MigrationResult result = engine.migrate(validateContext);

        assertTrue(result.getRecords().isEmpty(),
            "a changed file under MARKED_RAN is not a pending migration");
        assertFalse(tableExists("mark_ran_checksum_b_t"));
        assertEquals(LedgerStates.MARKED_RAN, ledgerStore().loadHistory("1.0.0").getState());
    }

    @Test
    void testFollowingMigrationStillRuns() {
        DbMigrationModel markedRan = createTableMigration("1.0.0", "mark_ran_first_t");
        markedRan.setPreconditions(List.of(tableExists("pre-mark-ran", "mark_ran_missing_t",
            PreconditionOnFail.MARK_RAN)));
        DbMigrationModel following = createTableMigration("2.0.0", "mark_ran_following_t");

        MigrationContext context = context(List.of(markedRan, following));
        context.setFailFast(true);
        MigrationResult result = engine.migrate(context);

        assertFalse(tableExists("mark_ran_first_t"));
        assertTrue(tableExists("mark_ran_following_t"),
            "MARK_RAN is a skip, not a failure: the next migration runs");
        assertEquals(2, result.getRecords().size());
        assertEquals(LedgerStates.MARKED_RAN, result.getRecords().get(0).getState());
        assertEquals(LedgerStates.SUCCEEDED, result.getRecords().get(1).getState());
        assertEquals(1, result.getExecutedCount(), "only the executed migration counts");
    }

    // ------------------------------------------------------------------
    // rejected MARK_RAN: repeatable, allocated attempt, resumed attempt
    // ------------------------------------------------------------------

    @Test
    void testRepeatableFirstPendingMarkRanIsRejected() {
        DbMigrationModel repeatable = createTableMigration("R__rep_mark", "rep_mark_t");
        repeatable.setPreconditions(List.of(tableExists("pre-rep-mark", "rep_missing_t",
            PreconditionOnFail.MARK_RAN)));

        NopException e = assertThrows(NopException.class,
            () -> engine.migrate(context(List.of(repeatable))));
        assertEquals(ERR_DB_MIGRATION_PRECONDITION_MARK_RAN_NOT_APPLICABLE.getErrorCode(),
            e.getErrorCode());

        NopDbMigrationHistory row = ledgerStore().loadHistory("R__rep_mark");
        assertNotNull(row);
        assertEquals(LedgerStates.PENDING, row.getState(),
            "the rejection writes no MARKED_RAN and allocates no attempt");
        assertEquals(Integer.valueOf(0), row.getAttempt());
        assertTrue(ledgerStore().loadAllChanges().isEmpty());
        assertFalse(tableExists("rep_mark_t"));
    }

    @Test
    void testRepeatableSucceededRerunMarkRanIsRejected() {
        engine.migrate(context(List.of(createTableMigration("R__rep_mark2", "rep_mark2_a_t"))));
        NopDbMigrationHistory before = ledgerStore().loadHistory("R__rep_mark2");
        assertEquals(LedgerStates.SUCCEEDED, before.getState());

        DbMigrationModel rerun = createTableMigration("R__rep_mark2", "rep_mark2_b_t");
        rerun.setPreconditions(List.of(tableExists("pre-rep-mark", "rep_missing_t",
            PreconditionOnFail.MARK_RAN)));

        NopException e = assertThrows(NopException.class,
            () -> engine.migrate(context(List.of(rerun))));
        assertEquals(ERR_DB_MIGRATION_PRECONDITION_MARK_RAN_NOT_APPLICABLE.getErrorCode(),
            e.getErrorCode());

        NopDbMigrationHistory after = ledgerStore().loadHistory("R__rep_mark2");
        assertEquals(LedgerStates.SUCCEEDED, after.getState(),
            "the prior success is never downgraded to MARKED_RAN");
        assertEquals(before.getAttempt(), after.getAttempt());
        assertEquals(before.getChecksum(), after.getChecksum());
        assertFalse(tableExists("rep_mark2_b_t"));
    }

    @Test
    void testMarkRanWithAllocatedAttemptIsRejected() {
        seedPending("1.0.0", 3);
        DbMigrationModel migration = createTableMigration("1.0.0", "mark_ran_attempt_t");
        migration.setPreconditions(List.of(tableExists("pre-attempt", "attempt_missing_t",
            PreconditionOnFail.MARK_RAN)));

        NopException e = assertThrows(NopException.class,
            () -> engine.migrate(context(List.of(migration))));
        assertEquals(ERR_DB_MIGRATION_PRECONDITION_MARK_RAN_NOT_APPLICABLE.getErrorCode(),
            e.getErrorCode());

        NopDbMigrationHistory row = ledgerStore().loadHistory("1.0.0");
        assertEquals(LedgerStates.PENDING, row.getState());
        assertEquals(Integer.valueOf(3), row.getAttempt(), "the attempt is not changed");
        assertTrue(ledgerStore().loadAllChanges().isEmpty());
        assertFalse(tableExists("mark_ran_attempt_t"));
    }

    @Test
    void testMarkRanWithASuccessfulChangePrefixIsRejected() {
        seedPending("1.0.0", 0);
        NopDbMigrationChange prefix = ledgerStore().getLedgerModel().newChangeEntity();
        prefix.setVersion("1.0.0");
        prefix.setAttempt(0);
        prefix.setChangeId("prefix-change");
        prefix.setRunKind(LedgerRunKind.APPLY.name());
        prefix.setApplyAttempt(0);
        prefix.setChangeOrder(0);
        prefix.setChangeType("sql");
        prefix.setState(LedgerStates.SUCCEEDED);
        prefix.setChecksum("prefix-checksum");
        prefix.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        prefix.setInstalledOn(LocalDateTime.now());
        ledgerStore().insertChange(prefix);

        DbMigrationModel migration = createTableMigration("1.0.0", "mark_ran_prefix_t");
        migration.setPreconditions(List.of(tableExists("pre-prefix", "prefix_missing_t",
            PreconditionOnFail.MARK_RAN)));

        NopException e = assertThrows(NopException.class,
            () -> engine.migrate(context(List.of(migration))));
        assertEquals(ERR_DB_MIGRATION_PRECONDITION_MARK_RAN_NOT_APPLICABLE.getErrorCode(),
            e.getErrorCode());
        assertEquals(LedgerStates.PENDING, ledgerStore().loadHistory("1.0.0").getState());
        assertEquals(Integer.valueOf(0), ledgerStore().loadHistory("1.0.0").getAttempt());
        assertFalse(tableExists("mark_ran_prefix_t"));
    }

    // ------------------------------------------------------------------
    // HALT state matrix (D12 rows not covered by Phase 2)
    // ------------------------------------------------------------------

    @Test
    void testHaltKeepsPendingWithAllocatedAttempt() {
        seedPending("1.0.0", 3);
        DbMigrationModel migration = createTableMigration("1.0.0", "halt_attempt_t");
        migration.setPreconditions(List.of(tableExists("pre-halt-attempt", "halt_missing_t",
            PreconditionOnFail.HALT)));

        NopException e = assertThrows(NopException.class,
            () -> engine.migrate(context(List.of(migration))));
        assertEquals(ERR_DB_MIGRATION_PRECONDITION_FAILED.getErrorCode(), e.getErrorCode());

        NopDbMigrationHistory row = ledgerStore().loadHistory("1.0.0");
        assertEquals(LedgerStates.PENDING, row.getState(),
            "a HALT before beginApply keeps the PENDING state (lead 2026-12-23: the D12 matrix wins)");
        assertEquals(Integer.valueOf(3), row.getAttempt(), "the attempt is not changed");
        assertTrue(ledgerStore().loadAllChanges().isEmpty());
        assertFalse(tableExists("halt_attempt_t"));

        // the PENDING row is retryable: after fixing the condition the next command runs it
        executeSql("CREATE TABLE halt_missing_t (id INT)");
        MigrationResult second = engine.migrate(context(List.of(migration)));
        assertEquals(1, second.getRecords().size());
        assertEquals(LedgerStates.SUCCEEDED, ledgerStore().loadHistory("1.0.0").getState());
        assertEquals(Integer.valueOf(4), ledgerStore().loadHistory("1.0.0").getAttempt());
        assertTrue(tableExists("halt_attempt_t"));
    }

    @Test
    void testHaltOnRunningResumeMarksDirty() {
        DbMigrationModel migration = createTableMigration("1.0.0", "halt_resume_t");
        migration.setPreconditions(List.of(tableExists("pre-halt-resume", "halt_missing_t",
            PreconditionOnFail.HALT)));
        seedRunning(migration);

        NopException e = assertThrows(NopException.class,
            () -> engine.migrate(context(List.of(migration))));
        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), e.getErrorCode(),
            "a failed resume unit is reported as the typed blocking DIRTY error");

        NopDbMigrationHistory row = ledgerStore().loadHistory("1.0.0");
        assertEquals(LedgerStates.DIRTY, row.getState(),
            "the resumed RUNNING row is fail-closed to DIRTY");
        assertEquals(Integer.valueOf(1), row.getAttempt());
        assertFalse(tableExists("halt_resume_t"));
    }

    @Test
    void testMarkRanOnRunningResumeWritesDirtyAndReportsTheSpecificCode() {
        DbMigrationModel migration = createTableMigration("1.0.0", "mark_ran_resume_t");
        migration.setPreconditions(List.of(tableExists("pre-resume-mark", "resume_missing_t",
            PreconditionOnFail.MARK_RAN)));
        seedRunning(migration);

        NopException e = assertThrows(NopException.class,
            () -> engine.migrate(context(List.of(migration))));
        assertEquals(ERR_DB_MIGRATION_PRECONDITION_MARK_RAN_NOT_APPLICABLE.getErrorCode(),
            e.getErrorCode(),
            "the specific rejection is not hidden behind the generic DIRTY wrapper");

        NopDbMigrationHistory row = ledgerStore().loadHistory("1.0.0");
        assertEquals(LedgerStates.DIRTY, row.getState(),
            "a resumed attempt can not be marked ran: it is fail-closed to DIRTY (D12)");
        assertEquals(Integer.valueOf(1), row.getAttempt());
        assertFalse(tableExists("mark_ran_resume_t"));
    }

    // ------------------------------------------------------------------
    // rollback selection still rejects MARKED_RAN
    // ------------------------------------------------------------------

    @Test
    void testRollbackSelectionRejectsMarkedRan() {
        DbMigrationModel migration = createTableMigration("1.0.0", "mark_ran_rollback_t");
        migration.setPreconditions(List.of(tableExists("pre-rollback", "rollback_missing_t",
            PreconditionOnFail.MARK_RAN)));
        engine.migrate(context(List.of(migration)));
        assertEquals(LedgerStates.MARKED_RAN, ledgerStore().loadHistory("1.0.0").getState());

        NopException e = assertThrows(NopException.class,
            () -> engine.rollback("1.0.0", context(List.of(migration))));
        assertEquals(ERR_DB_MIGRATION_ROLLBACK_STATE_INVALID.getErrorCode(), e.getErrorCode());
        assertEquals(LedgerStates.MARKED_RAN, ledgerStore().loadHistory("1.0.0").getState(),
            "the rollback rejection writes nothing");
    }

    // ------------------------------------------------------------------
    // file-driven end to end
    // ------------------------------------------------------------------

    @Test
    void testFileDrivenMarkRanThenFollowingMigration() {
        MigrationResult first = engine.migrate(fileContext(MARK_RAN_LOCATION));

        assertEquals(2, first.getRecords().size());
        assertEquals(LedgerStates.MARKED_RAN, first.getRecords().get(0).getState());
        assertEquals(LedgerStates.SUCCEEDED, first.getRecords().get(1).getState());
        assertFalse(tableExists("mark_ran_skipped_t"), "V1 was skipped");
        assertTrue(tableExists("mark_ran_following_t"), "V2 executed");
        assertEquals(1, first.getExecutedCount());
        assertEquals(LedgerStates.MARKED_RAN, ledgerStore().loadHistory("1.0.0").getState());
        assertEquals(LedgerStates.SUCCEEDED, ledgerStore().loadHistory("2.0.0").getState());

        MigrationResult second = engine.migrate(fileContext(MARK_RAN_LOCATION));
        assertTrue(second.getRecords().isEmpty(), "the second command executes nothing");
        assertEquals(Integer.valueOf(0), ledgerStore().loadHistory("1.0.0").getAttempt());
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private MigrationContext context(List<DbMigrationModel> migrations) {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace("default");
        context.setInstalledBy("test-user");
        context.setMigrationPaths(new ArrayList<>());
        context.setMigrations(migrations);
        return context;
    }

    private MigrationContext fileContext(String location) {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace("default");
        context.setInstalledBy("test-user");
        context.setMigrationPaths(List.of(location));
        return context;
    }

    private MigrationLedgerStore ledgerStore() {
        return new MigrationHistoryManager(jdbcTemplate, "default").getLedgerStore();
    }

    private void bootstrapLedger() {
        new MigrationHistoryManager(jdbcTemplate, "default").ensureHistoryTableExists(dialect);
    }

    private void seedPending(String version, int attempt) {
        seedPending(version, attempt, "seed-checksum");
    }

    private void seedPending(String version, int attempt, String checksum) {
        bootstrapLedger();
        NopDbMigrationHistory row = ledgerStore().getLedgerModel().newHistoryEntity();
        row.setVersion(version);
        row.setState(LedgerStates.PENDING);
        row.setAttempt(attempt);
        row.setAttemptKind(LedgerRunKind.APPLY.name());
        row.setApplyAttempt(attempt);
        row.setDescription("constructed " + version);
        row.setType("VERSIONED");
        row.setChecksum(checksum);
        row.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        row.setInstalledBy("test");
        row.setInstalledOn(LocalDateTime.now());
        row.setCreateTime(LocalDateTime.now());
        row.setUpdateTime(LocalDateTime.now());
        ledgerStore().insertHistoryIfAbsent(row);
    }

    private void seedRunning(DbMigrationModel migration) {
        String version = migration.getVersion();
        // the recovery gate compares the ledger checksum with the current model: the
        // constructed RUNNING row must carry it, otherwise the row is classified UNSAFE
        // before the resume unit (and its precondition) is reached
        seedPending(version, 0, MigrationChecksumAlgorithms.checksum(
            MigrationChecksumAlgorithms.currentVersion(), migration));
        ledgerStore().beginApply(version, LedgerStates.PENDING, 0, false, new LinkedHashMap<>());
        assertEquals(LedgerStates.RUNNING, ledgerStore().loadHistory(version).getState());
    }

    private static TableExistsPrecondition tableExists(String id, String tableName,
                                                       PreconditionOnFail onFail) {
        TableExistsPrecondition node = new TableExistsPrecondition();
        node.setId(id);
        node.setTableName(tableName);
        node.setOnFail(onFail);
        node.setExpect(PreconditionExpect.EXISTS);
        return node;
    }

    private static DbMigrationModel createTableMigration(String version, String tableName) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("create " + tableName);

        CreateTableChange change = new CreateTableChange();
        change.setId("create-" + tableName);
        change.setType("createTable");
        change.setName(tableName);

        ColumnDefinition idColumn = new ColumnDefinition();
        idColumn.setName("id");
        idColumn.setType(StdSqlType.VARCHAR);
        idColumn.setSize(36);
        idColumn.setPrimaryKey(true);
        idColumn.setNullable(false);
        change.setColumns(Collections.singletonList(idColumn));

        migration.setChangeset(Collections.singletonList(change));
        return migration;
    }

}
