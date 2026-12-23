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
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStateMachine;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.AddColumnChange;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.DropColumnChange;
import io.nop.db.migration.model.DropTableChange;
import io.nop.db.migration.model.RollbackDefinition;
import io.nop.db.migration.model.SqlChange;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_REASON;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_COMPENSATION_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE;
import static io.nop.db.migration.core.RepairOption.Kind.COMPENSATE;
import static io.nop.db.migration.core.RepairOption.Kind.REMOVE_FAILED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The WI8 fault-injection matrix (plan Phase 5): eight rows over the four classes the roadmap
 * requires - compensable, non-compensable, compensation failure, and whether the following
 * migration runs - plus the {@code failFast=false} stop and the state-vocabulary check.
 *
 * <p>Every row drives the real public entry points ({@link MigrationEngine#migrate} and
 * {@link MigrationEngine#repair}) and asserts all four dimensions at once: the history state,
 * the change-row states, the database effect, and whether the next migration executed. Rows
 * 1-6 fix {@code failFast=true}; the {@code failFast=false} DIRTY stop is a separate case.</p>
 */
class TestWi8FaultInjectionMatrix extends AbstractMigrationTestCase {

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
    // row 1: compensable, compensation succeeds, failOnError=true
    // ==================================================================

    @Test
    void testRow1CompensableSuccessFailOnErrorTrue() {
        DbMigrationModel failing = compensableFailingMigration("1.0.0", "mx1_ok_t", "mx1_missing_t");
        DbMigrationModel next = nextMigration("1.0.1", "mx1_next_t");

        assertThrows(NopException.class,
                () -> engine.migrate(contextAllowDestructive(failing, next)));

        NopDbMigrationHistory history = history("1.0.0");
        assertEquals(LedgerStates.FAILED, history.getState(), "a compensated failure is FAILED");
        assertNotEquals(LedgerStates.SUCCEEDED, history.getState(),
                "a failed migration is never recorded as succeeded");
        assertCompensatedPrefix(history, "1.0.0", "c0", "c1");
        assertFalse(tableExists("mx1_ok_t"), "the inverse of the prefix executed");
        assertNextNotExecuted("1.0.1", "mx1_next_t");
    }

    // ==================================================================
    // row 2: compensable, compensation succeeds, failOnError=false
    // ==================================================================

    @Test
    void testRow2CompensableSuccessFailOnErrorFalse() {
        DbMigrationModel failing = compensableFailingMigration("1.0.0", "mx2_ok_t", "mx2_missing_t");
        failing.setFailOnError(false);
        DbMigrationModel next = nextMigration("1.0.1", "mx2_next_t");

        engine.migrate(contextAllowDestructive(failing, next));

        NopDbMigrationHistory history = history("1.0.0");
        assertEquals(LedgerStates.FAILED, history.getState());
        assertCompensatedPrefix(history, "1.0.0", "c0", "c1");
        assertFalse(tableExists("mx2_ok_t"));
        assertEquals(LedgerStates.SUCCEEDED, history("1.0.1").getState(),
                "failOnError=false continues after a FAILED migration");
        assertTrue(tableExists("mx2_next_t"), "the following migration really executed");
    }

    // ==================================================================
    // row 3: compensable but the compensation fails, failOnError=true
    // ==================================================================

    @Test
    void testRow3CompensationFailureFailOnErrorTrue() {
        executeSql("CREATE TABLE mx3_t (id INT)");
        DbMigrationModel failing = migration("1.0.0",
                changes(addColumn("c0", "mx3_t", "col_a"),
                        addColumn("c1", "mx3_missing_t", "col")),
                changes(dropColumn("r0", "mx3_t", "absent_col"),
                        dropColumn("r1", "mx3_missing_t", "col")));
        DbMigrationModel next = nextMigration("1.0.1", "mx3_next_t");

        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(contextAllowDestructive(failing, next)));

        assertEquals(ERR_DB_MIGRATION_COMPENSATION_FAILED.getErrorCode(), error.getErrorCode());
        assertEquals("c0", error.getParam(ARG_CHANGE_ID),
                "the error carries the forward change whose inverse failed");
        NopDbMigrationHistory history = history("1.0.0");
        assertEquals(LedgerStates.DIRTY, history.getState());
        assertNotEquals(LedgerStates.SUCCEEDED, history.getState());
        assertCompensationFailed(history, "1.0.0", "c0", "c1");
        assertTrue(jdbcTemplate.existsColumn(QS, null, "mx3_t", "col_a"),
                "the failed compensation left the forward effect in place");
        assertNextNotExecuted("1.0.1", "mx3_next_t");
    }

    // ==================================================================
    // row 4: compensation fails, failOnError=false does not cross DIRTY
    // ==================================================================

    @Test
    void testRow4CompensationFailureFailOnErrorFalse() {
        executeSql("CREATE TABLE mx4_t (id INT)");
        DbMigrationModel failing = migration("1.0.0",
                changes(addColumn("c0", "mx4_t", "col_a"),
                        addColumn("c1", "mx4_missing_t", "col")),
                changes(dropColumn("r0", "mx4_t", "absent_col"),
                        dropColumn("r1", "mx4_missing_t", "col")));
        failing.setFailOnError(false);
        DbMigrationModel next = nextMigration("1.0.1", "mx4_next_t");

        assertThrows(NopException.class,
                () -> engine.migrate(contextAllowDestructive(failing, next)));

        NopDbMigrationHistory history = history("1.0.0");
        assertEquals(LedgerStates.DIRTY, history.getState(),
                "DIRTY is not crossed by failOnError=false");
        assertCompensationFailed(history, "1.0.0", "c0", "c1");
        assertTrue(jdbcTemplate.existsColumn(QS, null, "mx4_t", "col_a"));
        assertNextNotExecuted("1.0.1", "mx4_next_t");
    }

    // ==================================================================
    // row 5: non-compensable (failed change may have executed), failOnError=true
    // ==================================================================

    @Test
    void testRow5NonCompensableFailOnErrorTrue() {
        DbMigrationModel failing = migration("1.0.0",
                changes(sql("c0", "CREATE TABLE mx5_ok_t (id INT)"),
                        sql("c1", "CREATE TABLE broken_tbl (id INT")),
                changes(sql("r0", "DROP TABLE mx5_ok_t"),
                        sql("r1", "DROP TABLE broken_tbl")));
        DbMigrationModel next = nextMigration("1.0.1", "mx5_next_t");

        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(context(failing, next)));

        NopDbMigrationHistory history = history("1.0.0");
        assertEquals(LedgerStates.DIRTY, history.getState());
        assertNotEquals(LedgerStates.SUCCEEDED, history.getState());
        assertEquals(LedgerStates.SUCCEEDED, applyRow("1.0.0", history.getAttempt(), "c0").getState(),
                "a not-attempted compensation leaves the forward rows untouched");
        assertEquals(0, inverseCount("1.0.0", history.getAttempt()),
                "a non-compensable prefix executes zero inverse operations");
        assertTrue(tableExists("mx5_ok_t"), "the forward effect is not silently undone");
        String reason = String.valueOf(error.getParam(ARG_REASON));
        assertTrue(reason.contains(CompensabilityReason.FAILED_CHANGE_MAY_HAVE_EXECUTED.name()), reason);
        assertNextNotExecuted("1.0.1", "mx5_next_t");
    }

    // ==================================================================
    // row 6: non-compensable (destructive inverse not allowed), failOnError=false
    // ==================================================================

    @Test
    void testRow6NonCompensableFailOnErrorFalse() {
        DbMigrationModel failing = migration("1.0.0",
                changes(createTable("c0", "mx6_ok_t"),
                        addColumn("c1", "mx6_missing_t", "col")),
                changes(dropTable("r0", "mx6_ok_t"),
                        dropColumn("r1", "mx6_missing_t", "col")));
        failing.setFailOnError(false);
        DbMigrationModel next = nextMigration("1.0.1", "mx6_next_t");

        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(context(failing, next)));

        NopDbMigrationHistory history = history("1.0.0");
        assertEquals(LedgerStates.DIRTY, history.getState(),
                "a non-compensable prefix is DIRTY and is not crossed");
        assertEquals(LedgerStates.SUCCEEDED, applyRow("1.0.0", history.getAttempt(), "c0").getState());
        assertEquals(0, inverseCount("1.0.0", history.getAttempt()));
        assertTrue(tableExists("mx6_ok_t"));
        String reason = String.valueOf(error.getParam(ARG_REASON));
        assertTrue(reason.contains(CompensabilityReason.DESTRUCTIVE_NOT_ALLOWED.name()), reason);
        assertNextNotExecuted("1.0.1", "mx6_next_t");
    }

    // ==================================================================
    // row 7: DIRTY -> repair --compensate succeeds -> PENDING -> migrate runs
    // ==================================================================

    @Test
    void testRow7RepairCompensateSuccessThenMigrate() {
        DbMigrationModel earlier = migration("0.9.0",
                changes(createTable("e0", "mx7_old_t")), null);
        DbMigrationModel failing = compensableFailingMigration("1.0.0", "mx7_ok_t", "mx7_missing_t");
        DbMigrationModel next = nextMigration("1.0.1", "mx7_next_t");

        assertThrows(NopException.class,
                () -> engine.migrate(context(earlier, failing, next)));
        NopDbMigrationHistory history = history("1.0.0");
        assertEquals(LedgerStates.DIRTY, history.getState());
        int applyAttempt = history.getAttempt();

        Logger logger = (Logger) LoggerFactory.getLogger(MigrationEngine.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        MigrationRepairResult result;
        logger.addAppender(appender);
        try {
            result = engine.repair(MigrationRepairRequest.of(COMPENSATE, "1.0.0"),
                    contextAllowDestructive(earlier, failing, next));
        } finally {
            logger.detachAppender(appender);
        }

        assertEquals(LedgerStates.PENDING, result.getTerminalState());
        assertEquals(LedgerStates.PENDING, history("1.0.0").getState());
        assertEquals(applyAttempt, history("1.0.0").getAttempt(),
                "the repair keeps the forward APPLY attempt on the history row");
        NopDbMigrationChange forward = applyRow("1.0.0", applyAttempt, "c0");
        assertEquals(LedgerStates.COMPENSATED, forward.getState());
        assertEquals(result.getCompensationAttempt(), forward.getCompensatedByAttempt());
        List<NopDbMigrationChange> inverse = store.loadChanges("1.0.0",
                result.getCompensationAttempt());
        assertEquals(1, inverse.size());
        assertEquals(LedgerStates.SUCCEEDED, inverse.get(0).getState());
        assertFalse(tableExists("mx7_ok_t"), "the repair really executed the inverse");

        // never crosses migrations: the earlier migration's rows and effect are untouched
        NopDbMigrationHistory earlierHistory = history("0.9.0");
        assertEquals(LedgerStates.SUCCEEDED, earlierHistory.getState());
        assertNull(store.loadChanges("0.9.0", earlierHistory.getAttempt()).get(0)
                .getCompensatedByAttempt());
        assertTrue(tableExists("mx7_old_t"));

        // re-entry does not repeat the completed inverse: a second compensate is a typed
        // rejection and allocates no new attempt
        NopException reentry = assertThrows(NopException.class,
                () -> engine.repair(MigrationRepairRequest.of(COMPENSATE, "1.0.0"),
                        contextAllowDestructive(earlier, failing, next)));
        assertEquals(ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE.getErrorCode(), reentry.getErrorCode());
        assertEquals(result.getCompensationAttempt(), maxChangeAttempt("1.0.0"),
                "no second compensation attempt is allocated");

        // the next migrate executes the repaired migration and the following one
        executeSql("CREATE TABLE mx7_missing_t (id INT)");
        engine.migrate(contextAllowDestructive(earlier, failing, next));
        assertEquals(LedgerStates.SUCCEEDED, history("1.0.0").getState());
        assertTrue(tableExists("mx7_ok_t"));
        assertTrue(tableExists("mx7_next_t"));

        String audit = appender.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .filter(message -> message.contains("nop.db-migration.repair:"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no repair audit line: " + appender.list));
        assertTrue(audit.contains("action=COMPENSATE"), audit);
        assertTrue(audit.contains("version=1.0.0"), audit);
    }

    // ==================================================================
    // row 8: DIRTY -> repair --compensate fails -> DIRTY -> migrate blocked
    // ==================================================================

    @Test
    void testRow8RepairCompensateFailureKeepsDirty() {
        executeSql("CREATE TABLE mx8_t (id INT)");
        DbMigrationModel failing = migration("1.0.0",
                changes(addColumn("c0", "mx8_t", "col_a"),
                        addColumn("c1", "mx8_missing_t", "col")),
                changes(dropColumn("r0", "mx8_t", "absent_col"),
                        dropColumn("r1", "mx8_missing_t", "col")));
        DbMigrationModel next = nextMigration("1.0.1", "mx8_next_t");

        assertThrows(NopException.class,
                () -> engine.migrate(context(failing, next)));
        NopDbMigrationHistory history = history("1.0.0");
        assertEquals(LedgerStates.DIRTY, history.getState());
        int applyAttempt = history.getAttempt();

        NopException error = assertThrows(NopException.class,
                () -> engine.repair(MigrationRepairRequest.of(COMPENSATE, "1.0.0"),
                        contextAllowDestructive(failing, next)));

        assertEquals(ERR_DB_MIGRATION_COMPENSATION_FAILED.getErrorCode(), error.getErrorCode());
        assertEquals("c0", error.getParam(ARG_CHANGE_ID));
        assertEquals(LedgerStates.DIRTY, history("1.0.0").getState(),
                "a failed repair compensation keeps DIRTY");
        assertCompensationFailed(history("1.0.0"), "1.0.0", "c0", "c1");
        assertTrue(jdbcTemplate.existsColumn(QS, null, "mx8_t", "col_a"),
                "the forward effect remains after the failed compensation");

        // no further inverse runs and the DIRTY gate blocks the next migration
        assertThrows(NopException.class,
                () -> engine.migrate(contextAllowDestructive(failing, next)));
        assertNextNotExecuted("1.0.1", "mx8_next_t");
        assertEquals(applyAttempt, history("1.0.0").getAttempt());
    }

    // ==================================================================
    // the separate failFast=false case (not merged into a matrix row)
    // ==================================================================

    @Test
    void testDirtyStopsEvenWhenFailFastIsFalse() {
        DbMigrationModel failing = migration("1.0.0",
                changes(sql("c0", "CREATE TABLE mx9_ok_t (id INT)"),
                        sql("c1", "CREATE TABLE broken_tbl (id INT")),
                changes(sql("r0", "DROP TABLE mx9_ok_t"),
                        sql("r1", "DROP TABLE broken_tbl")));
        failing.setFailOnError(false);
        DbMigrationModel next = nextMigration("1.0.1", "mx9_next_t");
        MigrationContext context = context(failing, next);
        context.setFailFast(false);

        assertThrows(NopException.class, () -> engine.migrate(context));

        assertEquals(LedgerStates.DIRTY, history("1.0.0").getState(),
                "a DIRTY migration stops the command regardless of failFast/failOnError");
        assertNextNotExecuted("1.0.1", "mx9_next_t");
    }

    // ==================================================================
    // the state vocabulary and the repair edges match design 01 §6.2
    // ==================================================================

    @Test
    void testStateVocabularyAndRepairEdgesMatchDesign() {
        assertFalse(LedgerStateMachine.isKnownHistoryState("COMPENSATING"),
                "there is no COMPENSATING history state");
        assertFalse(LedgerStateMachine.isKnownChangeState("COMPENSATING"),
                "there is no COMPENSATING change state");

        assertEquals(LedgerStateMachine.Support.INVALID,
                LedgerStateMachine.repairHistoryTransition(LedgerStates.FAILED,
                        LedgerStates.SUCCEEDED, false),
                "there is no FAILED -> SUCCEEDED repair edge");
        assertEquals(LedgerStateMachine.Support.INVALID,
                LedgerStateMachine.repairHistoryTransition(LedgerStates.DIRTY,
                        LedgerStates.ROLLING_BACK, false),
                "no repair or compensation edge enters ROLLING_BACK");
        assertEquals(LedgerStateMachine.Support.SUPPORTED,
                LedgerStateMachine.historyTransition(LedgerStates.SUCCEEDED,
                        LedgerStates.ROLLING_BACK, false),
                "the normal rollback edge is unchanged");
    }

    // ==================================================================
    // end-to-end: migrate failure -> automatic compensation -> repair
    // (remove-failed) -> migrate again
    // ==================================================================

    @Test
    void testEndToEndMigrateAutoCompensateRepairThenMigrate() {
        DbMigrationModel migration = migration("1.0.0",
                changes(createTable("c0", "e2e_ok_t"),
                        addColumn("c1", "e2e_missing_t", "col")),
                changes(dropTable("r0", "e2e_ok_t"),
                        dropColumn("r1", "e2e_missing_t", "col")));

        assertThrows(NopException.class,
                () -> engine.migrate(contextAllowDestructive(migration)));
        NopDbMigrationHistory failed = history("1.0.0");
        assertEquals(LedgerStates.FAILED, failed.getState());
        assertEquals(LedgerStates.COMPENSATED,
                applyRow("1.0.0", failed.getAttempt(), "c0").getState());
        assertFalse(tableExists("e2e_ok_t"));

        MigrationRepairResult repaired = engine.repair(
                MigrationRepairRequest.of(REMOVE_FAILED, "1.0.0").withConfirmation(),
                contextAllowDestructive(migration));
        assertEquals(LedgerStates.PENDING, repaired.getTerminalState());
        assertEquals(LedgerStates.PENDING, history("1.0.0").getState());
        assertTrue(store.loadAllChanges().isEmpty(),
                "the failed attempt's rows and its compensation rows are removed");

        executeSql("CREATE TABLE e2e_missing_t (id INT)");
        engine.migrate(contextAllowDestructive(migration));
        assertEquals(LedgerStates.SUCCEEDED, history("1.0.0").getState());
        assertTrue(tableExists("e2e_ok_t"));
        assertTrue(jdbcTemplate.existsColumn(QS, null, "e2e_missing_t", "col"));
    }

    // ==================================================================
    // shared assertions: history, change rows, database effect, next migration
    // ==================================================================

    private void assertCompensatedPrefix(NopDbMigrationHistory history, String version,
                                         String prefixChangeId, String failedChangeId) {
        List<NopDbMigrationChange> apply = store.loadChanges(version, history.getAttempt());
        assertEquals(2, apply.size());
        NopDbMigrationChange prefix = apply.get(0);
        assertEquals(prefixChangeId, prefix.getChangeId());
        assertEquals(LedgerStates.COMPENSATED, prefix.getState());
        assertNotNull(prefix.getCompensatedByAttempt(),
                "a successful compensation writes compensated_by_attempt");
        assertEquals(failedChangeId, apply.get(1).getChangeId());
        assertEquals(LedgerStates.FAILED, apply.get(1).getState());
        for (NopDbMigrationChange row : apply) {
            assertNotEquals(LedgerStates.SUCCEEDED, row.getState(),
                    "no forward row of a failed migration stays SUCCEEDED");
        }

        List<NopDbMigrationChange> inverse = store.loadChanges(version,
                prefix.getCompensatedByAttempt());
        assertEquals(1, inverse.size(), "only the executed prefix position has an inverse");
        assertEquals(LedgerRunKind.ROLLBACK.name(), inverse.get(0).getRunKind());
        assertEquals(LedgerStates.SUCCEEDED, inverse.get(0).getState());
        assertEquals(history.getAttempt(), inverse.get(0).getApplyAttempt(),
                "the inverse lives in its own attempt but points at the forward attempt");
    }

    private void assertCompensationFailed(NopDbMigrationHistory history, String version,
                                          String failedPrefixChangeId, String failedChangeId) {
        List<NopDbMigrationChange> apply = store.loadChanges(version, history.getAttempt());
        assertEquals(2, apply.size());
        NopDbMigrationChange prefix = apply.get(0);
        assertEquals(failedPrefixChangeId, prefix.getChangeId());
        assertEquals(LedgerStates.COMPENSATION_FAILED, prefix.getState());
        assertNull(prefix.getCompensatedByAttempt(),
                "a failed compensation never writes compensated_by_attempt");
        assertEquals(failedChangeId, apply.get(1).getChangeId());
        assertEquals(LedgerStates.FAILED, apply.get(1).getState());

        int compensationAttempt = maxChangeAttempt(version);
        assertTrue(compensationAttempt > history.getAttempt());
        List<NopDbMigrationChange> inverse = store.loadChanges(version, compensationAttempt);
        assertEquals(1, inverse.size(), "the remaining inverse operations are not executed");
        assertEquals(LedgerStates.FAILED, inverse.get(0).getState());
    }

    private void assertNextNotExecuted(String nextVersion, String nextTable) {
        assertNull(history(nextVersion), "the following migration never started");
        assertFalse(tableExists(nextTable), "the following migration never executed");
    }

    // ==================================================================
    // fixtures and helpers
    // ==================================================================

    private DbMigrationModel compensableFailingMigration(String version, String okTable,
                                                         String missingTable) {
        return migration(version,
                changes(createTable("c0", okTable),
                        addColumn("c1", missingTable, "col")),
                changes(dropTable("r0", okTable),
                        dropColumn("r1", missingTable, "col")));
    }

    /** The following migration: its table proves whether it executed. */
    private DbMigrationModel nextMigration(String version, String tableName) {
        return migration(version, changes(createTable("n1", tableName)), null);
    }

    private NopDbMigrationHistory history(String version) {
        return store.loadHistory(version);
    }

    private NopDbMigrationChange applyRow(String version, int attempt, String changeId) {
        return store.loadChange(version, attempt, changeId);
    }

    private int inverseCount(String version, int applyAttempt) {
        return store.loadChangesByApplyAttempt(version, applyAttempt,
                LedgerRunKind.ROLLBACK.name()).size();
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

    private MigrationContext context(DbMigrationModel... migrations) {
        MigrationContext context = new MigrationContext();
        // the failure fixtures deliberately use the <sql> escape hatch
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace(QS);
        context.setInstalledBy("test-user");
        // the fixture pre-creates the target table to inject the fault
        context.setAllowExisting(true);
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

    private DropColumnChange dropColumn(String id, String tableName, String columnName) {
        DropColumnChange change = new DropColumnChange();
        change.setId(id);
        change.setType("dropColumn");
        change.setTableName(tableName);
        change.setColumnName(columnName);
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
