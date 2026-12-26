package io.nop.db.migration.core;

import io.nop.core.lang.sql.SQL;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.OrmTestSupport;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.model.CreateViewChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.DeleteDataChange;
import io.nop.db.migration.model.EqlChange;
import io.nop.db.migration.model.UpdateColumnModel;
import io.nop.db.migration.model.UpdateDataChange;
import io.nop.orm.IOrmTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI18 Phase 5 (D6a): the H2 full-path regression summary - the three executable EQL
 * data-plane paths ({@code eql} change, STRICT EQL predicate, EQL view body) are applied
 * as one end-to-end migration chain, verified in the database, and rolled back through the
 * public rollback command: the view is dropped and the data changes are restored by the
 * WI11 inverse model (before-image). Execution goes through {@link IOrmTemplate} assembled
 * by the test ORM runtime harness ({@link OrmTestSupport}), the same shape as the
 * production CLI/startup injection into {@code MigrationContext.ormTemplate}.
 */
class TestEqlDataPlaneRoundTripMatrix extends AbstractMigrationTestCase {

    private static final String BIZ_ORM = "/nop/db-migration/test/orm/biz-customer.orm.xml";
    private static final String ENTITY = "io.nop.db.migration.test.BizCustomer";
    private static final String BIZ_TABLE = "biz_customer";
    private static final String VIEW = "cv_rt_matrix";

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

    @Test
    void testThreeEqlPathsApplyVerifyRollbackInOneChainOnH2() {
        List<DbMigrationModel> chain = List.of(
                migration("1.0.0", eqlInsert("eql-insert")),
                migration("1.0.1", strictUpdate("u-strict", "Alice2")),
                migration("1.0.2", strictDelete("d-strict")),
                migration("1.0.3", eqlView("cv-eql")));

        // apply the whole chain through the real engine loop
        assertTrue(engine.migrate(context(chain)).isSuccess(), "the full EQL chain applies");

        // data assertions after apply
        assertEquals(2, countRows(BIZ_TABLE),
                "the eql INSERT added row 3 and the STRICT delete removed Bob");
        assertEquals("Carol", singleValue("SELECT NAME FROM " + BIZ_TABLE + " WHERE ID = 3"));
        assertEquals("Alice2", singleValue("SELECT NAME FROM " + BIZ_TABLE + " WHERE ID = 1"),
                "the STRICT EQL predicate update ran");
        assertFalse(resultSetHasRow("SELECT 1 FROM " + BIZ_TABLE + " WHERE ID = 2"),
                "the STRICT EQL predicate delete removed Bob");
        assertTrue(jdbcTemplate.existsView("default", null, VIEW), "the EQL view body created the view");
        assertEquals("Alice2", singleValue("SELECT NAME FROM " + VIEW),
                "the view content matches the EQL semantics");

        // rollback the newest three versions: view drop + WI11 data inverses
        List<DbMigrationModel> rollbackChain = List.of(
                migration("1.0.0", eqlInsert("eql-insert")),
                migration("1.0.1", strictUpdate("u-strict", "Alice2")),
                migration("1.0.2", strictDelete("d-strict")),
                migration("1.0.3", eqlView("cv-eql")));
        MigrationContext rollbackContext = context(rollbackChain);
        assertTrue(engine.rollback(RollbackSelection.last(), rollbackContext).isSuccess(),
                "the EQL view rollback drops the view");
        assertFalse(jdbcTemplate.existsView("default", null, VIEW), "the view is gone");

        assertTrue(engine.rollback(RollbackSelection.last(), context(rollbackChain)).isSuccess(),
                "the deleteData inverse re-inserts the before-image rows");
        assertTrue(resultSetHasRow("SELECT 1 FROM " + BIZ_TABLE + " WHERE ID = 2"),
                "Bob is restored by the WI11 inverse");

        assertTrue(engine.rollback(RollbackSelection.last(), context(rollbackChain)).isSuccess(),
                "the updateData inverse restores the old values");
        assertEquals("Alice", singleValue("SELECT NAME FROM " + BIZ_TABLE + " WHERE ID = 1"),
                "the update is undone by the before-image inverse");

        // the eql change itself carries no WI11 inverse (02 §七): it stays applied
        assertEquals(3, countRows(BIZ_TABLE), "the eql INSERT is not part of the inverse round trip");
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private static EqlChange eqlInsert(String id) {
        EqlChange change = new EqlChange();
        change.setId(id);
        change.setType(EqlChange.CHANGE_TYPE);
        change.setBody("insert into " + ENTITY + "(id, name) values(3, 'Carol')");
        return change;
    }

    private static UpdateDataChange strictUpdate(String id, String newName) {
        UpdateDataChange change = new UpdateDataChange();
        change.setId(id);
        change.setType(ChangeTypes.UPDATE_DATA);
        change.setTableName(BIZ_TABLE);
        UpdateColumnModel column = new UpdateColumnModel();
        column.setName("name");
        column.setValue(newName);
        change.setColumns(List.of(column));
        change.setWhere("name = 'Alice'");
        return change;
    }

    private static DeleteDataChange strictDelete(String id) {
        DeleteDataChange change = new DeleteDataChange();
        change.setId(id);
        change.setType(ChangeTypes.DELETE_DATA);
        change.setTableName(BIZ_TABLE);
        change.setWhere("name = 'Bob'");
        return change;
    }

    private static CreateViewChange eqlView(String name) {
        CreateViewChange change = new CreateViewChange();
        change.setId("cv-" + name);
        change.setType(ChangeTypes.CREATE_VIEW);
        change.setName(VIEW);
        change.setBody("select o.id as id, o.name as name from " + ENTITY + " o where o.id = 1");
        return change;
    }

    private static DbMigrationModel migration(String version, DbChangeModel... changes) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("eql round trip matrix " + version);
        migration.setChangeset(List.of(changes));
        return migration;
    }

    private MigrationContext context(List<DbMigrationModel> migrations) {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace("default");
        context.setOrmTemplate(ormTemplate);
        context.setInstalledBy("test-user");
        context.setMigrationPaths(new ArrayList<>());
        context.setAllowExisting(true);
        context.setMigrations(new ArrayList<>(migrations));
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

    private boolean resultSetHasRow(String sql) {
        return jdbcTemplate.executeQuery(SQL.begin().append(sql).end(), dataSet -> dataSet.hasNext());
    }
}
