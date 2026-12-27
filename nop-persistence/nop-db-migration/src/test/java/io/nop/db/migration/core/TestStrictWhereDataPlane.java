package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.core.lang.sql.SQL;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.DbMigrationErrors;
import io.nop.db.migration.MigrationParseMode;
import io.nop.db.migration.OrmTestSupport;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.api.DmlStatement;
import io.nop.db.migration.api.MigrationStatement;
import io.nop.db.migration.api.MigrationStatementKind;
import io.nop.db.migration.core.MigrationHistoryManager;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.DeleteDataChange;
import io.nop.db.migration.model.UpdateColumnModel;
import io.nop.db.migration.model.UpdateDataChange;
import io.nop.db.migration.render.MigrationRenderer;
import io.nop.orm.IOrmTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI18 Phase 2: the STRICT {@code <where>} of {@code updateData} / {@code deleteData} is
 * an EQL boolean expression compiled by the platform EQL compiler at render (plan) time
 * (D2). The compiled predicate enters the {@code DmlStatement} as dialect SQL with bound
 * parameters - never concatenated values; unresolvable entities / properties and a
 * missing ORM runtime are typed plan-time rejections (D4); the LEGACY raw SQL predicate
 * behavior is unchanged.
 */
class TestStrictWhereDataPlane extends AbstractMigrationTestCase {

    private static final String BIZ_ORM = "/nop/db-migration/test/orm/biz-customer.orm.xml";
    private static final String BIZ_TABLE = "biz_customer";

    private OrmTestSupport ormSupport;
    private IOrmTemplate ormTemplate;
    private MigrationEngine engine;

    @BeforeEach
    void setUpOrm() {
        ormSupport = OrmTestSupport.create(jdbcTemplate, BIZ_ORM);
        ormTemplate = ormSupport.getOrmTemplate();
        engine = new MigrationEngine();
        new MigrationHistoryManager(jdbcTemplate, "default").ensureHistoryTableExists(dialect);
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
    // positive end to end: predicate hit and miss states on H2
    // ------------------------------------------------------------------

    @Test
    void testStrictUpdatePredicateEndToEndHitAndMiss() {
        assertTrue(engine.migrate(context("1.0.0", List.of(
                updateData("u-hit", "name = 'Alice'", "name", "Carol")))).isSuccess());
        assertEquals("Carol", singleValue("SELECT NAME FROM " + BIZ_TABLE + " WHERE ID = 1"),
                "the strict EQL predicate matched the row");

        assertTrue(engine.migrate(context("1.0.1", List.of(
                updateData("u-miss", "name = 'NoSuchRow'", "name", "Dave")))).isSuccess());
        assertEquals("Carol", singleValue("SELECT NAME FROM " + BIZ_TABLE + " WHERE ID = 1"),
                "a non-matching predicate updates nothing");
    }

    @Test
    void testStrictDeletePredicateEndToEndHitAndMiss() {
        executeSql("INSERT INTO " + BIZ_TABLE + " (ID, NAME) VALUES (2, 'Bob')");
        assertTrue(engine.migrate(context("1.0.0", List.of(
                deleteData("d-hit", "name = 'Bob'")))).isSuccess());
        assertEquals(1, countRows(BIZ_TABLE), "the strict EQL predicate deleted the row");
        assertEquals("Alice", singleValue("SELECT NAME FROM " + BIZ_TABLE + " WHERE ID = 1"));

        assertTrue(engine.migrate(context("1.0.1", List.of(
                deleteData("d-miss", "name = 'NoSuchRow'")))).isSuccess());
        assertEquals(1, countRows(BIZ_TABLE), "a non-matching predicate deletes nothing");
    }

    // ------------------------------------------------------------------
    // binding evidence: compiled predicate params, not concatenated values
    // ------------------------------------------------------------------

    @Test
    void testCompiledPredicateIsBoundNotConcatenated() {
        MigrationRenderer renderer = strictRenderer();
        List<MigrationStatement> statements = renderer.render(
                updateData("u-bind", "name = 'Alice' AND amount > 1.5", "name", "Carol"),
                "1.0.0", 0);
        assertEquals(1, statements.size());
        DmlStatement statement = assertInstanceOf(DmlStatement.class, statements.get(0));
        assertEquals(MigrationStatementKind.DML, statement.getKind());
        assertFalse(statement.isUnsafeLegacyWhere(), "a strict EQL predicate is not a legacy where");
        assertFalse(statement.getSql().contains("'Alice'"),
                "the predicate value is bound, not concatenated into the SQL text");
        assertTrue(statement.getSql().contains("?"), "the predicate carries a parameter marker");
        assertTrue(statement.getSql().contains("'Carol'"),
                "the SET literal rendering is unchanged (D2)");
        assertEquals(2, statement.getParams().size(),
                "the compiled predicate parameters are ordered and non-empty");
        assertEquals("Alice", statement.getParams().get(0),
                "the string literal is the first bound parameter");
    }

    // ------------------------------------------------------------------
    // plan-time typed rejections: unresolvable entity / property
    // ------------------------------------------------------------------

    @Test
    void testUnknownPropertyIsRejectedAtPlanTimeWithZeroWrites() {
        DbMigrationModel migration = migration("1.0.0", List.of(
                updateData("u-bad-prop", "noSuchProp = 'x'", "name", "Carol")));

        NopException migrateError = assertThrows(NopException.class,
                () -> engine.migrate(context("1.0.0", migration.getChangeset())));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_INVALID_EQL.getErrorCode(),
                migrateError.getErrorCode());
        assertEquals("u-bad-prop", migrateError.getParam(DbMigrationErrors.ARG_CHANGE_ID));
        assertEquals("Alice", singleValue("SELECT NAME FROM " + BIZ_TABLE + " WHERE ID = 1"),
                "the plan-time rejection never writes");
    }

    @Test
    void testUnknownEntityIsRejectedAtPlanTimeWithZeroWrites() {
        DbMigrationModel migration = migration("1.0.0", List.of(
                updateData("u-bad-entity", "id = 1", "name", "Carol")));

        UpdateDataChange change = (UpdateDataChange) migration.getChangeset().get(0);
        change.setTableName("no_such_entity_table");

        NopException migrateError = assertThrows(NopException.class,
                () -> engine.migrate(context("1.0.0", migration.getChangeset())));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_INVALID_EQL.getErrorCode(),
                migrateError.getErrorCode());
        assertEquals("u-bad-entity", migrateError.getParam(DbMigrationErrors.ARG_CHANGE_ID));
        assertEquals("Alice", singleValue("SELECT NAME FROM " + BIZ_TABLE + " WHERE ID = 1"),
                "the plan-time rejection never writes");
    }

    // ------------------------------------------------------------------
    // D4: no ORM runtime - plan and migrate fail with the same code at plan time
    // ------------------------------------------------------------------

    @Test
    void testNoOrmRuntimeIsRejectedAtPlanTimeOnPlanAndMigrate() {
        DbMigrationModel migration = migration("1.0.0", List.of(
                updateData("u-no-orm", "name = 'Alice'", "name", "Carol")));

        MigrationContext planContext = context("1.0.0", migration.getChangeset());
        planContext.setOrmTemplate(null);
        planContext.setSqlPreview(true);
        MigrationPlanResult plan = engine.plan(planContext);
        assertTrue(plan.hasPreviewProblems(), "plan --sql must report the ORM unavailability");
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE.getErrorCode(),
                plan.getPreviewProblems().get(0).getErrorCode());

        MigrationContext migrateContext = context("1.0.0", migration.getChangeset());
        migrateContext.setOrmTemplate(null);
        NopException migrateError = assertThrows(NopException.class,
                () -> engine.migrate(migrateContext));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE.getErrorCode(),
                migrateError.getErrorCode());
        assertEquals("Alice", singleValue("SELECT NAME FROM " + BIZ_TABLE + " WHERE ID = 1"),
                "the plan-time rejection never writes");
    }

    // ------------------------------------------------------------------
    // risk flags: the strict data plane is executable, LEGACY marking unchanged
    // ------------------------------------------------------------------

    @Test
    void testRiskFlagsStrictPredicateExecutableLegacyMarked() {
        MigrationContext planContext = context("1.0.0", List.of(
                updateData("u-flag", "name = 'Alice'", "name", "Carol")));
        planContext.setSqlPreview(true);
        MigrationPlanResult plan = engine.plan(planContext);
        List<MigrationRiskFlag> flags = plan.getEntries().get(0).getChanges().get(0).getRiskFlags();
        // the retired not-executable risk flag no longer exists: the surviving flags are the
        // compiled enum, so asserting the exact set pins the strict predicate path's real
        // markings (no retired "not executable" semantics can hide in the set).
        assertEquals(List.of(MigrationRiskFlag.LEGACY_WHERE, MigrationRiskFlag.NON_REPLAYABLE,
                MigrationRiskFlag.BEFORE_IMAGE_REQUIRED), flags,
                "the strict predicate path carries exactly its derived risk flags");

        UpdateDataChange legacyChange = updateData("u-legacy", "id = 1", "name", "Carol");
        legacyChange.setTableName(BIZ_TABLE);
        MigrationContext legacyPlanContext = context("1.0.1", List.of(legacyChange));
        legacyPlanContext.setSqlPreview(true);
        legacyPlanContext.setParseMode(MigrationParseMode.LEGACY);
        legacyPlanContext.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        MigrationPlanResult legacyPlan = engine.plan(legacyPlanContext);
        List<MigrationRiskFlag> legacyFlags = legacyPlan.getEntries().get(0).getChanges().get(0)
                .getRiskFlags();
        assertTrue(legacyFlags.contains(MigrationRiskFlag.LEGACY_WHERE),
                "a LEGACY raw SQL predicate keeps its risk marking");
    }

    // ------------------------------------------------------------------
    // LEGACY raw SQL predicate behavior is unchanged
    // ------------------------------------------------------------------

    @Test
    void testLegacyRawSqlPredicateRendersUnchangedWithEscapeHatch() {
        MigrationRenderer renderer = legacyRenderer();
        List<MigrationStatement> statements = renderer.render(
                updateData("u-legacy-render", "id = 1 OR 1=1", "name", "Carol"), "1.0.0", 0);
        DmlStatement statement = assertInstanceOf(DmlStatement.class, statements.get(0));
        assertTrue(statement.isUnsafeLegacyWhere(), "the LEGACY raw SQL predicate stays unsafe");
        assertTrue(statement.getSql().contains("id = 1 OR 1=1"),
                "the LEGACY predicate is rendered raw, unchanged");
        assertTrue(statement.getSql().contains("'Carol'"),
                "the SET literal rendering is unchanged");

        MigrationContext forbiddenContext = new MigrationContext();
        forbiddenContext.setJdbcTemplate(jdbcTemplate);
        forbiddenContext.setDialect(dialect);
        forbiddenContext.setQuerySpace("default");
        forbiddenContext.setOrmTemplate(ormTemplate);
        forbiddenContext.setParseMode(MigrationParseMode.LEGACY);
        forbiddenContext.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.FORBID);
        MigrationRenderer forbiddenRenderer = new MigrationRenderer(
                engine.getHandlerRegistry(), forbiddenContext, dialect);
        NopException error = assertThrows(NopException.class,
                () -> forbiddenRenderer.render(
                        updateData("u-legacy-forbid", "id = 1", "name", "Carol"), "1.0.0", 0));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_SQL_ESCAPE_HATCH_FORBIDDEN.getErrorCode(),
                error.getErrorCode());
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private static UpdateDataChange updateData(String id, String where, String column, Object value) {
        UpdateDataChange change = new UpdateDataChange();
        change.setId(id);
        change.setType(ChangeTypes.UPDATE_DATA);
        change.setTableName(BIZ_TABLE);
        UpdateColumnModel columnModel = new UpdateColumnModel();
        columnModel.setName(column);
        columnModel.setValue((String) value);
        change.setColumns(List.of(columnModel));
        change.setWhere(where);
        return change;
    }

    private static DeleteDataChange deleteData(String id, String where) {
        DeleteDataChange change = new DeleteDataChange();
        change.setId(id);
        change.setType(ChangeTypes.DELETE_DATA);
        change.setTableName(BIZ_TABLE);
        change.setWhere(where);
        return change;
    }

    private static DbMigrationModel migration(String version, List<DbChangeModel> changes) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("strict where data plane " + version);
        migration.setChangeset(changes);
        return migration;
    }

    private MigrationContext context(String version, List<DbChangeModel> changes) {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace("default");
        context.setOrmTemplate(ormTemplate);
        context.setInstalledBy("test-user");
        context.setMigrationPaths(new ArrayList<>());
        context.setAllowExisting(true);
        context.setMigrations(List.of(migration(version, changes)));
        return context;
    }

    private MigrationRenderer strictRenderer() {
        return rendererFor(MigrationParseMode.STRICT, null);
    }

    private MigrationRenderer legacyRenderer() {
        return rendererFor(MigrationParseMode.LEGACY, SqlEscapeHatchPolicy.ALLOW);
    }

    private MigrationRenderer rendererFor(MigrationParseMode mode, SqlEscapeHatchPolicy policy) {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace("default");
        context.setOrmTemplate(ormTemplate);
        context.setParseMode(mode);
        context.setSqlEscapeHatchPolicy(policy == null ? SqlEscapeHatchPolicy.FORBID : policy);
        return new MigrationRenderer(engine.getHandlerRegistry(), context, dialect);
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
