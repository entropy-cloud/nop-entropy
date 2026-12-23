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
import io.nop.db.migration.DbMigrationErrors;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.api.GuardKind;
import io.nop.db.migration.api.ReplayClass;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.AlterColumnChange;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.DropColumnChange;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Forward guard wiring (D8/F3): SATISFIED records ALREADY_SATISFIED and executes no business
 * statement, CONFLICT fails typed on both the transactional and the non-transactional path,
 * UNKNOWN continues on the forward path, and a guardKind=NONE change is never evaluated.
 */
class TestGuardWiring extends AbstractMigrationTestCase {

    private static final String QS = "default";

    /** The statement executor's SQL names: the only business statements of a migration. */
    private static final Set<String> BUSINESS_STATEMENT_NAMES =
            Set.of("migration-ddl", "migration-dml", "migration-sql");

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
    // SATISFIED: ALREADY_SATISFIED, zero business statements
    // ------------------------------------------------------------------

    @Test
    void testSatisfiedChangeIsAlreadySatisfiedWithZeroBusinessDdl() {
        executeSql("CREATE TABLE t_done (id VARCHAR(36))");
        List<SQL> executed = new ArrayList<>();
        List<String> events = new ArrayList<>();
        IJdbcTemplate recording = recordingTemplate(executed, events);

        engine.migrate(context(recording, migration("1.0.0",
                createTable("g1", "t_done", StdSqlType.VARCHAR))));

        NopDbMigrationHistory history = history("1.0.0");
        assertEquals(LedgerStates.SUCCEEDED, history.getState(),
                "the migration itself succeeded: the effect already existed");
        List<NopDbMigrationChange> changes = changes("1.0.0", history.getAttempt());
        assertEquals(1, changes.size());
        assertEquals(LedgerStates.ALREADY_SATISFIED, changes.get(0).getState());
        assertTrue(executed.isEmpty(),
                "a satisfied change executes no business statement: " + texts(executed));
    }

    // ------------------------------------------------------------------
    // CONFLICT: non-transactional path
    // ------------------------------------------------------------------

    @Test
    void testConflictOnNonTransactionalPathWritesChangeFailedAndHistoryFailed() {
        executeSql("CREATE TABLE t_conflict (id INT)");
        List<SQL> executed = new ArrayList<>();

        NopException error = assertThrows(NopException.class, () -> engine.migrate(
                context(recordingTemplate(executed, new ArrayList<>()), migration("1.0.0",
                        createTable("c1", "t_conflict", StdSqlType.VARCHAR)))));

        assertGuardConflict(error, "c1");
        NopDbMigrationHistory history = history("1.0.0");
        assertEquals(LedgerStates.FAILED, history.getState(), "no successful prefix means FAILED");
        List<NopDbMigrationChange> changes = changes("1.0.0", history.getAttempt());
        assertEquals(1, changes.size());
        assertEquals(LedgerStates.FAILED, changes.get(0).getState(),
                "the non-transactional path marks the intent row FAILED in place");
        assertEquals(StdSqlType.INTEGER, columnType("t_conflict", "id"),
                "the conflicting change executed no DDL");
        assertTrue(executed.isEmpty(), String.valueOf(texts(executed)));
    }

    @Test
    void testConflictAfterSuccessfulPrefixIsDirty() {
        executeSql("CREATE TABLE t_conflict (id INT)");
        List<SQL> executed = new ArrayList<>();

        NopException error = assertThrows(NopException.class, () -> engine.migrate(
                context(recordingTemplate(executed, new ArrayList<>()), migration("1.0.0",
                        createTable("p1", "t_prefix", StdSqlType.VARCHAR),
                        createTable("c1", "t_conflict", StdSqlType.VARCHAR)))));

        assertGuardConflict(error, "c1");
        NopDbMigrationHistory history = history("1.0.0");
        assertEquals(LedgerStates.DIRTY, history.getState(), "a successful prefix means DIRTY");
        List<NopDbMigrationChange> changes = changes("1.0.0", history.getAttempt());
        assertEquals(2, changes.size());
        assertEquals(LedgerStates.SUCCEEDED, changes.get(0).getState());
        assertEquals(LedgerStates.FAILED, changes.get(1).getState());
        assertTrue(tableExists("t_prefix"));
        assertEquals(StdSqlType.INTEGER, columnType("t_conflict", "id"),
                "the conflicting change executed no DDL");
        assertEquals(1, executed.size(), "only the successful prefix executed: " + texts(executed));
    }

    // ------------------------------------------------------------------
    // CONFLICT: transactional path (unit rolls back, a new unit records)
    // ------------------------------------------------------------------

    @Test
    void testConflictOnTransactionalPathRollsBackAndIsRecordedByANewUnit() {
        executeSql("CREATE TABLE t_txn_conflict (id INT)");
        List<SQL> executed = new ArrayList<>();
        MigrationContext context = transactionalContext(recordingTemplate(executed, new ArrayList<>()),
                migration("1.0.0", createTable("c1", "t_txn_conflict", StdSqlType.VARCHAR)));

        NopException error = assertThrows(NopException.class, () -> engine.migrate(context));

        assertGuardConflict(error, "c1");
        NopDbMigrationHistory history = history("1.0.0");
        assertEquals(LedgerStates.FAILED, history.getState(),
                "the rolled-back unit is followed by a new unit that records FAILED");
        List<NopDbMigrationChange> changes = changes("1.0.0", history.getAttempt());
        assertEquals(1, changes.size(), "the intent row of the rolled-back unit is gone");
        assertEquals("c1", changes.get(0).getChangeId());
        assertEquals(LedgerStates.FAILED, changes.get(0).getState());
        assertEquals(1, countChangeRows("1.0.0"),
                "exactly one change row: the rolled-back intent plus the recorded failure, not two");
        assertEquals(StdSqlType.INTEGER, columnType("t_txn_conflict", "id"),
                "the conflicting change executed no DDL");
        assertTrue(executed.isEmpty(), String.valueOf(texts(executed)));
    }

    // ------------------------------------------------------------------
    // UNKNOWN: forward execution continues
    // ------------------------------------------------------------------

    @Test
    void testUnknownGuardContinuesTheForwardExecution() {
        executeSql("CREATE TABLE t_unknown (id INT, c1 INT)");
        IJdbcTemplate unsupportedColumnCheck = (IJdbcTemplate) Proxy.newProxyInstance(
                IJdbcTemplate.class.getClassLoader(), new Class<?>[]{IJdbcTemplate.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("existsColumn")) {
                        throw new UnsupportedOperationException("not supported by this dialect");
                    }
                    return invoke(method, args);
                });

        engine.migrate(context(unsupportedColumnCheck, migration("1.0.0",
                dropColumn("u1", "t_unknown", "c1"))));

        NopDbMigrationHistory history = history("1.0.0");
        assertEquals(LedgerStates.SUCCEEDED, history.getState(),
                "UNKNOWN continues on the forward first execution");
        List<NopDbMigrationChange> changes = changes("1.0.0", history.getAttempt());
        assertEquals(LedgerStates.SUCCEEDED, changes.get(0).getState(),
                "UNKNOWN is not recorded as ALREADY_SATISFIED");
        assertFalse(columnNames("t_unknown").contains("c1"), "the statement did execute");
    }

    // ------------------------------------------------------------------
    // guardKind=NONE: never evaluated, never assumed satisfied
    // ------------------------------------------------------------------

    @Test
    void testAlterColumnHasNoGuardAndRunsAsTransactionalOnly() {
        executeSql("CREATE TABLE t_alter (c VARCHAR(10))");
        AlterColumnChange change = new AlterColumnChange();
        change.setId("a1");
        change.setType("alterColumn");
        change.setTableName("t_alter");
        change.setColumnName("c");
        change.setNewType(StdSqlType.VARCHAR);
        change.setNewSize(50);

        engine.migrate(context(jdbcTemplate, migration("1.0.0", change)));

        NopDbMigrationHistory history = history("1.0.0");
        assertEquals(LedgerStates.SUCCEEDED, history.getState());
        List<NopDbMigrationChange> changes = changes("1.0.0", history.getAttempt());
        assertEquals(LedgerStates.SUCCEEDED, changes.get(0).getState(),
                "a guardless change is executed, not skipped as 'satisfied'");
        assertEquals(GuardKind.NONE, engine.getHandlerRegistry().get("alterColumn")
                .getDeclarations().getGuardKind());
        assertEquals(ReplayClass.TRANSACTIONAL_ONLY, engine.getHandlerRegistry().get("alterColumn")
                .getDeclarations().getReplayClass());
    }

    // ------------------------------------------------------------------
    // wiring: intent -> guard -> execution -> result
    // ------------------------------------------------------------------

    @Test
    void testEventOrderIsIntentGuardExecutionResult() {
        List<String> events = new ArrayList<>();
        IJdbcTemplate recording = recordingTemplate(new ArrayList<>(), events);
        MigrationEngine recordingEngine = engineWithStore(new RecordingLedgerStore(recording, QS, events));

        recordingEngine.migrate(context(recording, migration("1.0.0",
                createTable("c1", "t_order", StdSqlType.VARCHAR))));

        assertEquals(List.of(
                        "change-intent:c1",
                        "guard:existsTable",
                        "execute:migration-ddl",
                        "change-result:c1:SUCCEEDED"),
                changeWindow(events, "c1"),
                "the guard runs after the intent row and before the statements");
    }

    @Test
    void testEventOrderSkipsExecutionWhenSatisfied() {
        executeSql("CREATE TABLE t_order_done (id VARCHAR(36))");
        List<String> events = new ArrayList<>();
        IJdbcTemplate recording = recordingTemplate(new ArrayList<>(), events);
        MigrationEngine recordingEngine = engineWithStore(new RecordingLedgerStore(recording, QS, events));

        recordingEngine.migrate(context(recording, migration("1.0.0",
                createTable("c1", "t_order_done", StdSqlType.VARCHAR))));

        assertEquals(List.of(
                        "change-intent:c1",
                        "guard:existsTable",
                        "guard:getTableMeta",
                        "change-result:c1:ALREADY_SATISFIED"),
                changeWindow(events, "c1"),
                "only metadata probes run between the intent row and the result");
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    /**
     * The events of one change, from its intent row to its result row. Ledger and lock
     * activity outside that window (bootstrap, lock lease) is not part of the wiring proof.
     */
    private static List<String> changeWindow(List<String> events, String changeId) {
        int start = events.indexOf("change-intent:" + changeId);
        assertTrue(start >= 0, "no intent row for " + changeId + ": " + events);
        for (int i = start; i < events.size(); i++) {
            if (events.get(i).startsWith("change-result:" + changeId + ":")) {
                return new ArrayList<>(events.subList(start, i + 1));
            }
        }
        throw new AssertionError("no result row for " + changeId + ": " + events);
    }

    private void assertGuardConflict(NopException error, String changeId) {
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_GUARD_CONFLICT.getErrorCode(),
                error.getErrorCode());
        assertEquals(changeId, error.getParam(DbMigrationErrors.ARG_CHANGE_ID));
        assertTrue(error.getParam(DbMigrationErrors.ARG_EXPECTED) != null,
                "the conflict reports what was expected");
        assertTrue(error.getParam(DbMigrationErrors.ARG_ACTUAL) != null,
                "the conflict reports what was found");
    }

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
        return context(jdbcTemplate, migrations);
    }

    private MigrationContext context(IJdbcTemplate template, DbMigrationModel... migrations) {
        MigrationContext context = new MigrationContext();
        // this test deliberately uses the <sql> escape hatch / legacy SQL
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        context.setJdbcTemplate(template);
        context.setDialect(dialect);
        context.setQuerySpace(QS);
        context.setInstalledBy("test-user");
        // the fixture pre-creates the target table to exercise the guard
        context.setAllowExisting(true);
        context.setMigrationPaths(new ArrayList<>());
        context.setMigrations(new ArrayList<>(Arrays.asList(migrations)));
        return context;
    }

    /**
     * The forced {@code supportDdlTransaction=true} path: H2 with an explicit capability override and
     * the real transaction template, as in the two-path matrix of WI5.
     */
    private MigrationContext transactionalContext(IJdbcTemplate template, DbMigrationModel migration) {
        MigrationContext context = context(MigrationTransactionTestSupport.jdbcSeam(template,
                transactionTemplate, querySpace -> MigrationTransactionTestSupport
                        .withDdlTransactionSupport(dialect, true)), migration);
        return context;
    }

    private static DbMigrationModel migration(String version, DbChangeModel... changes) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("guard wiring " + version);
        migration.setChangeset(new ArrayList<>(Arrays.asList(changes)));
        return migration;
    }

    private static CreateTableChange createTable(String id, String tableName, StdSqlType type) {
        CreateTableChange change = new CreateTableChange();
        change.setId(id);
        change.setType("createTable");
        change.setName(tableName);
        ColumnDefinition column = new ColumnDefinition();
        column.setName("id");
        column.setType(type);
        change.setColumns(List.of(column));
        return change;
    }

    private static DropColumnChange dropColumn(String id, String tableName, String columnName) {
        DropColumnChange change = new DropColumnChange();
        change.setId(id);
        change.setType("dropColumn");
        change.setTableName(tableName);
        change.setColumnName(columnName);
        return change;
    }

    private NopDbMigrationHistory history(String version) {
        return ledger.loadHistory(version);
    }

    private List<NopDbMigrationChange> changes(String version, int attempt) {
        return ledger.loadChanges(version, attempt);
    }

    private long countChangeRows(String version) {
        Long count = jdbcTemplate.findLong(SQL.begin()
                .sql("SELECT COUNT(*) FROM nop_db_migration_change WHERE version = ?", version)
                .end(), 0L);
        return count == null ? 0 : count;
    }

    private StdSqlType columnType(String tableName, String columnName) {
        for (io.nop.dataset.IDataFieldMeta field : jdbcTemplate.getTableMeta(QS, tableName).getFieldMetas()) {
            if (field.getFieldName().equalsIgnoreCase(columnName)) {
                return field.getStdSqlType();
            }
        }
        return null;
    }

    private List<String> columnNames(String tableName) {
        List<String> names = new ArrayList<>();
        for (io.nop.dataset.IDataFieldMeta field : jdbcTemplate.getTableMeta(QS, tableName).getFieldMetas()) {
            names.add(field.getFieldName().toLowerCase());
        }
        return names;
    }

    private static List<String> texts(List<SQL> statements) {
        List<String> texts = new ArrayList<>();
        for (SQL sql : statements) {
            texts.add(sql.getText());
        }
        return texts;
    }

    private Object invoke(java.lang.reflect.Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(jdbcTemplate, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    /**
     * Records the guard probes ({@code exists*} / {@code getTableMeta}) and the business
     * statements (the statement executor's {@code migration-*} SQL names); ledger SQL is not
     * a business statement.
     */
    private IJdbcTemplate recordingTemplate(List<SQL> executed, List<String> events) {
        return (IJdbcTemplate) Proxy.newProxyInstance(IJdbcTemplate.class.getClassLoader(),
                new Class<?>[]{IJdbcTemplate.class}, (proxy, method, args) -> {
                    String name = method.getName();
                    if (name.startsWith("exists") || name.equals("getTableMeta")) {
                        events.add("guard:" + name);
                    }
                    if (name.equals("executeUpdate") && args != null && args.length == 1
                            && args[0] instanceof SQL) {
                        SQL sql = (SQL) args[0];
                        if (sql.getName() != null && BUSINESS_STATEMENT_NAMES.contains(sql.getName())) {
                            executed.add(sql);
                            events.add("execute:" + sql.getName());
                        }
                    }
                    return invoke(method, args);
                });
    }

    private static final class RecordingLedgerStore extends MigrationLedgerStore {
        private final List<String> events;

        RecordingLedgerStore(IJdbcTemplate jdbcTemplate, String querySpace, List<String> events) {
            super(jdbcTemplate, querySpace);
            this.events = events;
        }

        @Override
        public void insertChange(NopDbMigrationChange row) {
            events.add("change-intent:" + row.getChangeId());
            super.insertChange(row);
        }

        @Override
        public void finishChange(NopDbMigrationChange row, String newState, Long executionTime,
                                 String errorCode, String errorMessage) {
            super.finishChange(row, newState, executionTime, errorCode, errorMessage);
            events.add("change-result:" + row.getChangeId() + ":" + newState);
        }
    }
}
