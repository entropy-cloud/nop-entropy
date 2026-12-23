package io.nop.db.migration.precondition;

import com.zaxxer.hikari.HikariDataSource;
import io.nop.api.core.exceptions.NopException;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.lang.eval.IEvalAction;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.dialect.DialectManager;
import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dao.jdbc.impl.JdbcFactory;
import io.nop.dao.txn.ITransactionTemplate;
import io.nop.db.migration.DbMigrationErrors;
import io.nop.db.migration.PreconditionExpect;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.model.ColumnExistsPrecondition;
import io.nop.db.migration.model.CustomConditionPrecondition;
import io.nop.db.migration.model.ForeignKeyExistsPrecondition;
import io.nop.db.migration.model.IndexExistsPrecondition;
import io.nop.db.migration.model.TableExistsPrecondition;
import io.nop.db.migration.model.TableIsEmptyPrecondition;
import io.nop.xlang.api.XLang;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class TestPreconditionCheckers {

    private static HikariDataSource dataSource;
    private static Connection connection;
    private static IJdbcTemplate jdbcTemplate;
    private static IDialect dialect;
    private static ITransactionTemplate txnTemplate;
    private MigrationContext context;

    @BeforeAll
    public static void init() throws SQLException {
        CoreInitialization.initialize();

        dataSource = new HikariDataSource();
        dataSource.setJdbcUrl("jdbc:h2:mem:test_precondition;DB_CLOSE_DELAY=-1");
        dataSource.setUsername("sa");
        dataSource.setPassword("");

        dialect = DialectManager.instance().getDialect("h2");
        JdbcFactory factory = new JdbcFactory();
        txnTemplate = factory.newTransactionTemplate(dataSource, "h2");
        jdbcTemplate = factory.newJdbcTemplate(txnTemplate);

        connection = dataSource.getConnection();
    }

    @AfterAll
    public static void destroy() throws Exception {
        if (connection != null) {
            connection.close();
        }
        if (dataSource != null) {
            dataSource.close();
        }
        CoreInitialization.destroy();
    }

    @BeforeEach
    public void setUp() {
        context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace("default");
    }

    @AfterEach
    public void tearDown() {
        jdbcTemplate.executeUpdate(SQL.begin().append("DROP TABLE IF EXISTS test_table").end());
        jdbcTemplate.executeUpdate(SQL.begin().append("DROP TABLE IF EXISTS other_table").end());
    }

    private static PreconditionEvaluationContext eval(MigrationContext migrationContext) {
        return PreconditionEvaluationContext.of(migrationContext);
    }

    private static IEvalAction xpl(String expression) {
        return XLang.newCompileTool().allowUnregisteredScopeVar(true)
                .compileFullExpr(null, expression);
    }

    @Test
    public void testTableExistsMatchesQuotedLowerCaseStoredName() {
        // The platform existsTable probe normalizes unquoted names with the
        // dialect's table-name case (H2: upper). A quoted identifier keeps its
        // lowercase form in the metadata, so it must be declared quoted - the
        // checker no longer owns a case-insensitive INFORMATION_SCHEMA query.
        jdbcTemplate.executeUpdate(SQL.begin().append("CREATE TABLE \"lowercase_t\" (id INT PRIMARY KEY)").end());
        try {
            TableExistsPrecondition prep = new TableExistsPrecondition();
            prep.setTableName("\"lowercase_t\"");
            prep.setExpect(PreconditionExpect.EXISTS);
            assertTrue(new TableExistsChecker().check(prep, eval(context)).isSatisfied(),
                "a quoted lowercase name is matched through the platform probe");
        } finally {
            jdbcTemplate.executeUpdate(SQL.begin().append("DROP TABLE \"lowercase_t\"").end());
        }
    }

    @Test
    public void testTableExistsChecker_Exists() {
        jdbcTemplate.executeUpdate(SQL.begin().append("CREATE TABLE test_table (id VARCHAR(36) PRIMARY KEY)").end());

        TableExistsChecker checker = new TableExistsChecker();

        TableExistsPrecondition precondition = new TableExistsPrecondition();
        precondition.setTableName("test_table");
        precondition.setExpect(PreconditionExpect.EXISTS);

        assertTrue(checker.check(precondition, eval(context)).isSatisfied());
    }

    @Test
    public void testTableExistsChecker_NotExists() {
        TableExistsChecker checker = new TableExistsChecker();

        TableExistsPrecondition precondition = new TableExistsPrecondition();
        precondition.setTableName("nonexistent_table");
        precondition.setExpect(PreconditionExpect.EXISTS);

        assertFalse(checker.check(precondition, eval(context)).isSatisfied());
    }

    @Test
    public void testTableExistsChecker_ExpectNotExists() {
        jdbcTemplate.executeUpdate(SQL.begin().append("CREATE TABLE test_table (id VARCHAR(36) PRIMARY KEY)").end());

        TableExistsChecker checker = new TableExistsChecker();

        TableExistsPrecondition precondition = new TableExistsPrecondition();
        precondition.setTableName("test_table");
        precondition.setExpect(PreconditionExpect.NOT_EXISTS);

        assertFalse(checker.check(precondition, eval(context)).isSatisfied());
    }

    @Test
    public void testTableExistsCheckerNullExpectMeansExists() {
        jdbcTemplate.executeUpdate(SQL.begin().append("CREATE TABLE test_table (id VARCHAR(36) PRIMARY KEY)").end());

        TableExistsPrecondition precondition = new TableExistsPrecondition();
        precondition.setTableName("test_table");

        assertTrue(new TableExistsChecker().check(precondition, eval(context)).isSatisfied(),
            "null expect is interpreted as EXISTS by the evaluator, the model keeps null");
    }

    @Test
    public void testColumnExistsChecker() {
        jdbcTemplate.executeUpdate(SQL.begin().append("CREATE TABLE test_table (id VARCHAR(36) PRIMARY KEY, name VARCHAR(100))").end());

        ColumnExistsChecker checker = new ColumnExistsChecker();

        ColumnExistsPrecondition preconditionExists = new ColumnExistsPrecondition();
        preconditionExists.setTableName("test_table");
        preconditionExists.setColumnName("name");
        preconditionExists.setExpect(PreconditionExpect.EXISTS);

        assertTrue(checker.check(preconditionExists, eval(context)).isSatisfied());

        ColumnExistsPrecondition preconditionNotExists = new ColumnExistsPrecondition();
        preconditionNotExists.setTableName("test_table");
        preconditionNotExists.setColumnName("nonexistent_column");
        preconditionNotExists.setExpect(PreconditionExpect.EXISTS);

        assertFalse(checker.check(preconditionNotExists, eval(context)).isSatisfied());

        // NOT_EXISTS is the negation of the same probe (an existing column is not "not exists")
        preconditionExists.setExpect(PreconditionExpect.NOT_EXISTS);
        assertFalse(checker.check(preconditionExists, eval(context)).isSatisfied());
        preconditionNotExists.setExpect(PreconditionExpect.NOT_EXISTS);
        assertTrue(checker.check(preconditionNotExists, eval(context)).isSatisfied());
    }

    @Test
    public void testIndexExistsCheckerWithoutTableNameFailsTyped() {
        IndexExistsChecker checker = new IndexExistsChecker();

        IndexExistsPrecondition precondition = new IndexExistsPrecondition();
        precondition.setIndexName("idx_name");
        precondition.setExpect(PreconditionExpect.EXISTS);

        NopException e = assertThrows(NopException.class,
            () -> checker.check(precondition, eval(context)));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_INDEX_TABLE_REQUIRED.getErrorCode(), e.getErrorCode());
    }

    @Test
    public void testIndexExistsCheckerUnsupportedDialectFailsTyped() {
        MigrationContext unsupportedContext = new MigrationContext();
        unsupportedContext.setJdbcTemplate(newExistsIndexUnsupportedJdbcTemplate(jdbcTemplate));
        unsupportedContext.setDialect(dialect);
        unsupportedContext.setQuerySpace("default");

        IndexExistsPrecondition precondition = new IndexExistsPrecondition();
        precondition.setTableName("test_table");
        precondition.setIndexName("idx_name");
        precondition.setExpect(PreconditionExpect.EXISTS);

        NopException e = assertThrows(NopException.class,
                () -> new IndexExistsChecker().check(precondition, eval(unsupportedContext)));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_DIALECT_UNSUPPORTED.getErrorCode(), e.getErrorCode());
    }

    @Test
    public void testIndexExistsChecker() {
        jdbcTemplate.executeUpdate(SQL.begin().append("CREATE TABLE test_table (id VARCHAR(36) PRIMARY KEY, name VARCHAR(100))").end());
        jdbcTemplate.executeUpdate(SQL.begin().append("CREATE INDEX idx_name ON test_table(name)").end());

        IndexExistsChecker checker = new IndexExistsChecker();

        IndexExistsPrecondition preconditionExists = new IndexExistsPrecondition();
        preconditionExists.setTableName("test_table");
        preconditionExists.setIndexName("idx_name");
        preconditionExists.setExpect(PreconditionExpect.EXISTS);

        assertTrue(checker.check(preconditionExists, eval(context)).isSatisfied());

        IndexExistsPrecondition preconditionNotExists = new IndexExistsPrecondition();
        preconditionNotExists.setTableName("test_table");
        preconditionNotExists.setIndexName("nonexistent_idx");
        preconditionNotExists.setExpect(PreconditionExpect.EXISTS);

        assertFalse(checker.check(preconditionNotExists, eval(context)).isSatisfied());
    }

    @Test
    public void testIndexExistsCheckerExpectNotExists() {
        jdbcTemplate.executeUpdate(SQL.begin().append("CREATE TABLE test_table (id VARCHAR(36) PRIMARY KEY, name VARCHAR(100))").end());
        jdbcTemplate.executeUpdate(SQL.begin().append("CREATE INDEX idx_name ON test_table(name)").end());

        IndexExistsChecker checker = new IndexExistsChecker();

        IndexExistsPrecondition preconditionExists = new IndexExistsPrecondition();
        preconditionExists.setTableName("test_table");
        preconditionExists.setIndexName("idx_name");
        preconditionExists.setExpect(PreconditionExpect.NOT_EXISTS);
        assertFalse(checker.check(preconditionExists, eval(context)).isSatisfied());

        IndexExistsPrecondition preconditionNotExists = new IndexExistsPrecondition();
        preconditionNotExists.setTableName("test_table");
        preconditionNotExists.setIndexName("nonexistent_idx");
        preconditionNotExists.setExpect(PreconditionExpect.NOT_EXISTS);
        assertTrue(checker.check(preconditionNotExists, eval(context)).isSatisfied());
    }

    @Test
    public void testIndexExistsCheckerUsesJdbcTemplateExistsIndex() {
        // wiring: the checker must delegate to IJdbcTemplate.existsIndex and
        // must not open a raw connection / run its own metadata query
        jdbcTemplate.executeUpdate(SQL.begin().append("CREATE TABLE test_table (id VARCHAR(36) PRIMARY KEY, name VARCHAR(100))").end());
        jdbcTemplate.executeUpdate(SQL.begin().append("CREATE INDEX idx_name ON test_table(name)").end());

        List<String> calls = new ArrayList<>();
        MigrationContext recordingContext = new MigrationContext();
        recordingContext.setJdbcTemplate(newRecordingJdbcTemplate(jdbcTemplate, calls));
        recordingContext.setDialect(dialect);
        recordingContext.setQuerySpace("default");

        IndexExistsPrecondition preconditionExists = new IndexExistsPrecondition();
        preconditionExists.setTableName("test_table");
        preconditionExists.setIndexName("idx_name");
        preconditionExists.setExpect(PreconditionExpect.EXISTS);
        assertTrue(new IndexExistsChecker().check(preconditionExists, eval(recordingContext)).isSatisfied());

        assertTrue(calls.contains("existsIndex"), "the checker must go through IJdbcTemplate.existsIndex: " + calls);
        assertFalse(calls.contains("runWithConnection"),
                "the checker must not use the raw-connection escape hatch: " + calls);
    }

    @Test
    public void testForeignKeyExistsChecker() {
        jdbcTemplate.executeUpdate(SQL.begin().append("CREATE TABLE other_table (id VARCHAR(36) PRIMARY KEY)").end());
        jdbcTemplate.executeUpdate(SQL.begin().append("CREATE TABLE test_table (id VARCHAR(36) PRIMARY KEY, other_id VARCHAR(36), CONSTRAINT fk_other FOREIGN KEY (other_id) REFERENCES other_table(id))").end());

        ForeignKeyExistsChecker checker = new ForeignKeyExistsChecker();

        ForeignKeyExistsPrecondition preconditionExists = new ForeignKeyExistsPrecondition();
        preconditionExists.setConstraintName("fk_other");
        preconditionExists.setTableName("test_table");
        preconditionExists.setExpect(PreconditionExpect.EXISTS);

        assertTrue(checker.check(preconditionExists, eval(context)).isSatisfied());

        ForeignKeyExistsPrecondition preconditionNotExists = new ForeignKeyExistsPrecondition();
        preconditionNotExists.setConstraintName("nonexistent_fk");
        preconditionNotExists.setTableName("test_table");
        preconditionNotExists.setExpect(PreconditionExpect.EXISTS);

        assertFalse(checker.check(preconditionNotExists, eval(context)).isSatisfied());

        // the same probe, negated: no second metadata query
        preconditionExists.setExpect(PreconditionExpect.NOT_EXISTS);
        assertFalse(checker.check(preconditionExists, eval(context)).isSatisfied());
        preconditionNotExists.setExpect(PreconditionExpect.NOT_EXISTS);
        assertTrue(checker.check(preconditionNotExists, eval(context)).isSatisfied());
    }

    // ------------------------------------------------------------------
    // checker contract: a model mismatch is a typed error, never false
    // ------------------------------------------------------------------

    @Test
    public void testCheckerModelMismatchFailsTyped() {
        TableIsEmptyPrecondition wrongModel = new TableIsEmptyPrecondition();
        wrongModel.setId("wrong-model");

        NopException e = assertThrows(NopException.class,
            () -> new TableExistsChecker().check(wrongModel, eval(context)));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID.getErrorCode(),
            e.getErrorCode());
        assertEquals("wrong-model", e.getParam(DbMigrationErrors.ARG_PRECONDITION_ID));
    }

    // ------------------------------------------------------------------
    // customCondition: read-only context, dialect / change bindings, jdbc facade
    // ------------------------------------------------------------------

    private CustomConditionPrecondition customCondition(String id, String expression) {
        CustomConditionPrecondition precondition = new CustomConditionPrecondition();
        precondition.setId(id);
        precondition.setExpression(xpl(expression));
        return precondition;
    }

    @Test
    public void testCustomConditionReadsContextButCannotWriteIt() {
        CustomConditionPrecondition readable = customCondition("ctx-read",
            "context.getQuerySpace() == 'default'");
        assertTrue(new CustomConditionChecker().check(readable, eval(context)).isSatisfied(),
            "the legacy context binding stays readable");

        CustomConditionPrecondition writable = customCondition("ctx-write",
            "context.setQuerySpace('other')");
        RuntimeException e = assertThrows(RuntimeException.class,
            () -> new CustomConditionChecker().check(writable, eval(context)));
        assertTrue(hasCause(e, UnsupportedOperationException.class),
            "context is a read-only getter view in a precondition expression: " + e);
        assertEquals("default", context.getQuerySpace(), "the command context is unchanged");
    }

    @Test
    public void testCustomConditionBindsDialectAndChange() {
        CustomConditionPrecondition dialectCheck = customCondition("dialect-check",
            "dialect.getName() == 'h2'");
        assertTrue(new CustomConditionChecker().check(dialectCheck, eval(context)).isSatisfied());

        CustomConditionPrecondition changeCheck = customCondition("change-check",
            "change.getId() == 'change-check'");
        assertTrue(new CustomConditionChecker().check(changeCheck, eval(context)).isSatisfied(),
            "change is the precondition model being evaluated");
    }

    @Test
    public void testCustomConditionJdbcTemplateIsADefaultDenyFacade() {
        jdbcTemplate.executeUpdate(SQL.begin().append("CREATE TABLE test_table (id INT)").end());

        CustomConditionPrecondition allowed = customCondition("jdbc-allowed",
            "jdbcTemplate.existsTable('default', 'test_table')");
        assertTrue(new CustomConditionChecker().check(allowed, eval(context)).isSatisfied(),
            "the exists* probes stay reachable through the facade");

        CustomConditionPrecondition denied = customCondition("jdbc-denied", "jdbcTemplate.txn()");
        NopException wrapper = assertThrows(NopException.class,
            () -> new CustomConditionChecker().check(denied, eval(context)));
        // XPL wraps an exception thrown by an invoked method; the typed denial is the cause
        NopException e = findNopException(wrapper,
            DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_OPERATION_NOT_ALLOWED.getErrorCode());
        assertNotNull(e, "the default-deny facade must fail typed, not silently: " + wrapper);
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_OPERATION_NOT_ALLOWED.getErrorCode(),
            e.getErrorCode());
        assertEquals("txn", e.getParam(DbMigrationErrors.ARG_ACTION));
    }

    @Test
    public void testCustomConditionEmptyExpressionFailsTyped() {
        CustomConditionPrecondition precondition = new CustomConditionPrecondition();
        precondition.setId("empty-expression");

        NopException e = assertThrows(NopException.class,
            () -> new CustomConditionChecker().check(precondition, eval(context)));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID.getErrorCode(),
            e.getErrorCode());
    }

    @Test
    public void testCustomConditionExpectNegatesTheExpressionResult() {
        CustomConditionPrecondition precondition = customCondition("expect-negated", "false");
        precondition.setExpect(PreconditionExpect.NOT_EXISTS);

        assertTrue(new CustomConditionChecker().check(precondition, eval(context)).isSatisfied(),
            "expect=notExists negates the XPL boolean");
    }

    // ------------------------------------------------------------------
    // read-only jdbc facade: allow / deny per method
    // ------------------------------------------------------------------

    @Test
    public void testReadOnlyJdbcFacadeAllowsOnlyTheQuerySurface() {
        jdbcTemplate.executeUpdate(SQL.begin().append("CREATE TABLE test_table (id INT)").end());
        IJdbcTemplate facade = PreconditionJdbcTemplates.readOnly(jdbcTemplate);
        assertNotNull(facade);

        // allowed: query, exists*, table metadata, dialect lookup
        assertEquals(1L, (long) facade.executeQuery(
            SQL.begin().append("SELECT COUNT(*) FROM test_table").end(),
            dataSet -> dataSet.getMeta().getFieldCount() == 0 ? 0L : 1L));
        assertTrue(facade.existsTable("default", "test_table"));
        assertNotNull(facade.getTableMeta("default", "test_table"));
        assertEquals("h2", facade.getDialectForQuerySpace("default").getName());

        // denied: writes, DDL, transaction control, raw connections
        assertDenied(() -> facade.executeUpdate(SQL.begin().append("INSERT INTO test_table VALUES (1)").end()),
            "executeUpdate");
        assertDenied(() -> facade.txn(), "txn");
        assertDenied(() -> facade.openConnection("default"), "openConnection");
        assertDenied(() -> facade.currentConnection("default"), "currentConnection");
        assertDenied(() -> facade.runWithConnection(
            SQL.begin().append("SELECT 1").end(), Function.identity()), "runWithConnection");
    }

    private static void assertDenied(Runnable action, String expectedMethod) {
        NopException e = assertThrows(NopException.class, action::run);
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_OPERATION_NOT_ALLOWED.getErrorCode(),
            e.getErrorCode());
        assertEquals(expectedMethod, e.getParam(DbMigrationErrors.ARG_ACTION));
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

    private static NopException findNopException(Throwable error, String errorCode) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof NopException
                    && errorCode.equals(((NopException) current).getErrorCode())) {
                return (NopException) current;
            }
            current = current.getCause();
        }
        return null;
    }

    /**
     * Delegating proxy that records the IJdbcTemplate methods the checker calls.
     */
    private static IJdbcTemplate newRecordingJdbcTemplate(IJdbcTemplate delegate, List<String> calls) {
        return (IJdbcTemplate) java.lang.reflect.Proxy.newProxyInstance(
            IJdbcTemplate.class.getClassLoader(),
            new Class<?>[]{IJdbcTemplate.class},
            (proxy, method, args) -> {
                calls.add(method.getName());
                try {
                    return method.invoke(delegate, args);
                } catch (java.lang.reflect.InvocationTargetException ex) {
                    throw ex.getCause();
                }
            });
    }

    /**
     * Delegating proxy whose existsIndex is not implemented, like the base
     * IJdbcTemplate default on a dialect without index metadata support.
     */
    private static IJdbcTemplate newExistsIndexUnsupportedJdbcTemplate(IJdbcTemplate delegate) {
        return (IJdbcTemplate) java.lang.reflect.Proxy.newProxyInstance(
            IJdbcTemplate.class.getClassLoader(),
            new Class<?>[]{IJdbcTemplate.class},
            (proxy, method, args) -> {
                if (method.getName().equals("existsIndex")) {
                    throw new UnsupportedOperationException();
                }
                try {
                    return method.invoke(delegate, args);
                } catch (java.lang.reflect.InvocationTargetException ex) {
                    throw ex.getCause();
                }
            });
    }
}
