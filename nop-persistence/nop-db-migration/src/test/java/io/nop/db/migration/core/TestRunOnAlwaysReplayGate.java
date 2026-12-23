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
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.RunOnChange;
import io.nop.db.migration.api.ReplayClass;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.AlterColumnChange;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.InsertColumnModel;
import io.nop.db.migration.model.InsertDataChange;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_TYPE;
import static io.nop.db.migration.DbMigrationErrors.ARG_REPLAY_CLASS;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_RUN_ON_ALWAYS_NOT_REPLAYABLE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The plan-time consumer of the replay classification (D6/R4): a
 * {@code runOn=ALWAYS} migration is rejected before an attempt is allocated and
 * before any change row is written when a change is not replayable.
 *
 * <p>The five truth-table rows are asserted on the predicate directly; the
 * wiring is asserted through the engine (a rejected migration leaves the seeded
 * history row PENDING with attempt 0 and no change rows). The applied branch is
 * pinned as it is: an already applied version under ALWAYS still returns early,
 * because runtime re-execution belongs to the recovery work item (F5).</p>
 */
class TestRunOnAlwaysReplayGate extends AbstractMigrationTestCase {

    private static final String QS = "default";
    private static final String VERSION = "1.0.0";

    private MigrationEngine engine;
    private MigrationLedgerStore ledger;

    @BeforeEach
    @Override
    protected void setUp() throws Exception {
        super.setUp();
        engine = new MigrationEngine();
        ledger = new MigrationLedgerStore(jdbcTemplate, QS);
    }

    // ------------------------------------------------------------------
    // truth table
    // ------------------------------------------------------------------

    @Test
    void testRejectionPredicateTruthTable() {
        // NON_REPLAYABLE: rejected on every dialect
        assertTrue(MigrationReplayPlanner.rejects(ReplayClass.NON_REPLAYABLE, false));
        assertTrue(MigrationReplayPlanner.rejects(ReplayClass.NON_REPLAYABLE, true));
        // MANUAL: rejected on every dialect
        assertTrue(MigrationReplayPlanner.rejects(ReplayClass.MANUAL, false));
        assertTrue(MigrationReplayPlanner.rejects(ReplayClass.MANUAL, true));
        // TRANSACTIONAL_ONLY: only rejected without DDL transaction support
        assertTrue(MigrationReplayPlanner.rejects(ReplayClass.TRANSACTIONAL_ONLY, false));
        assertFalse(MigrationReplayPlanner.rejects(ReplayClass.TRANSACTIONAL_ONLY, true));
        // GUARDED / REPLAY_SAFE: never rejected
        assertFalse(MigrationReplayPlanner.rejects(ReplayClass.GUARDED, false));
        assertFalse(MigrationReplayPlanner.rejects(ReplayClass.GUARDED, true));
        assertFalse(MigrationReplayPlanner.rejects(ReplayClass.REPLAY_SAFE, false));
        assertFalse(MigrationReplayPlanner.rejects(ReplayClass.REPLAY_SAFE, true));
    }

    // ------------------------------------------------------------------
    // wiring: rejection before any attempt / change row
    // ------------------------------------------------------------------

    @Test
    void testAlwaysWithNonReplayableChangeFailsBeforeAttemptAndChangeRows() {
        InsertDataChange insert = insert("always-in", "always_t");
        DbMigrationModel migration = migration(always(), insert);

        NopException error = assertThrows(NopException.class, () -> engine.migrate(context(migration)));

        assertEquals(ERR_DB_MIGRATION_RUN_ON_ALWAYS_NOT_REPLAYABLE.getErrorCode(), error.getErrorCode());
        assertEquals(VERSION, error.getParam(ARG_VERSION));
        assertEquals("always-in", error.getParam(ARG_CHANGE_ID));
        assertEquals("insertData", error.getParam(ARG_CHANGE_TYPE));
        assertEquals(ReplayClass.NON_REPLAYABLE.name(), error.getParam(ARG_REPLAY_CLASS));

        NopDbMigrationHistory history = ledger.loadHistory(VERSION);
        assertNotNull(history, "the pre-unit seed row is the only ledger write");
        assertEquals(LedgerStates.PENDING, history.getState());
        assertEquals(0, history.getAttempt(), "no attempt is allocated");
        assertEquals(0L, countChangeRows(), "no change row is written");
        assertFalse(tableExists("always_t"), "nothing executed");
    }

    @Test
    void testAlwaysWithManualChangeIsRejected() {
        // sql is MANUAL: the escape hatch is allowed so the rejection is the replay gate
        io.nop.db.migration.model.SqlChange sql = new io.nop.db.migration.model.SqlChange();
        sql.setId("always-sql");
        sql.setType("sql");
        sql.setReason("runOn test");
        sql.setBody("CREATE TABLE always_sql_t (id INT)");
        MigrationContext context = context(migration(always(), sql));
        context.setSqlEscapeHatchPolicy(io.nop.db.migration.SqlEscapeHatchPolicy.ALLOW);

        NopException error = assertThrows(NopException.class, () -> engine.migrate(context));

        assertEquals(ERR_DB_MIGRATION_RUN_ON_ALWAYS_NOT_REPLAYABLE.getErrorCode(), error.getErrorCode());
        assertEquals(ReplayClass.MANUAL.name(), error.getParam(ARG_REPLAY_CLASS));
        assertEquals(0L, countChangeRows());
        assertFalse(tableExists("always_sql_t"));
    }

    @Test
    void testAlwaysWithGuardedChangeExecutes() {
        CreateTableChange createTable = createTable("always-ct", "always_guarded_t");
        MigrationResult result = engine.migrate(context(migration(always(), createTable)));

        assertEquals(1, result.getRecords().size());
        assertTrue(result.getRecords().get(0).isSuccess());
        assertEquals(LedgerStates.SUCCEEDED, ledger.loadHistory(VERSION).getState());
        assertTrue(tableExists("always_guarded_t"));
    }

    @Test
    void testTransactionalOnlyIsRejectedWithoutDdlTransactionSupport() {
        executeSql("CREATE TABLE always_alter_t (id INT, name VARCHAR(20))");

        NopException error = assertThrows(NopException.class, () -> engine.migrate(
                context(migration(always(), alterColumn("always-alt", "always_alter_t")))));

        assertEquals(ERR_DB_MIGRATION_RUN_ON_ALWAYS_NOT_REPLAYABLE.getErrorCode(), error.getErrorCode());
        assertEquals(ReplayClass.TRANSACTIONAL_ONLY.name(), error.getParam(ARG_REPLAY_CLASS));
        assertEquals(0L, countChangeRows());
    }

    @Test
    void testTransactionalOnlyIsAcceptedWhenDdlTransactionIsSupported() {
        executeSql("CREATE TABLE always_alter_t (id INT, name VARCHAR(20))");
        MigrationContext context = context(migration(always(), alterColumn("always-alt", "always_alter_t")));
        // forced capability override: H2 is the non-transactional path otherwise
        IJdbcTemplate seam = MigrationTransactionTestSupport.jdbcSeam(jdbcTemplate, transactionTemplate,
                querySpace -> MigrationTransactionTestSupport.withDdlTransactionSupport(dialect, true));
        context.setJdbcTemplate(seam);

        MigrationResult result = engine.migrate(context);

        assertEquals(1, result.getRecords().size());
        assertTrue(result.getRecords().get(0).isSuccess());
        assertEquals(LedgerStates.SUCCEEDED, ledger.loadHistory(VERSION).getState());
    }

    // ------------------------------------------------------------------
    // pinned current behavior: an applied version still returns early
    // ------------------------------------------------------------------

    @Test
    void testAppliedVersionUnderAlwaysStillReturnsEarly() {
        executeSql("CREATE TABLE applied_t (id INT)");
        DbMigrationModel migration = migration(new DbMigrationModel(), insert("applied-in", "applied_t"));
        engine.migrate(context(migration));
        NopDbMigrationHistory applied = ledger.loadHistory(VERSION);
        assertEquals(LedgerStates.SUCCEEDED, applied.getState());
        int attempt = applied.getAttempt();

        migration.setRunOn(RunOnChange.ALWAYS);
        // runOn=ALWAYS on an already applied version: the applied branch returns
        // before the replay gate, so it is neither re-executed nor rejected (WI7)
        MigrationResult second = engine.migrate(context(migration));

        assertTrue(second.getRecords().isEmpty(), "the applied branch returns early");
        assertEquals(attempt, ledger.loadHistory(VERSION).getAttempt(),
                "no new attempt is allocated for an already applied version");
        assertEquals(1L, countChangeRows(), "no change row is added by the early return");
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private MigrationContext context(DbMigrationModel... migrations) {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace(QS);
        context.setInstalledBy("run-on-test");
        // the fixture pre-creates the target table to exercise the replay gate
        context.setAllowExisting(true);
        context.setMigrationPaths(new ArrayList<>());
        context.setMigrations(new ArrayList<>(Arrays.asList(migrations)));
        return context;
    }

    private static DbMigrationModel migration(DbMigrationModel migration, DbChangeModel... changes) {
        migration.setVersion(VERSION);
        migration.setDescription("runOn ALWAYS " + VERSION);
        migration.setChangeset(new ArrayList<>(Arrays.asList(changes)));
        return migration;
    }

    private static DbMigrationModel always() {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setRunOn(RunOnChange.ALWAYS);
        return migration;
    }

    private static CreateTableChange createTable(String id, String tableName) {
        CreateTableChange change = new CreateTableChange();
        change.setId(id);
        change.setType("createTable");
        change.setName(tableName);
        ColumnDefinition column = new ColumnDefinition();
        column.setName("id");
        column.setType(StdSqlType.INTEGER);
        change.setColumns(List.of(column));
        return change;
    }

    private static InsertDataChange insert(String id, String tableName) {
        InsertDataChange change = new InsertDataChange();
        change.setId(id);
        change.setType("insertData");
        change.setTableName(tableName);
        InsertColumnModel column = new InsertColumnModel();
        column.setName("id");
        column.setValueNumeric(1);
        change.setColumns(List.of(column));
        return change;
    }

    private static AlterColumnChange alterColumn(String id, String tableName) {
        AlterColumnChange change = new AlterColumnChange();
        change.setId(id);
        change.setType("alterColumn");
        change.setTableName(tableName);
        change.setColumnName("name");
        change.setNewType(StdSqlType.VARCHAR);
        change.setNewSize(50);
        change.setNewNullable(false);
        return change;
    }

    private long countChangeRows() {
        Long count = jdbcTemplate.findLong(SQL.begin()
                .sql("SELECT COUNT(*) FROM nop_db_migration_change WHERE version = ?", VERSION).end(), 0L);
        return count == null ? 0L : count;
    }
}
