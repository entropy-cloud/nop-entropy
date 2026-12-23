package io.nop.db.migration.precondition;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.type.StdSqlType;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.DbMigrationErrors;
import io.nop.db.migration.OrmTestSupport;
import io.nop.db.migration.PreconditionExpect;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.core.MigrationEngine;
import io.nop.db.migration.core.MigrationResult;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.EqlCheckPrecondition;
import io.nop.orm.IOrmTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI12 Phase 4: {@code eqlCheck} - one read-only EQL SELECT executed only through the
 * ORM runtime, with plan-time entity/column resolution and a typed rejection when the
 * runtime is absent.
 */
class TestEqlCheckPrecondition extends AbstractMigrationTestCase {

    private static final String BIZ_ORM = "/nop/db-migration/test/orm/biz-customer.orm.xml";
    private static final String BIZ_TABLE = "biz_customer";
    private static final String LEAVES_LOCATION = "/nop/db-migration/preconditions-v2/leaves";

    private OrmTestSupport ormSupport;
    private IOrmTemplate ormTemplate;
    private MigrationEngine engine;

    @BeforeEach
    void setUpOrm() {
        ormSupport = OrmTestSupport.create(jdbcTemplate, BIZ_ORM);
        ormTemplate = ormSupport.getOrmTemplate();
        engine = new MigrationEngine();
        executeSql("CREATE TABLE " + BIZ_TABLE + " (ID BIGINT PRIMARY KEY, NAME VARCHAR(100), "
                + "AMOUNT DECIMAL(18,2), CREATED_AT TIMESTAMP, NOTE VARCHAR(200))");
        executeSql("INSERT INTO " + BIZ_TABLE + " (ID, NAME) VALUES (1, 'Alice')");
    }

    @AfterEach
    void tearDownOrm() {
        if (ormSupport != null) {
            ormSupport.close();
        }
    }

    // ------------------------------------------------------------------
    // ORM-backed execution
    // ------------------------------------------------------------------

    @Test
    void testOrmBackedEqlCheckPositiveNegativeAndExpect() {
        EqlCheckChecker checker = new EqlCheckChecker();

        EqlCheckPrecondition present = eql("eql-present",
                "select o.id from io.nop.db.migration.test.BizCustomer o where o.id = 1");
        assertTrue(checker.check(present, eval(baseContext())).isSatisfied(),
                "at least one row means the condition holds");

        EqlCheckPrecondition absent = eql("eql-absent",
                "select o.id from io.nop.db.migration.test.BizCustomer o where o.id = 2");
        assertFalse(checker.check(absent, eval(baseContext())).isSatisfied(),
                "zero rows means the condition does not hold");

        absent.setExpect(PreconditionExpect.NOT_EXISTS);
        assertTrue(checker.check(absent, eval(baseContext())).isSatisfied(),
                "expect=notExists negates the same existence probe");
    }

    @Test
    void testEqlCheckWithoutOrmFailsTypedAndExecutesNoJdbc() {
        List<String> calls = new ArrayList<>();
        MigrationContext noOrm = baseContext();
        noOrm.setOrmTemplate(null);
        noOrm.setJdbcTemplate(recordingJdbcTemplate(calls));

        EqlCheckPrecondition precondition = eql("eql-no-orm",
                "select o.id from io.nop.db.migration.test.BizCustomer o where o.id = 1");
        NopException e = assertThrows(NopException.class,
                () -> new EqlCheckChecker().check(precondition, eval(noOrm)));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE.getErrorCode(),
                e.getErrorCode());
        assertTrue(calls.isEmpty(), "no raw SQL fallback: " + calls);
    }

    // ------------------------------------------------------------------
    // statement kind validation
    // ------------------------------------------------------------------

    @Test
    void testEqlCheckRejectsDmlDdlMultipleStatementsAndTransactionControl() {
        EqlCheckChecker checker = new EqlCheckChecker();

        assertInvalidEql(checker, "eql-dml", "update io.nop.db.migration.test.BizCustomer o set o.name = 'x'");
        assertInvalidEql(checker, "eql-ddl", "create table eql_ddl_t (id int)");
        assertInvalidEql(checker, "eql-multi",
                "select o.id from io.nop.db.migration.test.BizCustomer o; select o.id from io.nop.db.migration.test.BizCustomer o");
        assertInvalidEql(checker, "eql-tx", "commit");
    }

    private void assertInvalidEql(EqlCheckChecker checker, String id, String body) {
        NopException e = assertThrows(NopException.class,
                () -> checker.check(eql(id, body), eval(baseContext())));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_INVALID_EQL.getErrorCode(), e.getErrorCode(),
                id + ": " + e.getMessage());
    }

    // ------------------------------------------------------------------
    // plan-time entity / column resolution
    // ------------------------------------------------------------------

    @Test
    void testUnresolvableEntityIsRejectedAtPrepareTimeWithZeroExecution() {
        DbMigrationModel migration = createTableMigration("1.0.0", "eql_probe_t");
        migration.setPreconditions(List.of(eql("eql-unknown-entity", "select o.id from NoSuchEntity o")));

        NopException e = assertThrows(NopException.class,
                () -> engine.migrate(context(List.of(migration))));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_INVALID_EQL.getErrorCode(), e.getErrorCode());
        assertFalse(tableExists("eql_probe_t"), "the changeset never executes");
    }

    @Test
    void testUnresolvableColumnIsRejectedAtPrepareTime() {
        DbMigrationModel migration = createTableMigration("1.0.0", "eql_probe_t");
        migration.setPreconditions(List.of(eql("eql-unknown-column",
                "select o.noSuchColumn from io.nop.db.migration.test.BizCustomer o")));

        NopException e = assertThrows(NopException.class,
                () -> engine.migrate(context(List.of(migration))));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_INVALID_EQL.getErrorCode(), e.getErrorCode());
        assertFalse(tableExists("eql_probe_t"));
    }

    @Test
    void testRuntimeParametersAreRejectedAtPrepareTime() {
        DbMigrationModel migration = createTableMigration("1.0.0", "eql_probe_t");
        migration.setPreconditions(List.of(eql("eql-param",
                "select o.id from io.nop.db.migration.test.BizCustomer o where o.id = ?")));

        NopException e = assertThrows(NopException.class,
                () -> engine.migrate(context(List.of(migration))));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_INVALID_EQL.getErrorCode(), e.getErrorCode());
        assertFalse(tableExists("eql_probe_t"));
    }

    // ------------------------------------------------------------------
    // file-driven end to end: every Phase 4 leaf through the registry
    // ------------------------------------------------------------------

    @Test
    void testFileDrivenLeavesEndToEndThenSecondCommandIsNoOp() {
        executeSql("CREATE VIEW phase4_view AS SELECT 1 AS id");
        executeSql("CREATE SEQUENCE phase4_seq START WITH 1");
        executeSql("CREATE TABLE phase4_empty_t (id INT)");
        executeSql("CREATE TABLE phase4_rows_t (id INT)");
        executeSql("INSERT INTO phase4_rows_t (id) VALUES (1)");
        executeSql("INSERT INTO phase4_rows_t (id) VALUES (2)");

        MigrationResult first = engine.migrate(fileContext(LEAVES_LOCATION));
        assertEquals(2, first.getRecords().size(), first.getRecords().toString());
        assertTrue(first.getRecords().get(0).isSuccess(), first.getRecords().get(0).toString());
        assertTrue(first.getRecords().get(1).isSuccess(), first.getRecords().get(1).toString());
        assertTrue(tableExists("phase4_e2e_t"), "the tree held, so V1 executed");
        assertTrue(tableExists("phase4_v2_t"), "changeSetApplied saw V1 applied in the same command");

        MigrationResult second = engine.migrate(fileContext(LEAVES_LOCATION));
        assertTrue(second.getRecords().isEmpty(), "the second command executes nothing");
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private static EqlCheckPrecondition eql(String id, String body) {
        EqlCheckPrecondition precondition = new EqlCheckPrecondition();
        precondition.setId(id);
        precondition.setBody(body);
        return precondition;
    }

    private static PreconditionEvaluationContext eval(MigrationContext context) {
        return PreconditionEvaluationContext.of(context);
    }

    private MigrationContext baseContext() {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace("default");
        context.setOrmTemplate(ormTemplate);
        context.setInstalledBy("test-user");
        context.setMigrationPaths(new ArrayList<>());
        return context;
    }

    private MigrationContext context(List<DbMigrationModel> migrations) {
        MigrationContext context = baseContext();
        context.setMigrations(migrations);
        return context;
    }

    private MigrationContext fileContext(String location) {
        MigrationContext context = baseContext();
        context.setMigrationPaths(List.of(location));
        return context;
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

    private IJdbcTemplate recordingJdbcTemplate(List<String> calls) {
        IJdbcTemplate delegate = jdbcTemplate;
        return (IJdbcTemplate) java.lang.reflect.Proxy.newProxyInstance(
                IJdbcTemplate.class.getClassLoader(),
                new Class<?>[]{IJdbcTemplate.class},
                (proxy, method, args) -> {
                    calls.add(method.getName());
                    try {
                        return method.invoke(delegate, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }
}
