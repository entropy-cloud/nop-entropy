/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.annotations.txn.TransactionPropagation;
import io.nop.api.core.exceptions.NopException;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.api.QuerySpaceEnv;
import io.nop.dao.dialect.DialectManager;
import io.nop.dao.txn.ITransactionTemplate;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.DbMigrationErrors;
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

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Command-level scopes (WI5 Phase 2, D5/D9/M4/M9): effective querySpace, lock acquisition and
 * release in independent suspended scopes, and caller-transaction isolation of the seed and of
 * the lock effects.
 */
class TestMigrationCommandScopes extends AbstractMigrationTestCase {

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
        QuerySpaceEnv.leave(null);
        super.tearDown();
    }

    // ------------------------------------------------------------------
    // typed rejections (no silent skip)
    // ------------------------------------------------------------------

    @Test
    void testMissingTransactionTemplateIsTyped() {
        MigrationContext context = context(migration("1.0.0"));
        context.setJdbcTemplate(MigrationTransactionTestSupport.jdbcSeam(jdbcTemplate, null,
                querySpace -> dialect));

        NopException error = assertThrows(NopException.class, () -> engine.migrate(context));

        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_TXN_TEMPLATE_MISSING.getErrorCode(),
                error.getErrorCode());
        assertFalse(tableExists("nop_db_migration_history"), "no ledger write before the rejection");
    }

    @Test
    void testMissingDialectIsTyped() {
        MigrationContext context = context(migration("1.0.0"));
        context.setJdbcTemplate(MigrationTransactionTestSupport.jdbcSeam(jdbcTemplate,
                transactionTemplate, querySpace -> null));

        NopException error = assertThrows(NopException.class, () -> engine.migrate(context));

        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_DIALECT_UNAVAILABLE.getErrorCode(),
                error.getErrorCode());
        assertFalse(tableExists("nop_db_migration_history"));
    }

    @Test
    void testDialectMismatchBetweenContextAndSeamIsTyped() {
        MigrationContext context = context(migration("1.0.0"));
        context.setJdbcTemplate(MigrationTransactionTestSupport.jdbcSeam(jdbcTemplate,
                transactionTemplate,
                querySpace -> DialectManager.instance().getDialect("mysql")));

        NopException error = assertThrows(NopException.class, () -> engine.migrate(context));

        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_DIALECT_MISMATCH.getErrorCode(),
                error.getErrorCode());
        assertFalse(tableExists("nop_db_migration_history"));
    }

    // ------------------------------------------------------------------
    // M4: effective querySpace makes the dynamic remap the identity
    // ------------------------------------------------------------------

    @Test
    void testDynamicQuerySpaceRemapIsIdentityDuringCommand() {
        List<String> observed = new ArrayList<>();
        engine.registerExecutor("querySpaceProbe", (change, context, dialect) ->
                observed.add(QuerySpaceEnv.getQuerySpaceOrDefault()));

        QuerySpaceEnv.enter("shadow");
        try {
            engine.migrate(context(migration("1.0.0", typedChange("c1", "querySpaceProbe"))));
            assertEquals(List.of(QS), observed,
                    "the command must run under the effective querySpace");
            assertEquals("shadow", QuerySpaceEnv.getQuerySpaceOrDefault(),
                    "the caller's querySpace is restored after the command");
        } finally {
            QuerySpaceEnv.leave(null);
        }
        assertEquals(LedgerStates.SUCCEEDED, ledger.loadHistory("1.0.0").getState());
    }

    @Test
    void testChangeThatRemapsQuerySpaceIsTyped() {
        engine.registerExecutor("querySpaceBreaker", (change, context, dialect) ->
                QuerySpaceEnv.enter("shadow"));

        NopException error = assertThrows(NopException.class, () -> engine.migrate(
                context(migration("1.0.0", typedChange("c1", "querySpaceBreaker")))));

        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_QUERY_SPACE_MISMATCH.getErrorCode(),
                error.getErrorCode());
        // the remap is detected before any result row is written to the wrong database
        NopDbMigrationHistory row = ledger.loadHistory("1.0.0");
        assertEquals(LedgerStates.RUNNING, row.getState());
    }

    // ------------------------------------------------------------------
    // D9: lock-acquire scope -> unit -> lock-release scope
    // ------------------------------------------------------------------

    @Test
    void testScopeEventOrder() {
        List<String> events = MigrationTransactionTestSupport.events();
        MigrationTransactionTestSupport.OrderRecordingLock lock =
                new MigrationTransactionTestSupport.OrderRecordingLock(events);
        MigrationEngine orderingEngine = new MigrationEngine() {
            @Override
            protected IMigrationLock newCommandLock(MigrationContext context) {
                return lock;
            }
        };
        MigrationTransactionTestSupport.RecordingTransactionTemplate recorder =
                new MigrationTransactionTestSupport.RecordingTransactionTemplate(transactionTemplate, events);
        MigrationContext context = context(migration("1.0.0",
                sql("c1", "INSERT INTO probe_missing (id) VALUES (1)")));
        context.setJdbcTemplate(MigrationTransactionTestSupport.jdbcSeam(jdbcTemplate, recorder,
                querySpace -> MigrationTransactionTestSupport.withDdlTransactionSupport(dialect, true)));

        assertThrows(NopException.class, () -> orderingEngine.migrate(context));

        assertEquals("scope-begin#1", events.get(0));
        assertBefore(events, "scope-begin#1", "lock-acquire:" + QS);
        assertBefore(events, "lock-acquire:" + QS, "scope-end#1");
        assertBefore(events, "scope-end#1", "scope-begin#2");
        // the pre-unit scope ends before the unit transaction starts
        assertBefore(events, "scope-end#3", "txn-begin#1:REQUIRES_NEW");
        // the apply unit fails, then the FAILED record unit opens its own transaction
        assertBefore(events, "txn-fail#1:REQUIRES_NEW", "txn-begin#2:REQUIRES_NEW");
        assertBefore(events, "txn-end#2:REQUIRES_NEW", "lock-release:" + QS);
        assertEquals("scope-end#6", events.get(events.size() - 1),
                "lock release happens in the last suspended scope (the residual scan is an extra pre-unit scope)");
    }

    // ------------------------------------------------------------------
    // B1: seed and lock effects are outside the caller transaction
    // ------------------------------------------------------------------

    @Test
    void testSeedAndLockEffectsVisibleFromSecondConnectionAndSurviveCallerRollback() {
        executeSql("CREATE TABLE caller_marker (id INT)");
        int[] historyRows = {-1};
        int[] lockRows = {-1};
        engine.registerExecutor("secondConnProbe", (change, context, dialect) -> {
            try (Connection connection = dataSource.getConnection();
                 Statement statement = connection.createStatement()) {
                historyRows[0] = scalar(statement,
                        "SELECT COUNT(*) FROM nop_db_migration_history WHERE version = '1.0.0'");
                lockRows[0] = scalar(statement,
                        "SELECT COUNT(*) FROM nop_db_migration_lock_lease "
                                + "WHERE lock_name = 'db-migration/default'");
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        });

        NopException[] migrationFailure = {null};
        assertThrows(NopException.class, () ->
                transactionTemplate.runInTransaction(QS, TransactionPropagation.REQUIRED, txn -> {
                    jdbcTemplate.executeUpdate(SQL.begin()
                            .append("INSERT INTO caller_marker (id) VALUES (1)").end());
                    try {
                        engine.migrate(context(migration("1.0.0",
                                typedChange("c1", "secondConnProbe"))));
                    } catch (NopException e) {
                        migrationFailure[0] = e;
                    }
                    throw new NopException(DbMigrationErrors.ERR_DB_MIGRATION_EXECUTION_FAILED);
                }));

        assertEquals(1, historyRows[0],
                "the seed row is committed outside the caller transaction (visible to a second connection), "
                        + "migration failure: " + migrationFailure[0]);
        assertEquals(1, lockRows[0],
                "the guard-table lock row is committed outside the caller transaction");
        assertEquals(1, queryInt("SELECT COUNT(*) FROM nop_db_migration_history WHERE version = '1.0.0'"),
                "the caller rollback must not undo the migration ledger");
        assertTrue(tableExists("nop_db_migration_lock_lease"));
        assertEquals(0, countRows("caller_marker"), "the caller rollback removes only its own marker");
        assertEquals(LedgerStates.SUCCEEDED, ledger.loadHistory("1.0.0").getState());
    }

    @Test
    void testCallerTransactionCompletesWithPoolSizeTwo() {
        dataSource.setMaximumPoolSize(2);
        executeSql("CREATE TABLE pool_probe (id INT)");
        executeSql("CREATE TABLE caller_marker (id INT)");

        assertThrows(NopException.class, () ->
                transactionTemplate.runInTransaction(QS, TransactionPropagation.REQUIRED, txn -> {
                    jdbcTemplate.executeUpdate(SQL.begin()
                            .append("INSERT INTO caller_marker (id) VALUES (1)").end());
                    engine.migrate(context(migration("1.0.0", insert("c1", "pool_probe", 1))));
                    throw new NopException(DbMigrationErrors.ERR_DB_MIGRATION_EXECUTION_FAILED);
                }));

        assertEquals(1, countRows("pool_probe"), "the migration must complete with pool=2");
        assertEquals(0, countRows("caller_marker"));
        assertEquals(LedgerStates.SUCCEEDED, ledger.loadHistory("1.0.0").getState());
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private MigrationContext context(DbMigrationModel... migrations) {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace(QS);
        context.setInstalledBy("test-user");
        // the fixture pre-creates the probe table to observe the connection budget
        context.setAllowExisting(true);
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

    private int queryInt(String sql) {
        Integer value = jdbcTemplate.executeQuery(SQL.begin().append(sql).end(), dataSet -> {
            for (io.nop.dataset.IDataRow row : dataSet) {
                return row.getInt(0);
            }
            return null;
        });
        return value == null ? 0 : value;
    }

    private static int scalar(Statement statement, String sql) throws SQLException {
        try (ResultSet resultSet = statement.executeQuery(sql)) {
            return resultSet.next() ? resultSet.getInt(1) : 0;
        }
    }

    private static void assertBefore(List<String> events, String first, String second) {
        int firstIndex = events.indexOf(first);
        int secondIndex = events.indexOf(second);
        assertTrue(firstIndex >= 0, "missing event: " + first + " in " + events);
        assertTrue(secondIndex >= 0, "missing event: " + second + " in " + events);
        assertTrue(firstIndex < secondIndex,
                first + " must precede " + second + " in " + events);
    }
}
