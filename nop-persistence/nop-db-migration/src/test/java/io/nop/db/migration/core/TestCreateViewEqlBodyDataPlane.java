package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.core.lang.sql.SQL;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.DbMigrationErrors;
import io.nop.db.migration.OrmTestSupport;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.api.DdlKind;
import io.nop.db.migration.api.DdlStatement;
import io.nop.db.migration.core.MigrationEquivalenceDomain;
import io.nop.db.migration.core.MigrationEquivalenceReason;
import io.nop.db.migration.core.MigrationPlanResult;
import io.nop.db.migration.core.RollbackSelection;
import io.nop.db.migration.api.MigrationRenderContext;
import io.nop.db.migration.api.MigrationStatement;
import io.nop.db.migration.model.CreateViewChange;
import io.nop.db.migration.model.DbMigrationModel;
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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI18 Phase 3 (D3): the EQL {@code <body>} of {@code createView} is compiled by the
 * platform EQL compiler (single read-only SELECT, no runtime parameter markers) into
 * dialect SQL and rendered through the existing {@code DdlSqlCreator.createView} shell
 * tag - the same single CREATE VIEW path as the LEGACY {@code <selectSql>}, which keeps
 * its UNSAFE_SQL rendering and escape-hatch gating unchanged.
 *
 * <p>Without an ORM runtime the plan phase fails typed (D4); the compiled statement must
 * be parameter-free (a view definition carries no binding values). A migration whose
 * view body is EQL drives the real (d) {@code ProjectionNeed} equivalence classification
 * - no classifier-level fixture.</p>
 */
class TestCreateViewEqlBodyDataPlane extends AbstractMigrationTestCase {

    private static final String BIZ_ORM = "/nop/db-migration/test/orm/biz-customer.orm.xml";
    private static final String ENTITY = "io.nop.db.migration.test.BizCustomer";
    private static final String BIZ_TABLE = "biz_customer";
    private static final String VIEW = "cv_eql_body";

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
        executeSql("INSERT INTO " + BIZ_TABLE + " (ID, NAME) VALUES (2, 'Bob')");
    }

    @AfterEach
    void tearDownOrm() {
        if (ormSupport != null) {
            ormSupport.close();
        }
    }

    // ------------------------------------------------------------------
    // positive end to end on H2: createView -> query -> rollback -> gone
    // ------------------------------------------------------------------

    @Test
    void testEqlViewBodyEndToEndOnH2WithRollback() {
        DbMigrationModel migration = migration("1.0.0", eqlView(VIEW,
                "select o.id as id, o.name as name from " + ENTITY + " o where o.id = 1"));

        assertTrue(engine.migrate(context(List.of(migration))).isSuccess());
        assertTrue(jdbcTemplate.existsView("default", null, VIEW), "the view is created");
        assertEquals("Alice", singleValue("SELECT NAME FROM " + VIEW),
                "the view content matches the EQL semantics (only id = 1 is projected)");

        // dropView round trip through the public rollback command
        assertTrue(engine.rollback(RollbackSelection.last(), context(List.of(migration))).isSuccess());
        assertFalse(jdbcTemplate.existsView("default", null, VIEW), "the rollback drops the view");
    }

    // ------------------------------------------------------------------
    // wiring proof: one CREATE VIEW path, the DdlSqlCreator shell tag
    // ------------------------------------------------------------------

    @Test
    void testCompiledBodyIsRenderedByTheDdlSqlCreatorShellTag() {
        MigrationRenderer renderer = new MigrationRenderer(engine.getHandlerRegistry(),
                baseContext(), dialect);
        CreateViewChange change = eqlView(VIEW,
                "select o.id as id, o.name as name from " + ENTITY + " o where o.id = 2");

        List<MigrationStatement> statements = renderer.render(change, "1.0.0", 0);
        assertEquals(1, statements.size());
        DdlStatement ddl = assertInstanceOf(DdlStatement.class, statements.get(0));
        assertEquals(DdlKind.CREATE_VIEW, ddl.getDdlKind());
        String rendered = ddl.getSql().toUpperCase();
        assertTrue(rendered.contains("CREATE VIEW"), ddl.getSql());
        assertTrue(rendered.contains(" AS "), "the compiled projection aliases survive: " + ddl.getSql());
        // the body is compiled dialect SQL over physical names, not the EQL source
        assertTrue(rendered.contains(BIZ_TABLE.toUpperCase()), ddl.getSql());
        assertFalse(ddl.getSql().contains(ENTITY), "the rendered SQL is dialect SQL");
        assertFalse(ddl.getSql().contains("?"), "a view body carries no parameter markers");

        // the LEGACY <selectSql> body keeps its raw rendering through the same path
        CreateViewChange legacy = new CreateViewChange();
        legacy.setId("cv-legacy");
        legacy.setType(ChangeTypes.CREATE_VIEW);
        legacy.setName("cv_legacy_raw");
        legacy.setSelectSql("SELECT ID FROM " + BIZ_TABLE + " WHERE NAME = 'raw'");
        List<MigrationStatement> legacyStatements = renderer.render(legacy, "1.0.0", 0);
        assertEquals(1, legacyStatements.size());
        DdlStatement legacyDdl = assertInstanceOf(DdlStatement.class, legacyStatements.get(0));
        assertEquals(DdlKind.CREATE_VIEW, legacyDdl.getDdlKind());
        assertTrue(legacyDdl.getSql().contains("SELECT ID FROM " + BIZ_TABLE
                + " WHERE NAME = 'raw'"), "the legacy SQL text is rendered unchanged");
    }

    @Test
    void testDoubleBodyAndNonSelectBodyAreTypedRejections() {
        MigrationRenderer renderer = new MigrationRenderer(engine.getHandlerRegistry(),
                baseContext(), dialect);

        // the model itself rejects a double body at declaration time
        CreateViewChange both = new CreateViewChange();
        both.setId("cv-both");
        both.setType(ChangeTypes.CREATE_VIEW);
        both.setName("cv_both");
        both.setSelectSql("SELECT ID FROM " + BIZ_TABLE);
        NopException conflict = assertThrows(NopException.class,
                () -> both.setBody("select o.id from " + ENTITY + " o"));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_VIEW_BODY_CONFLICT.getErrorCode(),
                conflict.getErrorCode());

        // validate rejects a DML body at the shared EqlSupport seam before compilation
        CreateViewChange dml = eqlView("cv_dml", "update " + ENTITY + " o set o.name = 'x'");
        NopException invalid = assertThrows(NopException.class,
                () -> renderer.render(dml, "1.0.0", 0));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_INVALID_EQL.getErrorCode(),
                invalid.getErrorCode());
    }

    @Test
    void testParameterMarkerBodyIsRejectedAtPlanTime() {
        // a view definition carries no binding values: the '?' marker is rejected at
        // the shared EqlSupport seam before any compilation
        MigrationRenderer renderer = new MigrationRenderer(engine.getHandlerRegistry(),
                baseContext(), dialect);
        CreateViewChange change = eqlView("cv_param", "select o.id from " + ENTITY
                + " o where o.id = ?");
        NopException error = assertThrows(NopException.class,
                () -> renderer.render(change, "1.0.0", 0));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_INVALID_EQL.getErrorCode(),
                error.getErrorCode());
        assertFalse(jdbcTemplate.existsView("default", null, "cv_param"));
    }

    // ------------------------------------------------------------------
    // D4: no ORM runtime - typed plan-time rejection, zero writes
    // ------------------------------------------------------------------

    @Test
    void testNoOrmRuntimeIsRejectedAtPlanTimeWithZeroWrites() {
        DbMigrationModel migration = migration("1.0.0", eqlView(VIEW,
                "select o.id from " + ENTITY + " o where o.id = 1"));

        MigrationContext planContext = baseContext();
        planContext.setOrmTemplate(null);
        planContext.setSqlPreview(true);
        planContext.setMigrations(List.of(migration));
        MigrationPlanResult plan = engine.plan(planContext);
        assertTrue(plan.hasPreviewProblems(), "plan --sql must report the ORM unavailability");
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE.getErrorCode(),
                plan.getPreviewProblems().get(0).getErrorCode());
        assertFalse(jdbcTemplate.existsView("default", null, VIEW),
                "the plan-time rejection never writes");
    }

    // ------------------------------------------------------------------
    // the (d) ProjectionNeed classification is driven by the real migration
    // ------------------------------------------------------------------

    @Test
    void testEqlViewBodyDrivesTheProjectionNeedClassification() {
        DbMigrationModel eqlMigration = migration("1.0.0", eqlView(VIEW,
                "select o.id from " + ENTITY + " o where o.id = 1"));

        MigrationContext eqlContext = baseContext();
        eqlContext.setSqlPreview(true);
        eqlContext.setMigrations(List.of(eqlMigration));
        MigrationPlanResult eqlPlan = engine.migrateDryRun(eqlContext);
        assertEquals(MigrationEquivalenceDomain.OUT, eqlPlan.getEntries().get(0).getEquivalenceDomain());
        assertEquals(MigrationEquivalenceReason.LOGICAL_SCHEMA_PROJECTION,
                eqlPlan.getEntries().get(0).getEquivalenceReason());

        // control: the LEGACY <selectSql> body has no EQL projection need
        DbMigrationModel legacyMigration = migration("1.0.0", legacyView("cv_legacy_raw"));
        MigrationContext legacyContext = baseContext();
        legacyContext.setSqlPreview(true);
        legacyContext.setMigrations(List.of(legacyMigration));
        MigrationPlanResult legacyPlan = engine.migrateDryRun(legacyContext);
        assertEquals(MigrationEquivalenceDomain.IN, legacyPlan.getEntries().get(0).getEquivalenceDomain());
        assertNull(legacyPlan.getEntries().get(0).getEquivalenceReason());
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private static CreateViewChange eqlView(String name, String body) {
        CreateViewChange change = new CreateViewChange();
        change.setId("cv-" + name);
        change.setType(ChangeTypes.CREATE_VIEW);
        change.setName(name);
        change.setBody(body);
        return change;
    }

    private static CreateViewChange legacyView(String name) {
        CreateViewChange change = new CreateViewChange();
        change.setId("cv-" + name);
        change.setType(ChangeTypes.CREATE_VIEW);
        change.setName(name);
        change.setSelectSql("SELECT ID FROM " + BIZ_TABLE + " WHERE NAME = 'raw'");
        return change;
    }

    private static DbMigrationModel migration(String version, CreateViewChange... changes) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("createView EQL body " + version);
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
        context.setAllowExisting(true);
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
