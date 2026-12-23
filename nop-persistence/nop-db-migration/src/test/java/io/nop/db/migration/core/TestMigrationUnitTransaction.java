/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.api.core.annotations.txn.TransactionPropagation;
import io.nop.api.core.exceptions.NopException;
import io.nop.core.lang.sql.SQL;
import io.nop.dataset.IDataRow;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.DbMigrationErrors;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.InsertColumnModel;
import io.nop.db.migration.model.InsertDataChange;
import io.nop.db.migration.model.SqlChange;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Transactional unit path (WI5 Phase 2, D4/D6/D7/D8/D14) on H2 with an explicit
 * {@code supportDdlTransaction=true} override at the dialect seam.
 *
 * <p>The override only changes the capability query; the true path uses DML changes
 * because H2 rollback of DML is real while H2 DDL commits implicitly
 * (`TestH2DdlTransactionProbe`). No production dialect is claimed to support DDL
 * transactions.</p>
 */
class TestMigrationUnitTransaction extends AbstractMigrationTestCase {

    private static final String QS = "default";

    private MigrationEngine engine;
    private MigrationLedgerStore ledger;

    @BeforeEach
    @Override
    protected void setUp() throws Exception {
        super.setUp();
        engine = new MigrationEngine();
        ledger = new MigrationLedgerStore(jdbcTemplate, QS);
    }

    @AfterEach
    @Override
    protected void tearDown() throws Exception {
        super.tearDown();
    }

    // ------------------------------------------------------------------
    // true path: success and zero residue
    // ------------------------------------------------------------------

    @Test
    void testTruePathDmlUnitSucceeds() {
        executeSql("CREATE TABLE probe (id INT)");

        MigrationResult result = engine.migrate(trueContext(
                migration("1.0.0", insert("c1", "probe", 1))));

        assertEquals(1, result.getRecords().size());
        assertTrue(result.getRecords().get(0).isSuccess());
        assertEquals(1, countRows("probe"));
        NopDbMigrationHistory row = history("1.0.0");
        assertEquals(LedgerStates.SUCCEEDED, row.getState());
        assertEquals(1, row.getAttempt());
        assertEquals(1, changes("1.0.0", 1).size());
        assertEquals(LedgerStates.SUCCEEDED, changes("1.0.0", 1).get(0).getState());
    }

    @Test
    void testTruePathFailureLeavesZeroResidueAndRecordsFailed() {
        executeSql("CREATE TABLE probe (id INT)");

        assertThrows(NopException.class, () -> engine.migrate(trueContext(
                migration("1.0.0",
                        insert("c1", "probe", 1),
                        sql("c2", "INSERT INTO probe_missing (id) VALUES (1)")))));

        assertEquals(0, countRows("probe"), "the DML of the failed unit must be rolled back");
        NopDbMigrationHistory row = history("1.0.0");
        assertNotNull(row);
        assertEquals(LedgerStates.FAILED, row.getState(),
                "the failure must be recorded by a unit outside the rolled-back unit");
        assertNotEquals(LedgerStates.SUCCEEDED, row.getState());
        assertEquals(1, row.getAttempt());
        assertEquals(0, changes("1.0.0", row.getAttempt()).size(),
                "no half ledger row may survive the rollback");
    }

    /**
     * Blocker: with a caller transaction the unit insert is rolled back (not autocommit
     * residue), the ledger has no half row, and the two transactions are isolated: the
     * migration failure does not roll back the caller's marker, and the caller rollback does
     * not undo the migration ledger.
     */
    @Test
    void testTruePathCallerTransactionIsolation() {
        executeSql("CREATE TABLE probe (id INT)");
        executeSql("CREATE TABLE caller_marker (id INT)");

        MigrationContext context = trueContext(migration("1.0.0",
                insert("c1", "probe", 1),
                sql("c2", "INSERT INTO probe_missing (id) VALUES (1)")));

        int[] markerVisibleInCallerTxn = {-1};
        NopException callerRollback = assertThrows(NopException.class, () ->
                transactionTemplate.runInTransaction(QS, TransactionPropagation.REQUIRED, txn -> {
                    jdbcTemplate.executeUpdate(SQL.begin()
                            .append("INSERT INTO caller_marker (id) VALUES (1)").end());
                    try {
                        engine.migrate(context);
                        fail("the migration must fail");
                    } catch (NopException expected) {
                        // expected: the unit failure
                    }
                    markerVisibleInCallerTxn[0] = queryInt("SELECT COUNT(*) FROM caller_marker");
                    // force the caller transaction to roll back
                    throw new NopException(DbMigrationErrors.ERR_DB_MIGRATION_EXECUTION_FAILED);
                }));
        assertNotNull(callerRollback);

        assertEquals(1, markerVisibleInCallerTxn[0],
                "the migration failure must not roll back the caller's marker");
        assertEquals(0, countRows("caller_marker"), "the caller rollback must remove its marker");
        assertEquals(0, countRows("probe"), "the unit insert must be rolled back, not autocommit residue");
        NopDbMigrationHistory row = history("1.0.0");
        assertEquals(LedgerStates.FAILED, row.getState(),
                "the migration ledger must survive the caller rollback");
        assertEquals(0, changes("1.0.0", row.getAttempt()).size());
    }

    @Test
    void testTruePathFailOnErrorFalseRecordsFailedAndContinuesOutsideUnit() {
        executeSql("CREATE TABLE probe (id INT)");

        MigrationContext context = trueContext(
                migration("1.0.0",
                        insert("a1", "probe", 1),
                        sql("a2", "INSERT INTO missing_a (id) VALUES (1)")),
                migration("1.0.1", insert("b1", "probe", 2)));
        context.setFailFast(false);

        MigrationResult result = engine.migrate(context);

        assertEquals(LedgerStates.FAILED, history("1.0.0").getState());
        assertEquals(LedgerStates.SUCCEEDED, history("1.0.1").getState());
        assertEquals(1, countRows("probe"), "only the second migration's insert may survive");
        assertEquals(2, result.getRecords().size());
        assertEquals(LedgerStates.FAILED, result.getRecords().get(0).getState());
        assertEquals(LedgerStates.SUCCEEDED, result.getRecords().get(1).getState());
    }

    /**
     * D7 minor: a repeatable migration that was applied before must keep its prior success
     * when the re-run fails; the command still reports the failure.
     */
    @Test
    void testRepeatableFailureRestoresSucceeded() {
        executeSql("CREATE TABLE rep_log (id INT)");

        engine.migrate(trueContext(migration("R__rep", sql("r1", "INSERT INTO rep_log (id) VALUES (1)"))));
        NopDbMigrationHistory first = history("R__rep");
        assertEquals(LedgerStates.SUCCEEDED, first.getState());
        assertEquals(1, first.getAttempt());
        assertEquals(1, countRows("rep_log"));

        assertThrows(NopException.class, () -> engine.migrate(trueContext(
                migration("R__rep", sql("r1", "INSERT INTO rep_missing (id) VALUES (1)")))));

        NopDbMigrationHistory after = history("R__rep");
        assertEquals(LedgerStates.SUCCEEDED, after.getState(),
                "a failed re-run of a repeatable migration must not rewrite the prior success");
        assertEquals(1, after.getAttempt());
        assertEquals(1, countRows("rep_log"));
    }

    // ------------------------------------------------------------------
    // rollback forcing: notRollback NopException and Error
    // ------------------------------------------------------------------

    @Test
    void testNotRollbackExceptionStillRollsBack() {
        executeSql("CREATE TABLE probe (id INT)");
        engine.registerExecutor("notRollbackProbe", (change, context, dialect) -> {
            throw new NopException(DbMigrationErrors.ERR_DB_MIGRATION_EXECUTION_FAILED).notRollback(true);
        });

        assertThrows(NopException.class, () -> engine.migrate(trueContext(migration("1.0.0",
                insert("c1", "probe", 1),
                typedChange("c2", "notRollbackProbe")))));

        assertEquals(0, countRows("probe"), "a notRollback exception must still roll the unit back");
        assertEquals(LedgerStates.FAILED, history("1.0.0").getState());
    }

    @Test
    void testErrorStillRollsBack() {
        executeSql("CREATE TABLE probe (id INT)");
        engine.registerExecutor("errorProbe", (change, context, dialect) -> {
            throw new AssertionError("boom");
        });

        NopException error = assertThrows(NopException.class, () -> engine.migrate(trueContext(
                migration("1.0.0", insert("c1", "probe", 1), typedChange("c2", "errorProbe")))));

        assertTrue(hasCause(error, AssertionError.class), "the Error must be preserved as the cause");
        assertEquals(0, countRows("probe"), "an Error must still roll the unit back");
        assertEquals(LedgerStates.FAILED, history("1.0.0").getState());
    }

    // ------------------------------------------------------------------
    // commit outcome unknown (D8/M7)
    // ------------------------------------------------------------------

    @Test
    void testCommitFailureRereadSucceededReportsCommitted() {
        MigrationTransactionTestSupport.RecordingTransactionTemplate recorder =
                recordingTemplate(() -> {
                });

        NopException error = assertThrows(NopException.class, () -> engine.migrate(
                contextWithTemplate(recorder, migration("1.0.0"))));

        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_TXN_OUTCOME_UNKNOWN.getErrorCode(),
                error.getErrorCode());
        assertEquals(LedgerStates.SUCCEEDED, error.getParam(DbMigrationErrors.ARG_STATE));
        assertEquals(LedgerStates.SUCCEEDED, history("1.0.0").getState(),
                "a committed unit must never be rewritten by the uncertain outcome");
    }

    @Test
    void testCommitFailureRereadPendingRecordsFailed() {
        MigrationTransactionTestSupport.RecordingTransactionTemplate recorder =
                recordingTemplate(() -> executeSql("UPDATE nop_db_migration_history SET state = 'PENDING', "
                        + "attempt = 0, apply_attempt = 0 WHERE version = '1.0.0'"));

        assertThrows(NopException.class, () -> engine.migrate(
                contextWithTemplate(recorder, migration("1.0.0"))));

        NopDbMigrationHistory row = history("1.0.0");
        assertEquals(LedgerStates.FAILED, row.getState(), "a clean PENDING failure is recorded as FAILED");
        assertEquals(1, row.getAttempt());
        assertEquals(0, changes("1.0.0", 1).size());
    }

    @Test
    void testCommitFailureRereadRunningLeavesForRecovery() {
        MigrationTransactionTestSupport.RecordingTransactionTemplate recorder =
                recordingTemplate(() -> executeSql("UPDATE nop_db_migration_history SET state = 'RUNNING' "
                        + "WHERE version = '1.0.0'"));

        NopException error = assertThrows(NopException.class, () -> engine.migrate(
                contextWithTemplate(recorder, migration("1.0.0"))));

        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_TXN_OUTCOME_UNKNOWN.getErrorCode(),
                error.getErrorCode());
        assertEquals(LedgerStates.RUNNING, error.getParam(DbMigrationErrors.ARG_STATE));
        NopDbMigrationHistory row = history("1.0.0");
        assertEquals(LedgerStates.RUNNING, row.getState(),
                "a RUNNING row is left for recovery, never forced to DIRTY/FAILED");
        assertEquals(1, row.getAttempt());
    }

    // ------------------------------------------------------------------
    // D14/M3: exactly one opened unit per apply, executor never commits directly
    // ------------------------------------------------------------------

    @Test
    void testOneOpenedUnitPerApplyAndNoDirectCommitOrRollback() {
        executeSql("CREATE TABLE probe (id INT)");
        MigrationTransactionTestSupport.RecordingTransactionTemplate recorder =
                new MigrationTransactionTestSupport.RecordingTransactionTemplate(
                        transactionTemplate, MigrationTransactionTestSupport.events());

        engine.migrate(contextWithTemplate(recorder, migration("1.0.0", insert("c1", "probe", 1))));

        assertEquals(1, recorder.getOpenedUnitCount(), "exactly one opened unit for one apply");
        assertEquals(0, recorder.getDirectCommitCount(), "the executor must not commit");
        assertEquals(0, recorder.getDirectRollbackCount(), "the executor must not roll back");
    }

    @Test
    void testFailedApplyOpensTheApplyUnitAndTheFailureRecordUnit() {
        executeSql("CREATE TABLE probe (id INT)");
        MigrationTransactionTestSupport.RecordingTransactionTemplate recorder =
                new MigrationTransactionTestSupport.RecordingTransactionTemplate(
                        transactionTemplate, MigrationTransactionTestSupport.events());

        assertThrows(NopException.class, () -> engine.migrate(contextWithTemplate(recorder,
                migration("1.0.0",
                        insert("c1", "probe", 1),
                        sql("c2", "INSERT INTO probe_missing (id) VALUES (1)")))));

        assertEquals(2, recorder.getOpenedUnitCount(),
                "the rolled-back apply unit plus the unit that records FAILED");
        assertEquals(0, recorder.getDirectCommitCount());
        assertEquals(0, recorder.getDirectRollbackCount());
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private MigrationContext trueContext(DbMigrationModel... migrations) {
        MigrationContext context = context(migrations);
        context.setJdbcTemplate(MigrationTransactionTestSupport.jdbcSeam(jdbcTemplate,
                transactionTemplate,
                querySpace -> MigrationTransactionTestSupport.withDdlTransactionSupport(dialect, true)));
        return context;
    }

    private MigrationContext context(DbMigrationModel... migrations) {
        MigrationContext context = new MigrationContext();
        // this test deliberately uses the <sql> escape hatch / legacy SQL
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace(QS);
        context.setInstalledBy("test-user");
        // the fixture pre-creates the probe table to exercise the unit transaction
        context.setAllowExisting(true);
        context.setMigrationPaths(new ArrayList<>());
        context.setMigrations(new ArrayList<>(Arrays.asList(migrations)));
        return context;
    }

    private MigrationContext contextWithTemplate(MigrationTransactionTestSupport.RecordingTransactionTemplate txn,
                                                 DbMigrationModel... migrations) {
        MigrationContext context = context(migrations);
        context.setJdbcTemplate(MigrationTransactionTestSupport.jdbcSeam(jdbcTemplate, txn,
                querySpace -> MigrationTransactionTestSupport.withDdlTransactionSupport(dialect, true)));
        return context;
    }

    private MigrationTransactionTestSupport.RecordingTransactionTemplate recordingTemplate(
            Runnable afterFirstOpenedUnit) {
        MigrationTransactionTestSupport.RecordingTransactionTemplate recorder =
                new MigrationTransactionTestSupport.RecordingTransactionTemplate(
                        transactionTemplate, MigrationTransactionTestSupport.events());
        recorder.setAfterFirstOpenedUnit(afterFirstOpenedUnit);
        return recorder;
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

    private SqlChange typedChange(String id, String type) {
        SqlChange change = new SqlChange();
        change.setId(id);
        change.setType(type);
        change.setBody("SELECT 1");
        return change;
    }

    private InsertDataChange insert(String id, String table, Number value) {
        InsertDataChange change = new InsertDataChange();
        change.setId(id);
        change.setType("insertData");
        change.setTableName(table);
        InsertColumnModel column = new InsertColumnModel();
        column.setName("id");
        column.setValueNumeric(value);
        change.setColumns(new ArrayList<>(List.of(column)));
        return change;
    }

    private NopDbMigrationHistory history(String version) {
        return ledger.loadHistory(version);
    }

    private List<NopDbMigrationChange> changes(String version, int attempt) {
        return ledger.loadChanges(version, attempt);
    }

    private int queryInt(String sql) {
        Integer value = jdbcTemplate.executeQuery(SQL.begin().append(sql).end(), dataSet -> {
            for (IDataRow row : dataSet) {
                return row.getInt(0);
            }
            return null;
        });
        return value == null ? 0 : value;
    }

    private static boolean hasCause(Throwable error, Class<? extends Throwable> type) {
        Throwable current = error;
        while (current != null) {
            if (type.isInstance(current)) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }
}
