package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.DbMigrationErrors;
import io.nop.db.migration.MigrationParseMode;
import io.nop.db.migration.OrmTestSupport;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.api.MigrationRenderContext;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.EqlChange;
import io.nop.db.migration.model.UpdateColumnModel;
import io.nop.db.migration.model.UpdateDataChange;
import io.nop.commons.type.StdSqlType;
import io.nop.orm.IOrmTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI18 Phase 4 (D5): the minimal logical schema projection. The (a) time-point judgment
 * of the three EQL paths runs at plan time through {@link ProjectionPreflight} - a
 * migration containing EQL is never applied before the structural change of its dependent
 * object: the referenced entity's table must be created by an earlier change of the same
 * migration / run (the {@code entitiesCreated} bookkeeping) or already exist in the
 * querySpace. An out-of-window reference fails typed with
 * {@code ERR_DB_MIGRATION_PROJECTION_ENTITY_NOT_CREATED} on both {@code plan} and
 * {@code migrate} (same code, plan-time, zero writes).
 *
 * <p>The (d) {@code ProjectionNeed} equivalence classification is driven by real
 * migrations (eql change, EQL view body - the Phase 3 test - and the STRICT EQL
 * predicate), no classifier-level fixture.</p>
 */
class TestProjectionNeedDataPlane extends AbstractMigrationTestCase {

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
        executeSql("INSERT INTO " + BIZ_TABLE + " (ID, NAME) VALUES (2, 'Bob')");
    }

    @AfterEach
    void tearDownOrm() {
        if (ormSupport != null) {
            ormSupport.close();
        }
    }

    // ------------------------------------------------------------------
    // the (d) classification is driven by real eql / predicate migrations
    // ------------------------------------------------------------------

    @Test
    void testEqlChangeAndStrictPredicateDriveTheProjectionNeedClassification() {
        MigrationContext eqlContext = baseContext();
        eqlContext.setSqlPreview(true);
        eqlContext.setMigrations(List.of(migration("1.0.0", eqlChange("c-eql",
                "update " + ENTITY + " o set o.name = 'x' where o.id = 1"))));
        MigrationPlanResult eqlPlan = engine.migrateDryRun(eqlContext);
        assertEquals(MigrationEquivalenceDomain.OUT, eqlPlan.getEntries().get(0).getEquivalenceDomain());
        assertEquals(MigrationEquivalenceReason.LOGICAL_SCHEMA_PROJECTION,
                eqlPlan.getEntries().get(0).getEquivalenceReason());

        MigrationContext predicateContext = baseContext();
        predicateContext.setSqlPreview(true);
        predicateContext.setMigrations(List.of(migration("1.0.0",
                strictUpdateData("c-upd"))));
        MigrationPlanResult predicatePlan = engine.migrateDryRun(predicateContext);
        assertEquals(MigrationEquivalenceDomain.OUT, predicatePlan.getEntries().get(0).getEquivalenceDomain());
        assertEquals(MigrationEquivalenceReason.LOGICAL_SCHEMA_PROJECTION,
                predicatePlan.getEntries().get(0).getEquivalenceReason());
    }

    @Test
    void testStrictPredicateHasProjectionNeedAndLegacyRawPredicateDoesNot() {
        UpdateDataChange strict = strictUpdateData("c-upd");
        assertTrue(MigrationEquivalenceClassifier.needsProjection(strict, MigrationParseMode.STRICT));

        // a LEGACY raw SQL predicate is not resolved against the ORM model: no projection need
        assertTrue(!MigrationEquivalenceClassifier.needsProjection(strict, MigrationParseMode.LEGACY));

        // a data change without a predicate has no projection need in either mode
        UpdateDataChange noWhere = new UpdateDataChange();
        noWhere.setId("c-nowhere");
        noWhere.setType(ChangeTypes.UPDATE_DATA);
        noWhere.setTableName(BIZ_TABLE);
        assertTrue(!MigrationEquivalenceClassifier.needsProjection(noWhere, MigrationParseMode.STRICT));
    }

    // ------------------------------------------------------------------
    // (a) the create-earlier / reference-later window of the same run
    // ------------------------------------------------------------------

    @Test
    void testSameRunCreateThenReferenceWindowPasses() {
        // dry-run executes no DDL: the tablesCreated bookkeeping of the run must alone
        // carry the window (migration 1.0.0 creates the entity's table, 1.0.1 references
        // it). The table is dropped so the createTable guard sees a real creation, not a
        // satisfied pre-existence
        executeSql("DROP TABLE " + BIZ_TABLE);
        MigrationContext context = baseContext();
        context.setMigrations(List.of(
                migration("1.0.0", createBizTable()),
                migration("1.0.1", eqlChange("c-eql",
                        "update " + ENTITY + " o set o.name = 'x' where o.id = 1"))));
        MigrationPlanResult plan = engine.migrateDryRun(context);
        assertFalse(plan.hasPreviewProblems(), plan.getPreviewProblems().toString());
        assertEquals(MigrationEquivalenceDomain.OUT,
                plan.getEntries().get(1).getEquivalenceDomain());

        // the same-migration window: createTable earlier in the changeset, eql later
        MigrationContext single = baseContext();
        single.setMigrations(List.of(migration("1.0.0", createBizTable(),
                eqlChange("c-eql", "update " + ENTITY + " o set o.name = 'x' where o.id = 1"))));
        assertFalse(engine.migrateDryRun(single).hasPreviewProblems());
    }

    @Test
    void testSameRunWindowExecutesEndToEndOnH2() {
        // the real unit: migration 1.0.0 creates the table (and the entity window),
        // migration 1.0.1 references it through EQL - both execute
        DbMigrationModel create = migration("1.0.0", createBizTable());
        DbMigrationModel eql = migration("1.0.1", eqlChange("c-eql",
                "update " + ENTITY + " o set o.name = 'renamed' where o.id = 1"));

        executeSql("DROP TABLE " + BIZ_TABLE);
        assertTrue(engine.migrate(context(List.of(create))).isSuccess());
        executeSql("INSERT INTO " + BIZ_TABLE + " (ID, NAME) VALUES (1, 'Alice')");
        assertTrue(engine.migrate(context(List.of(eql))).isSuccess());
        assertEquals("renamed", singleValue("SELECT NAME FROM " + BIZ_TABLE + " WHERE ID = 1"));
    }

    @Test
    void testSameMigrationWindowExecutesEndToEndOnH2() {
        // the same-migration window: createTable earlier in the changeset, eql later;
        // the preflight accumulates the created tables of its own migration locally
        DbMigrationModel migration = migration("1.0.0", createBizTable(),
                eqlChange("c-eql", "insert into " + ENTITY + "(id, name) values(1, 'Alice')"));

        executeSql("DROP TABLE " + BIZ_TABLE);
        assertTrue(engine.migrate(context(List.of(migration))).isSuccess());
        assertEquals("Alice", singleValue("SELECT NAME FROM " + BIZ_TABLE + " WHERE ID = 1"));
    }

    // ------------------------------------------------------------------
    // out-of-window reference: typed plan-time failure, same code on plan & migrate
    // ------------------------------------------------------------------

    @Test
    void testOutOfWindowEntityReferenceIsRejectedOnPlanAndMigrateWithSameCode() {
        DbMigrationModel migration = migration("1.0.0", eqlChange("c-eql",
                "update " + ENTITY + " o set o.name = 'x' where o.id = 1"));
        // the entity resolves against the ORM model, but its table does not exist at the
        // change point (neither an earlier change of this run nor an applied migration)
        executeSql("DROP TABLE " + BIZ_TABLE);

        MigrationContext planContext = baseContext();
        planContext.setSqlPreview(true);
        planContext.setMigrations(List.of(migration));
        MigrationPlanResult plan = engine.plan(planContext);
        assertTrue(plan.hasPreviewProblems(), "plan --sql must report the projection violation");
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_PROJECTION_ENTITY_NOT_CREATED.getErrorCode(),
                plan.getPreviewProblems().get(0).getErrorCode());
        assertFalse(jdbcTemplate.existsTable("default", null, BIZ_TABLE),
                "the plan-time rejection never writes");

        // the real migrate command fails with the same typed code, plan-time
        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(context(List.of(migration("1.0.0", eqlChange("c-eql",
                        "update " + ENTITY + " o set o.name = 'x' where o.id = 1"))))));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_PROJECTION_ENTITY_NOT_CREATED.getErrorCode(),
                error.getErrorCode());
        assertEquals("c-eql", error.getParam(DbMigrationErrors.ARG_CHANGE_ID));
        assertEquals(ENTITY, error.getParam(DbMigrationErrors.ARG_ENTITY_NAME));
        assertFalse(jdbcTemplate.existsTable("default", null, BIZ_TABLE),
                "the rejection leaves zero writes behind");
    }

    // ------------------------------------------------------------------
    // (b) an unresolvable entity stays a typed INVALID_EQL at the render seam
    // ------------------------------------------------------------------

    @Test
    void testUnknownEntityIsStillRejectedWithInvalidEql() {
        DbMigrationModel migration = migration("1.0.0", eqlChange("c-eql",
                "update io.nop.db.migration.test.NoSuchEntity o set o.name = 'x'"));

        MigrationContext context = baseContext();
        context.setSqlPreview(true);
        context.setMigrations(List.of(migration));
        MigrationPlanResult plan = engine.plan(context);
        assertTrue(plan.hasPreviewProblems());
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_INVALID_EQL.getErrorCode(),
                plan.getPreviewProblems().get(0).getErrorCode());
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private static EqlChange eqlChange(String id, String body) {
        EqlChange change = new EqlChange();
        change.setId(id);
        change.setType(ChangeTypes.EQL);
        change.setBody(body);
        return change;
    }

    private static UpdateDataChange strictUpdateData(String id) {
        UpdateDataChange change = new UpdateDataChange();
        change.setId(id);
        change.setType(ChangeTypes.UPDATE_DATA);
        change.setTableName(BIZ_TABLE);
        UpdateColumnModel column = new UpdateColumnModel();
        column.setName("NAME");
        column.setValue("x");
        change.setColumns(new ArrayList<>(List.of(column)));
        change.setWhere("id = 1");
        return change;
    }

    private static CreateTableChange createBizTable() {
        CreateTableChange change = new CreateTableChange();
        change.setId("c-create");
        change.setType(ChangeTypes.CREATE_TABLE);
        change.setName(BIZ_TABLE);
        ColumnDefinition id = new ColumnDefinition();
        id.setName("ID");
        id.setType(StdSqlType.BIGINT);
        id.setPrimaryKey(true);
        ColumnDefinition name = new ColumnDefinition();
        name.setName("NAME");
        name.setType(StdSqlType.VARCHAR);
        change.setColumns(new ArrayList<>(List.of(id, name)));
        return change;
    }

    private static DbMigrationModel migration(String version, io.nop.db.migration.model.DbChangeModel... changes) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("projection need " + version);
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
        return jdbcTemplate.executeQuery(io.nop.core.lang.sql.SQL.begin().append(sql).end(),
                dataSet -> {
                    for (io.nop.dataset.IDataRow row : dataSet) {
                        return row.getString(0);
                    }
                    return null;
                });
    }
}
