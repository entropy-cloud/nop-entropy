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
import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dao.txn.ITransaction;
import io.nop.dao.txn.ITransactionTemplate;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.DbMigrationErrors;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.SqlChange;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Non-transactional downgrade protocol (WI5 Phase 3, D9/D10/M1/M8) on H2.
 *
 * <p>H2 commits DDL implicitly, so it is the realistic {@code supportDdlTransaction=false}
 * path: the unit is one suspended {@code runWithoutTransaction} scope and registers no unit
 * transaction, every ledger write commits independently, and the checkpoint order is
 * history {@code RUNNING} → change intent → execute → change result → history terminal.
 * A failure leaves a detectable {@code DIRTY} (success prefix) or {@code RUNNING}
 * (ledger write failed) state, never {@code SUCCEEDED}, and the next command never
 * replays it blindly.</p>
 */
class TestMigrationNonTransactionalUnit extends AbstractMigrationTestCase {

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
    // no unit transaction, checkpoint order, independent commits
    // ------------------------------------------------------------------

    @Test
    void testFalseUnitRegistersNoTransactionAndWritesCheckpointOrder() {
        List<String> events = MigrationTransactionTestSupport.events();
        MigrationTransactionTestSupport.RecordingTransactionTemplate recorder =
                new MigrationTransactionTestSupport.RecordingTransactionTemplate(transactionTemplate, events);
        IJdbcTemplate seam = MigrationTransactionTestSupport.jdbcSeam(jdbcTemplate, recorder,
                querySpace -> dialect);
        CheckpointRecordingLedgerStore store = new CheckpointRecordingLedgerStore(seam, QS);
        MigrationEngine checkpointEngine = engineWithStore(store);

        MigrationContext context = context(migration("1.0.0",
                sql("c1", "CREATE TABLE probe_order_t (id INT)")));
        context.setJdbcTemplate(seam);

        checkpointEngine.migrate(context);

        assertEquals(0, recorder.getOpenedUnitCount(),
                "the false path must not open a unit transaction");
        assertEquals(0, recorder.getDirectCommitCount(), "the unit never commits directly");
        assertEquals(0, recorder.getDirectRollbackCount(), "the unit never rolls back directly");
        assertTrue(events.stream().noneMatch(event -> event.contains("REQUIRES_NEW")),
                "no REQUIRES_NEW in the false path: " + events);
        assertEquals(Arrays.asList(
                        "beginApply:PENDING->RUNNING:1",
                        "insertChange:c1:RUNNING",
                        "finishChange:c1:SUCCEEDED",
                        "finishApply:SUCCEEDED"),
                store.getCalls(),
                "intent before execution, result before the history terminal state");
        assertEquals(LedgerStates.SUCCEEDED, history("1.0.0").getState());
    }

    @Test
    void testFailedLedgerRowsAreCommittedIndependently() throws Exception {
        MigrationContext context = context(migration("1.0.0",
                sql("c1", "CREATE TABLE commit_tbl (id INT)"),
                sql("c2", "CREATE TABLE broken_tbl (id INT")));
        context.setFailFast(false);

        assertThrows(NopException.class, () -> engine.migrate(context));

        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            assertEquals(LedgerStates.DIRTY, scalarString(statement,
                    "SELECT state FROM nop_db_migration_history WHERE version = '1.0.0'"),
                    "a fresh connection sees the committed history row");
            assertEquals(Arrays.asList(LedgerStates.SUCCEEDED, LedgerStates.FAILED),
                    stringList(statement, "SELECT state FROM nop_db_migration_change "
                            + "WHERE version = '1.0.0' ORDER BY change_order"),
                    "the intent/result rows were not rolled back");
        }
    }

    // ------------------------------------------------------------------
    // H2 false path: DDL residue is detectable, never a success
    // ------------------------------------------------------------------

    @Test
    void testH2DdlFailureLeavesDirtyAndNextCommandDoesNotReplay() {
        MigrationContext context = context(migration("1.0.0",
                sql("c1", "CREATE TABLE first_tbl (id INT)"),
                sql("c2", "CREATE TABLE broken_tbl (id INT"),
                sql("c3", "CREATE TABLE third_tbl (id INT)")));
        context.setFailFast(false);

        assertThrows(NopException.class, () -> engine.migrate(context));

        assertTrue(tableExists("first_tbl"), "H2 commits DDL implicitly: the successful prefix stays");
        assertFalse(tableExists("third_tbl"), "a change after the failure is never executed");
        NopDbMigrationHistory row = history("1.0.0");
        assertEquals(LedgerStates.DIRTY, row.getState());
        assertNotEquals(LedgerStates.SUCCEEDED, row.getState(), "a partial apply is never a success");
        List<NopDbMigrationChange> changes = changes("1.0.0", row.getAttempt());
        assertEquals(3, changes.size());
        assertEquals(LedgerStates.SUCCEEDED, changes.get(0).getState());
        assertEquals(LedgerStates.FAILED, changes.get(1).getState());
        assertEquals(LedgerStates.SKIPPED, changes.get(2).getState());

        NopException replay = assertThrows(NopException.class, () -> engine.migrate(context));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(),
                replay.getErrorCode(), "a DIRTY migration is never replayed blindly");
        assertEquals(LedgerStates.DIRTY, replay.getParam(DbMigrationErrors.ARG_STATE),
                "the blocking error carries the residual state");
        assertEquals(1, history("1.0.0").getAttempt(), "the next command allocates no new attempt");
        assertEquals(3, changes("1.0.0", 1).size(), "the next command executes and records nothing");
        assertTrue(tableExists("first_tbl"));
    }

    // ------------------------------------------------------------------
    // caller transaction is suspended; the ledger is outside it
    // ------------------------------------------------------------------

    @Test
    void testUnitRunsSuspendedAndLedgerSurvivesCallerRollback() {
        executeSql("CREATE TABLE caller_marker (id INT)");

        MigrationContext context = context(migration("1.0.0",
                sql("c1", "CREATE TABLE caller_prefix_t (id INT)"),
                sql("c2", "CREATE TABLE broken_tbl (id INT")));
        context.setFailFast(false);

        NopException[] migrationFailure = {null};
        assertThrows(NopException.class, () ->
                transactionTemplate.runInTransaction(QS, TransactionPropagation.REQUIRED, txn -> {
                    jdbcTemplate.executeUpdate(SQL.begin()
                            .append("INSERT INTO caller_marker (id) VALUES (1)").end());
                    try {
                        engine.migrate(context);
                    } catch (NopException e) {
                        migrationFailure[0] = e;
                    }
                    throw new NopException(DbMigrationErrors.ERR_DB_MIGRATION_EXECUTION_FAILED);
                }));

        assertNotNull(migrationFailure[0]);
        assertEquals(0, countRows("caller_marker"), "the caller rollback removes its own marker");
        assertEquals(LedgerStates.DIRTY, history("1.0.0").getState(),
                "the ledger was written outside the caller transaction and survives its rollback");
        assertTrue(tableExists("caller_prefix_t"), "the DDL committed independently of the caller");
    }

    // ------------------------------------------------------------------
    // M8: DIRTY always stops, failOnError only governs FAILED
    // ------------------------------------------------------------------

    @Test
    void testDirtyStopsCommandEvenWhenFailOnErrorAndFailFastAreFalse() {
        AtomicInteger executed = new AtomicInteger();
        engine.registerExecutor("countProbe", (change, context, dialect) -> executed.incrementAndGet());

        DbMigrationModel dirty = migration("1.0.0",
                sql("c1", "CREATE TABLE dirty_prefix_t (id INT)"),
                sql("c2", "CREATE TABLE broken_tbl (id INT"));
        dirty.setFailOnError(false);
        DbMigrationModel next = migration("1.0.1", typedChange("n1", "countProbe"));

        MigrationContext context = context(dirty, next);
        context.setFailFast(false);

        NopException error = assertThrows(NopException.class, () -> engine.migrate(context));

        assertEquals(LedgerStates.DIRTY, history("1.0.0").getState());
        assertNull(history("1.0.1"), "the next migration is never started after DIRTY");
        assertEquals(0, executed.get(), "no change of the next migration runs after DIRTY");
        assertNotNull(error.getParam(DbMigrationErrors.ARG_REASON),
                "the un-attempted compensation carries its typed reason on the error");
    }

    // ------------------------------------------------------------------
    // suspension can not be guaranteed -> typed rejection, zero effects
    // ------------------------------------------------------------------

    @Test
    void testNonSuspendingTemplateIsRejectedWithZeroEffects() {
        NonSuspendingTransactionTemplate nonSuspending =
                new NonSuspendingTransactionTemplate(transactionTemplate);
        MigrationContext context = context(migration("1.0.0",
                sql("c1", "CREATE TABLE never_t (id INT)")));
        context.setJdbcTemplate(MigrationTransactionTestSupport.jdbcSeam(jdbcTemplate,
                nonSuspending, querySpace -> dialect));

        NopException error = assertThrows(NopException.class, () ->
                transactionTemplate.runInTransaction(QS, TransactionPropagation.REQUIRED, txn -> {
                    engine.migrate(context);
                    return null;
                }));

        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_CALLER_TXN_NOT_SUSPENDED.getErrorCode(),
                error.getErrorCode(), "a caller transaction that is not suspended is a typed rejection");
        assertFalse(tableExists("nop_db_migration_history"), "zero ledger writes before the rejection");
        assertFalse(tableExists("never_t"), "zero changes before the rejection");
    }

    // ------------------------------------------------------------------
    // ledger write failures abort immediately
    // ------------------------------------------------------------------

    @Test
    void testResultWriteFailureLeavesDetectableRunningAndStopsExecution() {
        FailingLedgerStore store = new FailingLedgerStore(jdbcTemplate, QS,
                FailurePoint.FINISH_CHANGE_SUCCEEDED);
        MigrationEngine failingEngine = engineWithStore(store);

        MigrationContext context = context(migration("1.0.0",
                sql("c1", "CREATE TABLE result_tbl (id INT)"),
                sql("c2", "CREATE TABLE after_result_tbl (id INT)")));

        assertThrows(NopException.class, () -> failingEngine.migrate(context));

        NopDbMigrationHistory row = history("1.0.0");
        assertEquals(LedgerStates.RUNNING, row.getState(),
                "a failed result write leaves the intent row detectable");
        assertEquals(1, row.getAttempt());
        List<NopDbMigrationChange> changes = changes("1.0.0", 1);
        assertEquals(1, changes.size(), "no result row and no row for the next change");
        assertEquals(LedgerStates.RUNNING, changes.get(0).getState());
        assertTrue(tableExists("result_tbl"), "the change itself executed");
        assertFalse(tableExists("after_result_tbl"),
                "the next change is not executed after a ledger write failure");

        NopException next = assertThrows(NopException.class, () -> failingEngine.migrate(context));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(),
                next.getErrorCode(), "a RUNNING residue is never continued implicitly");
        // Phase 3 recovery classifies the residue: a sql change has no guard, so it is marked
        // DIRTY immediately instead of being replayed or left RUNNING forever.
        assertEquals(LedgerStates.DIRTY, next.getParam(DbMigrationErrors.ARG_STATE),
                "the blocking error carries the state written by recovery");
        assertEquals(LedgerStates.DIRTY, history("1.0.0").getState());
        assertFalse(tableExists("after_result_tbl"));
    }

    @Test
    void testIntentWriteFailureStopsBeforeExecutingTheChange() {
        FailingLedgerStore store = new FailingLedgerStore(jdbcTemplate, QS, FailurePoint.INSERT_CHANGE);
        MigrationEngine failingEngine = engineWithStore(store);

        MigrationContext context = context(migration("1.0.0",
                sql("c1", "CREATE TABLE intent_tbl (id INT)"),
                sql("c2", "CREATE TABLE after_intent_tbl (id INT)")));

        assertThrows(NopException.class, () -> failingEngine.migrate(context));

        assertEquals(LedgerStates.RUNNING, history("1.0.0").getState());
        assertEquals(0, changes("1.0.0", 1).size());
        assertFalse(tableExists("intent_tbl"), "the change is not executed when its intent can not be written");
        assertFalse(tableExists("after_intent_tbl"));
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private MigrationEngine engineWithStore(MigrationLedgerStore store) {
        return new MigrationEngine() {
            @Override
            protected MigrationHistoryManager newHistoryManager(MigrationContext migrationContext) {
                return new MigrationHistoryManager(migrationContext.getJdbcTemplate(),
                        migrationContext.getQuerySpace()) {
                    @Override
                    public MigrationLedgerStore getLedgerStore() {
                        return store;
                    }
                };
            }
        };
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

    private SqlChange typedChange(String id, String type) {
        SqlChange change = new SqlChange();
        change.setId(id);
        change.setType(type);
        change.setBody("SELECT 1");
        return change;
    }

    private NopDbMigrationHistory history(String version) {
        return ledger.loadHistory(version);
    }

    private List<NopDbMigrationChange> changes(String version, int attempt) {
        return ledger.loadChanges(version, attempt);
    }

    private static String scalarString(Statement statement, String sql) throws SQLException {
        try (ResultSet resultSet = statement.executeQuery(sql)) {
            return resultSet.next() ? resultSet.getString(1) : null;
        }
    }

    private static List<String> stringList(Statement statement, String sql) throws SQLException {
        List<String> values = new ArrayList<>();
        try (ResultSet resultSet = statement.executeQuery(sql)) {
            while (resultSet.next()) {
                values.add(resultSet.getString(1));
            }
        }
        return values;
    }

    /**
     * Ledger access that records the checkpoint write order of the unit: intent, execution
     * result, then the history terminal state.
     */
    private static final class CheckpointRecordingLedgerStore extends MigrationLedgerStore {
        private final List<String> calls = new ArrayList<>();

        CheckpointRecordingLedgerStore(IJdbcTemplate jdbcTemplate, String querySpace) {
            super(jdbcTemplate, querySpace);
        }

        List<String> getCalls() {
            return calls;
        }

        @Override
        public int beginApply(String version, String expectedState, int expectedAttempt,
                              boolean repeatable, Map<String, Object> metadata) {
            int attempt = super.beginApply(version, expectedState, expectedAttempt, repeatable, metadata);
            calls.add("beginApply:" + expectedState + "->" + LedgerStates.RUNNING + ":" + attempt);
            return attempt;
        }

        @Override
        public void insertChange(NopDbMigrationChange row) {
            super.insertChange(row);
            calls.add("insertChange:" + row.getChangeId() + ":" + row.getState());
        }

        @Override
        public void finishChange(NopDbMigrationChange row, String newState, Long executionTime,
                                 String errorCode, String errorMessage) {
            super.finishChange(row, newState, executionTime, errorCode, errorMessage);
            calls.add("finishChange:" + row.getChangeId() + ":" + newState);
        }

        @Override
        public void finishApply(String version, int attempt, String terminalState, long executionTime,
                                String errorCode, String errorMessage) {
            super.finishApply(version, attempt, terminalState, executionTime, errorCode, errorMessage);
            calls.add("finishApply:" + terminalState);
        }
    }

    private enum FailurePoint {
        INSERT_CHANGE,
        FINISH_CHANGE_SUCCEEDED
    }

    /**
     * Ledger access that fails exactly once at the configured write, to prove that a ledger
     * write failure aborts the command and leaves the intent row detectable.
     */
    private static final class FailingLedgerStore extends MigrationLedgerStore {
        private final FailurePoint point;
        private boolean failed;

        FailingLedgerStore(IJdbcTemplate jdbcTemplate, String querySpace, FailurePoint point) {
            super(jdbcTemplate, querySpace);
            this.point = point;
        }

        @Override
        public void insertChange(NopDbMigrationChange row) {
            if (point == FailurePoint.INSERT_CHANGE && !failed) {
                failed = true;
                throw new NopException(DbMigrationErrors.ERR_DB_MIGRATION_EXECUTION_FAILED);
            }
            super.insertChange(row);
        }

        @Override
        public void finishChange(NopDbMigrationChange row, String newState, Long executionTime,
                                 String errorCode, String errorMessage) {
            if (point == FailurePoint.FINISH_CHANGE_SUCCEEDED && !failed
                    && LedgerStates.SUCCEEDED.equals(newState)) {
                failed = true;
                throw new NopException(DbMigrationErrors.ERR_DB_MIGRATION_EXECUTION_FAILED);
            }
            super.finishChange(row, newState, executionTime, errorCode, errorMessage);
        }
    }

    /**
     * Deliberately violates the suspension contract: {@code runWithoutTransaction} runs the
     * task in the caller transaction instead of suspending it. The coordinator must reject it.
     */
    private static final class NonSuspendingTransactionTemplate implements ITransactionTemplate {
        private final ITransactionTemplate delegate;

        NonSuspendingTransactionTemplate(ITransactionTemplate delegate) {
            this.delegate = delegate;
        }

        @Override
        public boolean isQuerySpaceDefined(String querySpace) {
            return delegate.isQuerySpaceDefined(querySpace);
        }

        @Override
        public IDialect getDialectForQuerySpace(String querySpace) {
            return delegate.getDialectForQuerySpace(querySpace);
        }

        @Override
        public java.sql.Connection openConnection(String querySpace) {
            return delegate.openConnection(querySpace);
        }

        @Override
        public String getMainTxnGroup(String txnGroup) {
            return delegate.getMainTxnGroup(txnGroup);
        }

        @Override
        public ITransaction getRegisteredTransaction(String txnGroup) {
            return delegate.getRegisteredTransaction(txnGroup);
        }

        @Override
        public <T> T runWithoutTransaction(String txnGroup, Supplier<T> task) {
            // deliberately no suspension: the caller transaction stays active
            return task.get();
        }

        @Override
        public <T> T runInTransaction(String txnGroup, TransactionPropagation propagation,
                                      Function<ITransaction, T> task) {
            return delegate.runInTransaction(txnGroup, propagation, task);
        }

        @Override
        public <T> CompletionStage<T> runInTransactionAsync(String txnGroup,
                                                           TransactionPropagation propagation,
                                                           Function<ITransaction, CompletionStage<T>> task) {
            return delegate.runInTransactionAsync(txnGroup, propagation, task);
        }
    }
}
