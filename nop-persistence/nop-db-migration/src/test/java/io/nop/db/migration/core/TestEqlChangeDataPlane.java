package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.DbMigrationErrors;
import io.nop.db.migration.OrmTestSupport;
import io.nop.db.migration.api.EqlStatement;
import io.nop.db.migration.render.MigrationRenderer;
import io.nop.db.migration.api.MigrationStatement;
import io.nop.db.migration.api.MigrationStatementKind;
import io.nop.db.migration.core.MigrationPlanResult;
import io.nop.db.migration.core.MigrationPreviewStatement;
import io.nop.db.migration.core.MigrationRiskFlag;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.EqlChange;
import io.nop.orm.IOrmTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI18 Phase 1: the {@code eql} change is compiled through the platform EQL
 * compiler at render (plan) time and executed only through {@link IOrmTemplate}.
 * Without an ORM runtime the plan and migrate commands fail with the same typed
 * error at plan time (D4); SELECT / multi-statement / parameter-marker bodies
 * are typed rejections at the shared {@code EqlSupport} seam.
 */
class TestEqlChangeDataPlane extends AbstractMigrationTestCase {

    private static final String BIZ_ORM = "/nop/db-migration/test/orm/biz-customer.orm.xml";
    private static final String ENTITY = "io.nop.db.migration.test.BizCustomer";
    private static final String BIZ_TABLE = "biz_customer";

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
    // positive end to end: INSERT / UPDATE / DELETE / UPSERT on H2
    // ------------------------------------------------------------------

    @Test
    void testInsertUpdateDeleteUpsertEndToEndOnH2() {
        DbMigrationModel migration = migration("1.0.0",
                eql("eql-insert", "insert into " + ENTITY + "(id, name) values(2, 'Bob')"),
                eql("eql-update", "update " + ENTITY + " o set o.name = 'Carol' where o.id = 1"),
                eql("eql-delete", "delete from " + ENTITY + " o where o.id = 2"),
                // H2 form rule: the update arm must cover every insert column
                eql("eql-upsert", "upsert into " + ENTITY + "(id, name) values(2, 'Dave') "
                        + "on conflict(id) do update set id = 2, name = 'Dave'"));

        MigrationResult result = engine.migrate(context(List.of(migration)));
        assertTrue(result.getRecords().get(0).isSuccess(), result.getRecords().toString());

        assertEquals("Carol", singleValue("SELECT NAME FROM " + BIZ_TABLE + " WHERE ID = 1"),
                "the eql UPDATE ran");
        assertEquals(2, countRows(BIZ_TABLE), "the eql DELETE ran, then the upsert re-inserted");
        assertEquals("Dave", singleValue("SELECT NAME FROM " + BIZ_TABLE + " WHERE ID = 2"),
                "the eql INSERT ran and the upsert re-inserted with the update arm");
    }

    @Test
    void testRenderedEqlStatementIsExecutableWithCompiledDialectSql() {
        MigrationRenderer renderer = new MigrationRenderer(engine.getHandlerRegistry(), baseContext(), dialect);
        EqlChange change = eql("eql-render", "update " + ENTITY + " o set o.name = 'Zed' where o.id = 1");

        List<MigrationStatement> statements = renderer.render(change, "1.0.0", 0);
        assertEquals(1, statements.size());
        EqlStatement statement = assertInstanceOf(EqlStatement.class, statements.get(0));
        assertEquals(MigrationStatementKind.EQL, statement.getKind());
        assertEquals(change.getBody(), statement.getSourceEql());
        assertFalse(statement.getSql().contains(ENTITY), "the rendered SQL is dialect SQL, not the EQL source");
        assertFalse(statement.getSql().contains("?"), "literals are compiled into the SQL, no parameter markers");
        assertEquals(List.of(), statement.getParams());
    }

    // ------------------------------------------------------------------
    // binding execution anchor: executor goes through IOrmTemplate only
    // ------------------------------------------------------------------

    @Test
    void testExecutionIsDispatchedThroughTheOrmTemplateBindingApi() {
        AtomicInteger ormUpdates = new AtomicInteger();
        List<SQL> ormSqls = new ArrayList<>();
        IOrmTemplate recording = (IOrmTemplate) Proxy.newProxyInstance(
                IOrmTemplate.class.getClassLoader(),
                new Class<?>[]{IOrmTemplate.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("executeUpdate") && args != null && args.length == 1
                            && args[0] instanceof SQL) {
                        ormUpdates.incrementAndGet();
                        ormSqls.add((SQL) args[0]);
                    }
                    try {
                        return method.invoke(ormTemplate, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });

        DbMigrationModel migration = migration("1.0.1",
                eql("eql-bind", "update " + ENTITY + " o set o.name = 'Bound' where o.id = 1"));

        MigrationContext context = baseContext();
        context.setOrmTemplate(recording);
        context.setMigrations(List.of(migration));
        assertTrue(engine.migrate(context).getRecords().get(0).isSuccess());

        assertEquals(1, ormUpdates.get(),
                "the executor EQL branch dispatched through IOrmTemplate.executeUpdate");
        assertEquals(((EqlChange) migration.getChangeset().get(0)).getBody(), ormSqls.get(0).getText(),
                "the EQL body is carried in the SQL binding object, never concatenated raw SQL");
        assertEquals("Bound", singleValue("SELECT NAME FROM " + BIZ_TABLE + " WHERE ID = 1"));
    }

    @Test
    void testExecutorWithoutOrmTemplateFailsTypedAndExecutesNothing() {
        MigrationContext noOrm = baseContext();
        noOrm.setOrmTemplate(null);
        io.nop.db.migration.executor.MigrationStatementExecutor executor =
                new io.nop.db.migration.executor.MigrationStatementExecutor();

        EqlStatement statement = new EqlStatement("update biz_customer set NAME = 'x'", List.of(),
                "update " + ENTITY + " o set o.name = 'x'");
        NopException error = assertThrows(NopException.class, () -> executor.execute(statement, noOrm));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE.getErrorCode(),
                error.getErrorCode());
        assertEquals("Alice", singleValue("SELECT NAME FROM " + BIZ_TABLE + " WHERE ID = 1"));
    }

    // ------------------------------------------------------------------
    // rejection matrix at plan time (shared EqlSupport seam)
    // ------------------------------------------------------------------

    @Test
    void testSelectMultiStatementAndParameterMarkerAreRejectedAtPlanTime() {
        assertInvalid("eql-select", "select o.id from " + ENTITY + " o");
        assertInvalid("eql-multi", "update " + ENTITY + " o set o.name = 'a'; "
                + "update " + ENTITY + " o set o.name = 'b'");
        assertInvalid("eql-ddl", "create table eql_ddl_t (id int)");
        assertInvalid("eql-tx", "commit");
        assertInvalid("eql-param", "update " + ENTITY + " o set o.name = 'a' where o.id = ?");
    }

    private void assertInvalid(String id, String body) {
        DbMigrationModel migration = migration("1.0.2", eql(id, body));

        // plan --sql: an illegal body is typed - either the command-entry model
        // validation throws, or the render failure is a typed preview problem
        MigrationContext planContext = baseContext();
        planContext.setSqlPreview(true);
        planContext.setMigrations(List.of(migration));
        try {
            MigrationPlanResult plan = engine.plan(planContext);
            assertTrue(plan.hasPreviewProblems(), id + ": the plan must report the render problem");
            assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_INVALID_EQL.getErrorCode(),
                    plan.getPreviewProblems().get(0).getErrorCode(), id);
            assertEquals(id, plan.getPreviewProblems().get(0).getChangeId(), id);
        } catch (NopException planError) {
            assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_INVALID_EQL.getErrorCode(),
                    planError.getErrorCode(), id + ": invalid EQL must be rejected at plan time");
        }

        NopException migrateError = assertThrows(NopException.class,
                () -> engine.migrate(context(List.of(migration))), id);
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_INVALID_EQL.getErrorCode(),
                migrateError.getErrorCode(), id);
        assertEquals(id, migrateError.getParam(DbMigrationErrors.ARG_CHANGE_ID), id);
        assertEquals("Alice", singleValue("SELECT NAME FROM " + BIZ_TABLE + " WHERE ID = 1"),
                id + ": the rejection never writes");
    }

    // ------------------------------------------------------------------
    // D4: no ORM runtime - plan and migrate fail with the same code at plan time
    // ------------------------------------------------------------------

    @Test
    void testNoOrmRuntimeIsRejectedAtPlanTimeOnPlanAndMigrate() {
        DbMigrationModel migration = migration("1.0.3",
                eql("eql-no-orm", "update " + ENTITY + " o set o.name = 'X'"));

        MigrationContext planContext = baseContext();
        planContext.setOrmTemplate(null);
        // rendering is on demand: the plan command renders with --sql (A9); the
        // render failure surfaces as a typed preview problem with the same code
        planContext.setSqlPreview(true);
        planContext.setMigrations(List.of(migration));
        MigrationPlanResult plan = engine.plan(planContext);
        assertTrue(plan.hasPreviewProblems(), "plan --sql must report the ORM unavailability");
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE.getErrorCode(),
                plan.getPreviewProblems().get(0).getErrorCode());
        assertFalse(plan.getEntries().get(0).getChanges().get(0).isPreviewable(),
                "the rejected change renders no preview statements");

        MigrationContext migrateContext = baseContext();
        migrateContext.setOrmTemplate(null);
        migrateContext.setMigrations(List.of(migration));
        NopException migrateError = assertThrows(NopException.class, () -> engine.migrate(migrateContext));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE.getErrorCode(),
                migrateError.getErrorCode());
        assertFalse(tableExists("eql_probe_t"));
        assertEquals("Alice", singleValue("SELECT NAME FROM " + BIZ_TABLE + " WHERE ID = 1"),
                "the plan-time rejection never writes");
    }

    // ------------------------------------------------------------------
    // D4 Phase 6: the EQL not-executable semantics are retired
    // ------------------------------------------------------------------

    @Test
    void testEqlChangeIsPlannedExecutableWithoutNotExecutableFlag() {
        DbMigrationModel migration = migration("1.0.4",
                eql("eql-executable", "update " + ENTITY + " o set o.name = 'Exec' where o.id = 1"));

        MigrationContext planContext = baseContext();
        planContext.setSqlPreview(true);
        planContext.setMigrations(List.of(migration));
        MigrationPlanResult plan = engine.plan(planContext);
        assertFalse(plan.hasPreviewProblems(), plan.getPreviewProblems().toString());

        List<MigrationRiskFlag> flags = plan.getEntries().get(0).getChanges().get(0).getRiskFlags();
        // the retired not-executable risk flag no longer exists: asserting the exact surviving
        // set proves the eql change carries no retired "not executable" semantics and that the
        // risk flags stay explicit, never empty.
        assertEquals(List.of(MigrationRiskFlag.NON_REPLAYABLE), flags,
                "the eql change is planned executable: its risk flags are explicit and non-empty");

        MigrationPreviewStatement statement =
                plan.getEntries().get(0).getChanges().get(0).getStatements().get(0);
        assertEquals(MigrationStatementKind.EQL, statement.getKind());
        assertTrue(statement.isExecutable(),
                "the preview-level executability semantics are flipped: the EQL statement is executable");
        assertNull(statement.getNote(), "the retired not-executable marker note is gone");
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private static EqlChange eql(String id, String body) {
        EqlChange change = new EqlChange();
        change.setId(id);
        change.setType(EqlChange.CHANGE_TYPE);
        change.setBody(body);
        return change;
    }

    private static DbMigrationModel migration(String version, EqlChange... changes) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("eql data plane " + version);
        migration.setChangeset(List.of(changes));
        return migration;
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

    private String singleValue(String sql) {
        return jdbcTemplate.executeQuery(SQL.begin().append(sql).end(), dataSet -> {
            for (io.nop.dataset.IDataRow row : dataSet) {
                return row.getString(0);
            }
            return null;
        });
    }
}
