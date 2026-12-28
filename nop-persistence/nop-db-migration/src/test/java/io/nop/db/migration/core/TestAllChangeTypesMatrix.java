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
import io.nop.dao.dialect.DialectManager;
import io.nop.dao.dialect.IDialect;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.MigrationParseMode;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.api.MigrationRenderContext;
import io.nop.db.migration.api.MigrationStatement;
import io.nop.db.migration.api.MigrationStatementKind;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.model.AddColumnChange;
import io.nop.db.migration.model.AlterColumnChange;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateIndexChange;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.CreateViewChange;
import io.nop.db.migration.model.CustomChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.DbTypeFilterChange;
import io.nop.db.migration.model.DeleteDataChange;
import io.nop.db.migration.model.DropColumnChange;
import io.nop.db.migration.model.DropIndexChange;
import io.nop.db.migration.model.DropTableChange;
import io.nop.db.migration.model.DropViewChange;
import io.nop.db.migration.model.EqlChange;
import io.nop.db.migration.model.InsertColumnModel;
import io.nop.db.migration.model.InsertDataChange;
import io.nop.db.migration.model.RenameColumnChange;
import io.nop.db.migration.model.RenameTableChange;
import io.nop.db.migration.model.SqlChange;
import io.nop.db.migration.model.SqlFileChange;
import io.nop.db.migration.model.UpdateColumnModel;
import io.nop.db.migration.model.UpdateDataChange;
import io.nop.db.migration.render.MigrationRenderer;
import io.nop.db.migration.sdk.IMigrationSdk;
import io.nop.xlang.api.XLang;
import io.nop.core.lang.eval.IEvalScope;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static io.nop.db.migration.DbMigrationErrors.ARG_CAPABILITY;
import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_DIALECT_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_DIALECT_UNSUPPORTED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_INVALID_EQL;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The per-type positive matrix (D15): every one of the eighteen change types is
 * driven through the engine or the renderer, executable types really execute on
 * H2 and write the ledger, non-executable types fail with their dedicated error
 * code and leave no business effect.
 */
class TestAllChangeTypesMatrix extends AbstractMigrationTestCase {

    private MigrationEngine engine;

    @BeforeEach
    @Override
    protected void setUp() throws Exception {
        super.setUp();
        engine = new MigrationEngine();
    }

    // ------------------------------------------------------------------
    // executable types
    // ------------------------------------------------------------------

    @Test
    void testCreateTableExecutes() {
        migrateOk(context(createTable("mx-ct", "mx_ct")));
        assertTrue(tableExists("mx_ct"));
    }

    @Test
    void testDropTableExecutes() {
        executeSql("CREATE TABLE mx_dt (id INT)");
        migrateOk(context(dropTable("mx-dt", "mx_dt")));
        assertFalse(tableExists("mx_dt"));
    }

    @Test
    void testRenameTableExecutes() {
        executeSql("CREATE TABLE mx_rt_old (id INT)");
        migrateOk(context(renameTable("mx-rt", "mx_rt_old", "mx_rt_new")));
        assertFalse(tableExists("mx_rt_old"));
        assertTrue(tableExists("mx_rt_new"));
    }

    @Test
    void testRenameColumnExecutes() {
        executeSql("CREATE TABLE mx_rc (id INT, old_col VARCHAR(20))");
        migrateOk(context(renameColumn("mx-rc", "mx_rc", "old_col", "new_col")));
        assertTrue(columnNames("mx_rc").contains("new_col"));
        assertFalse(columnNames("mx_rc").contains("old_col"));
    }

    @Test
    void testAddColumnExecutes() {
        executeSql("CREATE TABLE mx_ac (id INT)");
        migrateOk(context(addColumn("mx-ac", "mx_ac", "email")));
        assertTrue(columnNames("mx_ac").contains("email"));
    }

    @Test
    void testDropColumnExecutes() {
        executeSql("CREATE TABLE mx_dc (id INT, extra VARCHAR(20))");
        migrateOk(context(dropColumn("mx-dc", "mx_dc", "extra")));
        assertFalse(columnNames("mx_dc").contains("extra"));
    }

    @Test
    void testAlterColumnExecutes() {
        executeSql("CREATE TABLE mx_alt (id INT, name VARCHAR(20) NULL)");
        AlterColumnChange change = new AlterColumnChange();
        change.setId("mx-alt");
        change.setType(ChangeTypes.ALTER_COLUMN);
        change.setTableName("mx_alt");
        change.setColumnName("name");
        change.setNewType(StdSqlType.VARCHAR);
        change.setNewSize(50);
        change.setNewNullable(false);

        migrateOk(context(change));

        assertThrows(Exception.class,
                () -> executeSql("INSERT INTO mx_alt (id, name) VALUES (1, NULL)"),
                "the NOT NULL action must have been applied");
    }

    @Test
    void testCreateIndexExecutes() {
        executeSql("CREATE TABLE mx_ci (id INT, name VARCHAR(20))");
        CreateIndexChange change = new CreateIndexChange();
        change.setId("mx-ci");
        change.setType(ChangeTypes.CREATE_INDEX);
        change.setName("idx_mx_ci_name");
        change.setTableName("mx_ci");
        change.setColumnNames(new java.util.LinkedHashSet<>(List.of("name")));

        migrateOk(context(change));

        assertTrue(jdbcTemplate.existsIndex("default", null, "mx_ci", "idx_mx_ci_name"));
    }

    @Test
    void testDropIndexExecutes() {
        executeSql("CREATE TABLE mx_di (id INT, name VARCHAR(20))");
        executeSql("CREATE INDEX idx_mx_di_name ON mx_di (name)");
        DropIndexChange change = new DropIndexChange();
        change.setId("mx-di");
        change.setType(ChangeTypes.DROP_INDEX);
        change.setName("idx_mx_di_name");
        change.setTableName("mx_di");

        migrateOk(context(change));

        assertFalse(jdbcTemplate.existsIndex("default", null, "mx_di", "idx_mx_di_name"));
    }

    @Test
    void testCreateViewExecutes() {
        executeSql("CREATE TABLE mx_cv_base (id INT)");
        CreateViewChange change = new CreateViewChange();
        change.setId("mx-cv");
        change.setType(ChangeTypes.CREATE_VIEW);
        change.setName("mx_cv");
        change.setSelectSql("SELECT id FROM mx_cv_base");

        migrateOk(context(change));

        assertTrue(jdbcTemplate.existsView("default", null, "mx_cv"));
    }

    @Test
    void testDropViewExecutes() {
        executeSql("CREATE TABLE mx_dv_base (id INT)");
        executeSql("CREATE VIEW mx_dv AS SELECT id FROM mx_dv_base");
        DropViewChange change = new DropViewChange();
        change.setId("mx-dv");
        change.setType(ChangeTypes.DROP_VIEW);
        change.setName("mx_dv");

        migrateOk(context(change));

        assertFalse(jdbcTemplate.existsView("default", null, "mx_dv"));
    }

    @Test
    void testSqlEscapeHatchExecutesUnderExplicitAllow() {
        SqlChange change = new SqlChange();
        change.setId("mx-sql");
        change.setType(ChangeTypes.SQL);
        change.setReason("matrix");
        change.setBody("CREATE TABLE mx_sql (id INT)");

        migrateOk(allowContext(change));

        assertTrue(tableExists("mx_sql"));
    }

    @Test
    void testInsertDataExecutes() {
        executeSql("CREATE TABLE mx_in (id VARCHAR(20) PRIMARY KEY, name VARCHAR(20))");
        InsertDataChange change = new InsertDataChange();
        change.setId("mx-in");
        change.setType(ChangeTypes.INSERT_DATA);
        change.setTableName("mx_in");
        InsertColumnModel id = new InsertColumnModel();
        id.setName("id");
        id.setValue("1");
        InsertColumnModel name = new InsertColumnModel();
        name.setName("name");
        name.setValue("a");
        change.setColumns(List.of(id, name));

        migrateOk(context(change));

        assertEquals(1, countRows("mx_in"));
    }

    @Test
    void testUpdateDataExecutesInLegacyMode() {
        executeSql("CREATE TABLE mx_up (id VARCHAR(20) PRIMARY KEY, name VARCHAR(20))");
        executeSql("INSERT INTO mx_up (id, name) VALUES ('1', 'old')");
        UpdateDataChange change = new UpdateDataChange();
        change.setId("mx-up");
        change.setType(ChangeTypes.UPDATE_DATA);
        change.setTableName("mx_up");
        UpdateColumnModel column = new UpdateColumnModel();
        column.setName("name");
        column.setValue("new");
        change.setColumns(List.of(column));
        change.setWhere("id = '1'");

        migrateOk(legacyContext(change));

        assertEquals("new", singleValue("SELECT name FROM mx_up WHERE id = '1'"));
    }

    @Test
    void testDeleteDataExecutesInLegacyMode() {
        executeSql("CREATE TABLE mx_del (id VARCHAR(20) PRIMARY KEY)");
        executeSql("INSERT INTO mx_del (id) VALUES ('1')");
        DeleteDataChange change = new DeleteDataChange();
        change.setId("mx-del");
        change.setType(ChangeTypes.DELETE_DATA);
        change.setTableName("mx_del");
        change.setWhere("id = '1'");

        migrateOk(legacyContext(change));

        assertEquals(0, countRows("mx_del"));
    }

    @Test
    void testCustomChangeExecutes() {
        CustomChange change = new CustomChange();
        change.setId("mx-cc");
        change.setType(ChangeTypes.CUSTOM_CHANGE);
        change.setImplementation(compileXpl(
                "sdk.getJdbcTemplate().executeUpdate(SQL.begin().querySpace('default')"
                        + ".append('CREATE TABLE mx_cc (id INT)').end())"));

        // WI23 D1: customChange is a legacy form; the LEGACY compatibility mode
        // keeps executing it. The STRICT rejection is pinned in TestScriptChange.
        migrateOk(legacyContext(change));

        assertTrue(tableExists("mx_cc"));
    }

    @Test
    void testDbTypeFilterExecutesNestedChange() {
        SqlChange nested = new SqlChange();
        nested.setId("mx-filter-sql");
        nested.setType(ChangeTypes.SQL);
        nested.setReason("matrix");
        nested.setBody("CREATE TABLE mx_filter (id INT)");
        DbTypeFilterChange filter = new DbTypeFilterChange();
        filter.setId("mx-filter");
        filter.setType(ChangeTypes.DB_TYPE_FILTER);
        filter.setDbTypes(new java.util.LinkedHashSet<>(List.of("h2")));
        filter.setChanges(List.of(nested));

        migrateOk(allowContext(filter));

        assertTrue(tableExists("mx_filter"));
    }

    @Test
    void testMultiTypeMigrationEndToEnd() {
        AddColumnChange addColumn = addColumn("e2e-ac", "e2e_t", "email");
        CreateIndexChange index = new CreateIndexChange();
        index.setId("e2e-ci");
        index.setType(ChangeTypes.CREATE_INDEX);
        index.setName("idx_e2e_email");
        index.setTableName("e2e_t");
        index.setColumnNames(new java.util.LinkedHashSet<>(List.of("email")));
        InsertDataChange insert = new InsertDataChange();
        insert.setId("e2e-in");
        insert.setType(ChangeTypes.INSERT_DATA);
        insert.setTableName("e2e_t");
        InsertColumnModel id = new InsertColumnModel();
        id.setName("id");
        id.setValueNumeric(1);
        insert.setColumns(List.of(id));

        MigrationContext context = baseContext(createTable("e2e-ct", "e2e_t"), addColumn, index, insert,
                renameTable("e2e-rt", "e2e_t", "e2e_t2"));
        MigrationResult result = engine.migrate(context);

        assertEquals(1, result.getRecords().size());
        assertTrue(result.getRecords().get(0).isSuccess(),
                String.valueOf(result.getRecords().get(0).getErrorMessage()));
        assertEquals(LedgerStates.SUCCEEDED, historyState());
        assertEquals(5L, changeCount(LedgerStates.SUCCEEDED));
        assertTrue(tableExists("e2e_t2"));
        assertTrue(columnNames("e2e_t2").contains("email"));
        assertTrue(jdbcTemplate.existsIndex("default", null, "e2e_t2", "idx_e2e_email"));
        assertEquals(1, countRows("e2e_t2"));
    }

    @Test
    void testDbTypeFilterMismatchReturnsEmptyWithExplicitReason() {
        DbTypeFilterChange filter = new DbTypeFilterChange();
        filter.setId("mx-filter-mismatch");
        filter.setType(ChangeTypes.DB_TYPE_FILTER);
        filter.setDbTypes(new java.util.LinkedHashSet<>(List.of("mysql")));
        SqlChange nested = new SqlChange();
        nested.setId("mx-filter-nested");
        nested.setType(ChangeTypes.SQL);
        nested.setReason("matrix");
        nested.setBody("SELECT 1");
        filter.setChanges(List.of(nested));

        MigrationRenderContext renderContext = new MigrationRenderContext(
                allowContext(null), dialect, "1.0.0", "mx-filter-mismatch", 0, "", null);
        io.nop.db.migration.api.RenderOutcome outcome =
                new io.nop.db.migration.render.DbTypeFilterHandler().render(filter, renderContext);

        assertTrue(outcome.isEmpty());
        assertTrue(outcome.isDialectFiltered(), "only dialect filtering may produce an empty list");
        assertNotNull(outcome.getEmptyReason());
        assertTrue(outcome.getEmptyReason().contains("mysql"), outcome.getEmptyReason());
    }

    @Test
    void testDbTypeFilterKeepsNestedOrder() {
        SqlChange first = new SqlChange();
        first.setId("mx-filter-first");
        first.setType(ChangeTypes.SQL);
        first.setReason("matrix");
        first.setBody("SELECT 1");
        SqlChange second = new SqlChange();
        second.setId("mx-filter-second");
        second.setType(ChangeTypes.SQL);
        second.setReason("matrix");
        second.setBody("SELECT 2");
        DbTypeFilterChange filter = new DbTypeFilterChange();
        filter.setId("mx-filter-order");
        filter.setType(ChangeTypes.DB_TYPE_FILTER);
        filter.setDbTypes(new java.util.LinkedHashSet<>(List.of("h2")));
        filter.setChanges(List.of(first, second));

        List<MigrationStatement> statements = new MigrationRenderer(engine.getHandlerRegistry(),
                allowContext(null), dialect).render(filter, "1.0.0", 0);

        assertEquals(2, statements.size());
        assertEquals("SELECT 1", ((io.nop.db.migration.api.EscapeHatchStatement) statements.get(0)).getPayload());
        assertEquals("SELECT 2", ((io.nop.db.migration.api.EscapeHatchStatement) statements.get(1)).getPayload());
    }

    // ------------------------------------------------------------------
    // non-executable types
    // ------------------------------------------------------------------

    @Test
    void testEqlWithoutOrmRuntimeIsTypedRejectedAtPlanTime() {
        EqlChange change = new EqlChange();
        change.setId("mx-eql");
        change.setType(ChangeTypes.EQL);
        change.setBody("update mx_eql set id = 1");

        // WI18 D4: without an ORM runtime the eql change is rejected at plan
        // time with the eqlCheck error code, before any statement executes
        assertTypedNonExecutable(context(change), ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE);
        assertFalse(tableExists("mx_eql"));
    }

    @Test
    void testEqlIllegalStatementKindIsInvalid() {
        EqlChange change = new EqlChange();
        change.setId("mx-eql-bad");
        change.setType(ChangeTypes.EQL);
        change.setBody("select 1 from mx_eql");

        // the command entry now validates programmatic models with the same validator as
        // the scanner: an illegal EQL body is rejected before the seed row, not recorded
        // as a FAILED attempt
        assertModelInvalid(context(change), ERR_DB_MIGRATION_INVALID_EQL);
    }

    @Test
    void testCreateViewWithEqlBodyWithoutOrmRuntimeIsTypedNotExecutable() {
        CreateViewChange change = new CreateViewChange();
        change.setId("mx-cv-eql");
        change.setType(ChangeTypes.CREATE_VIEW);
        change.setName("mx_cv_eql");
        change.setBody("select id from mx_cv_base");

        // WI18 D4: without an ORM runtime the EQL view body is rejected at plan
        // time with the same code as the eql change - never a raw SQL fallback
        assertTypedNonExecutable(context(change), ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE);
        assertFalse(jdbcTemplate.existsView("default", null, "mx_cv_eql"));
    }

    @Test
    void testStrictUpdateWhereIsTypedNotExecutable() {
        executeSql("CREATE TABLE mx_su (id VARCHAR(20) PRIMARY KEY, name VARCHAR(20))");
        executeSql("INSERT INTO mx_su (id, name) VALUES ('1', 'old')");
        UpdateDataChange change = new UpdateDataChange();
        change.setId("mx-su");
        change.setType(ChangeTypes.UPDATE_DATA);
        change.setTableName("mx_su");
        UpdateColumnModel column = new UpdateColumnModel();
        column.setName("name");
        column.setValue("new");
        change.setColumns(List.of(column));
        change.setWhere("id = '1'");

        // WI18 Phase 2: the strict predicate is compiled by the EQL data plane; this
        // harness has no ORM runtime, so the plan-phase rejection is the typed D4 error
        assertTypedNonExecutable(context(change), ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE);

        assertEquals("old", singleValue("SELECT name FROM mx_su WHERE id = '1'"),
                "a strict EQL predicate must not write");
    }

    @Test
    void testStrictDeleteWhereIsTypedNotExecutable() {
        executeSql("CREATE TABLE mx_sd (id VARCHAR(20) PRIMARY KEY)");
        executeSql("INSERT INTO mx_sd (id) VALUES ('1')");
        DeleteDataChange change = new DeleteDataChange();
        change.setId("mx-sd");
        change.setType(ChangeTypes.DELETE_DATA);
        change.setTableName("mx_sd");
        change.setWhere("id = '1'");

        // WI18 Phase 2: the strict predicate is compiled by the EQL data plane; this
        // harness has no ORM runtime, so the plan-phase rejection is the typed D4 error
        assertTypedNonExecutable(context(change), ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE);

        assertEquals(1, countRows("mx_sd"), "a strict EQL predicate must not write");
    }

    // ------------------------------------------------------------------
    // dialect and determinism
    // ------------------------------------------------------------------

    @Test
    void testRenameTableOnDialectWithoutTemplateIsTypedUnsupported() {
        IDialect mysql = DialectManager.instance().getDialect("mysql");
        MigrationContext renderContext = new MigrationContext();
        renderContext.setDialect(mysql);
        MigrationRenderer renderer = new MigrationRenderer(engine.getHandlerRegistry(), renderContext, mysql);
        RenameTableChange change = renameTable("mx-rt-mysql", "t_old", "t_new");

        NopException error = assertThrows(NopException.class,
                () -> renderer.render(change, "1.0.0", 0));

        assertEquals(ERR_DB_MIGRATION_DIALECT_UNSUPPORTED.getErrorCode(), error.getErrorCode());
        assertEquals("mysql", error.getParam(ARG_DIALECT_NAME));
        assertEquals("renameTable", error.getParam(ARG_CAPABILITY));
        assertEquals("mx-rt-mysql", error.getParam(ARG_CHANGE_ID));
        assertEquals("1.0.0", error.getParam(ARG_VERSION));
    }

    @Test
    void testEveryTypeRendersDeterministicallyOnEveryLoadableDialect() {
        Map<String, DbChangeModel> changes = representativeChanges();
        assertEquals(21, changes.size(), "the matrix must cover all twenty-one change types");
        assertEquals(new TreeSet<>(ChangeTypes.ALL), new TreeSet<>(changes.keySet()));

        Set<String> loadable = new TreeSet<>();
        for (String dialectName : dialectNames()) {
            IDialect candidate;
            try {
                candidate = DialectManager.instance().getDialect(dialectName);
            } catch (RuntimeException e) {
                continue;
            }
            if (candidate == null) {
                continue;
            }
            loadable.add(dialectName);
            MigrationContext renderContext = new MigrationContext();
            renderContext.setDialect(candidate);
            renderContext.setParseMode(MigrationParseMode.LEGACY);
            renderContext.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
            MigrationRenderer renderer = new MigrationRenderer(engine.getHandlerRegistry(), renderContext, candidate);

            for (Map.Entry<String, DbChangeModel> entry : changes.entrySet()) {
                if (ChangeTypes.EQL.equals(entry.getKey())) {
                    // WI18 D3: eql has no xlib render surface - it is compiled
                    // against the ORM model, not rendered per dialect, so the
                    // dialect determinism matrix does not cover it
                    continue;
                }
                String first = renderOnce(renderer, entry.getValue());
                String second = renderOnce(renderer, entry.getValue());
                assertEquals(first, second,
                        "rendering must be deterministic for " + entry.getKey() + " on " + dialectName);
            }
        }
        assertFalse(loadable.isEmpty());
        assertTrue(loadable.contains("h2"), "h2 must be loadable: " + loadable);
    }

    /**
     * WI15 plan 2677 Phase 3 exit: a full migration chain over exactly the eleven
     * structural change types executes end to end on H2 through the rewired
     * xlib-backed handlers, with a correct ledger terminal state.
     */
    @Test
    public void testFullStructuralChainExecutesEndToEndWithLedger() {
        CreateTableChange createTable = createTable("e2e-ct", "e2e_chain");
        ColumnDefinition nameCol = new ColumnDefinition();
        nameCol.setName("name");
        nameCol.setType(StdSqlType.VARCHAR);
        nameCol.setSize(50);
        nameCol.setNullable(true);
        createTable.setColumns(java.util.Arrays.asList(
                createTable("seed", "seed_unused").getColumns().get(0), nameCol));

        AddColumnChange addColumn = addColumn("e2e-ac", "e2e_chain", "email");
        AlterColumnChange alterColumn = new AlterColumnChange();
        alterColumn.setId("e2e-alt");
        alterColumn.setType(ChangeTypes.ALTER_COLUMN);
        alterColumn.setTableName("e2e_chain");
        alterColumn.setColumnName("name");
        alterColumn.setNewType(StdSqlType.VARCHAR);
        alterColumn.setNewSize(100);
        alterColumn.setNewNullable(false);
        CreateIndexChange createIndex = new CreateIndexChange();
        createIndex.setId("e2e-ci");
        createIndex.setType(ChangeTypes.CREATE_INDEX);
        createIndex.setName("idx_e2e_chain_name");
        createIndex.setTableName("e2e_chain");
        createIndex.setColumnNames(new java.util.LinkedHashSet<>(List.of("name")));
        CreateViewChange createView = new CreateViewChange();
        createView.setId("e2e-cv");
        createView.setType(ChangeTypes.CREATE_VIEW);
        createView.setName("e2e_chain_v");
        createView.setSelectSql("SELECT id FROM e2e_chain");
        DropViewChange dropView = new DropViewChange();
        dropView.setId("e2e-dv");
        dropView.setType(ChangeTypes.DROP_VIEW);
        dropView.setName("e2e_chain_v");
        RenameColumnChange renameColumn = renameColumn("e2e-rc", "e2e_chain", "name", "full_name");
        DropColumnChange dropColumn = dropColumn("e2e-dc", "e2e_chain", "email");
        DropIndexChange dropIndex = new DropIndexChange();
        dropIndex.setId("e2e-di");
        dropIndex.setType(ChangeTypes.DROP_INDEX);
        dropIndex.setName("idx_e2e_chain_name");
        dropIndex.setTableName("e2e_chain");
        RenameTableChange renameTable = renameTable("e2e-rt", "e2e_chain", "e2e_chain_new");
        DropTableChange dropTable = dropTable("e2e-dt", "e2e_chain_new");

        MigrationContext context = baseContext(createTable, addColumn, alterColumn, createIndex,
                createView, dropView, renameColumn, dropColumn, dropIndex, renameTable, dropTable);
        MigrationResult result = engine.migrate(context);

        assertEquals(1, result.getRecords().size(), "the migration version executed");
        assertTrue(result.getRecords().get(0).isSuccess(),
                "the chain failed: " + result.getRecords().get(0).getErrorMessage());
        assertEquals(LedgerStates.SUCCEEDED, historyState(), "the ledger reaches SUCCEEDED");
        assertEquals(11L, changeCount(LedgerStates.SUCCEEDED), "every change is recorded as SUCCEEDED");
        // terminal structural state: the whole chain collapsed (table dropped)
        assertEquals("0", singleValue("SELECT count(*) FROM information_schema.tables "
                + "WHERE table_name = 'E2E_CHAIN_NEW'"), "the dropped table is gone");
        assertEquals("0", singleValue("SELECT count(*) FROM information_schema.views "
                + "WHERE table_name = 'E2E_CHAIN_V'"), "the dropped view is gone");
    }

    private static Set<String> dialectNames() {
        Set<String> names = new TreeSet<>();
        io.nop.core.resource.IFile dialectDir = io.nop.core.resource.VirtualFileSystem.instance()
                .getVirtualFile("/nop/dao/dialect");
        for (io.nop.core.resource.IResource resource : dialectDir.getChildren()) {
            String name = resource.getName();
            if (name.endsWith(".dialect.xml")) {
                names.add(name.substring(0, name.length() - ".dialect.xml".length()));
            }
        }
        return names;
    }

    private String renderOnce(MigrationRenderer renderer, DbChangeModel change) {
        try {
            List<MigrationStatement> statements = renderer.render(change, "1.0.0", 0);
            StringBuilder sb = new StringBuilder();
            for (MigrationStatement statement : statements) {
                assertFalse(statement.getKind() == MigrationStatementKind.EQL,
                        "no handler of this work item may produce an Eql statement: " + change.getType());
                sb.append(statement).append('\n');
            }
            return sb.toString();
        } catch (NopException e) {
            // the exception sequence number is not deterministic; the typed
            // error code and its parameters are
            return "ERROR:" + e.getErrorCode() + ':' + e.getParams();
        }
    }

    private Map<String, DbChangeModel> representativeChanges() {
        Map<String, DbChangeModel> changes = new LinkedHashMap<>();
        changes.put(ChangeTypes.CREATE_TABLE, createTable("rep-ct", "rep_ct"));
        changes.put(ChangeTypes.DROP_TABLE, dropTable("rep-dt", "rep_dt"));
        changes.put(ChangeTypes.RENAME_TABLE, renameTable("rep-rt", "rep_old", "rep_new"));
        changes.put(ChangeTypes.RENAME_COLUMN, renameColumn("rep-rc", "rep_t", "old_col", "new_col"));
        changes.put(ChangeTypes.ADD_COLUMN, addColumn("rep-ac", "rep_t", "email"));
        changes.put(ChangeTypes.DROP_COLUMN, dropColumn("rep-dc", "rep_t", "email"));
        AlterColumnChange alter = new AlterColumnChange();
        alter.setId("rep-alt");
        alter.setType(ChangeTypes.ALTER_COLUMN);
        alter.setTableName("rep_t");
        alter.setColumnName("name");
        alter.setNewType(StdSqlType.VARCHAR);
        alter.setNewSize(50);
        changes.put(ChangeTypes.ALTER_COLUMN, alter);
        CreateIndexChange index = new CreateIndexChange();
        index.setId("rep-ci");
        index.setType(ChangeTypes.CREATE_INDEX);
        index.setName("idx_rep");
        index.setTableName("rep_t");
        index.setColumnNames(new java.util.LinkedHashSet<>(List.of("name")));
        changes.put(ChangeTypes.CREATE_INDEX, index);
        DropIndexChange dropIndex = new DropIndexChange();
        dropIndex.setId("rep-di");
        dropIndex.setType(ChangeTypes.DROP_INDEX);
        dropIndex.setName("idx_rep");
        dropIndex.setTableName("rep_t");
        changes.put(ChangeTypes.DROP_INDEX, dropIndex);
        CreateViewChange view = new CreateViewChange();
        view.setId("rep-cv");
        view.setType(ChangeTypes.CREATE_VIEW);
        view.setName("rep_v");
        view.setSelectSql("SELECT id FROM rep_t");
        changes.put(ChangeTypes.CREATE_VIEW, view);
        DropViewChange dropView = new DropViewChange();
        dropView.setId("rep-dv");
        dropView.setType(ChangeTypes.DROP_VIEW);
        dropView.setName("rep_v");
        changes.put(ChangeTypes.DROP_VIEW, dropView);
        SqlChange sql = new SqlChange();
        sql.setId("rep-sql");
        sql.setType(ChangeTypes.SQL);
        sql.setReason("matrix");
        sql.setBody("SELECT 1");
        changes.put(ChangeTypes.SQL, sql);
        InsertDataChange insert = new InsertDataChange();
        insert.setId("rep-in");
        insert.setType(ChangeTypes.INSERT_DATA);
        insert.setTableName("rep_t");
        InsertColumnModel insertColumn = new InsertColumnModel();
        insertColumn.setName("id");
        insertColumn.setValue("1");
        insert.setColumns(List.of(insertColumn));
        changes.put(ChangeTypes.INSERT_DATA, insert);
        UpdateDataChange update = new UpdateDataChange();
        update.setId("rep-up");
        update.setType(ChangeTypes.UPDATE_DATA);
        update.setTableName("rep_t");
        UpdateColumnModel updateColumn = new UpdateColumnModel();
        updateColumn.setName("name");
        updateColumn.setValue("x");
        update.setColumns(List.of(updateColumn));
        update.setWhere("id = 1");
        changes.put(ChangeTypes.UPDATE_DATA, update);
        DeleteDataChange delete = new DeleteDataChange();
        delete.setId("rep-del");
        delete.setType(ChangeTypes.DELETE_DATA);
        delete.setTableName("rep_t");
        delete.setWhere("id = 1");
        changes.put(ChangeTypes.DELETE_DATA, delete);
        CustomChange custom = new CustomChange();
        custom.setId("rep-cc");
        custom.setType(ChangeTypes.CUSTOM_CHANGE);
        custom.setImplementation(evalContext -> null);
        changes.put(ChangeTypes.CUSTOM_CHANGE, custom);
        io.nop.db.migration.model.ScriptChange script = new io.nop.db.migration.model.ScriptChange();
        script.setId("rep-sc");
        script.setType(ChangeTypes.SCRIPT);
        script.setBody(compileXpl("null"));
        changes.put(ChangeTypes.SCRIPT, script);
        EqlChange eql = new EqlChange();
        eql.setId("rep-eql");
        eql.setType(ChangeTypes.EQL);
        eql.setBody("update rep_t set name = 'x'");
        changes.put(ChangeTypes.EQL, eql);
        DbTypeFilterChange filter = new DbTypeFilterChange();
        filter.setId("rep-filter");
        filter.setType(ChangeTypes.DB_TYPE_FILTER);
        filter.setDbTypes(new java.util.LinkedHashSet<>(List.of("h2")));
        SqlChange nested = new SqlChange();
        nested.setId("rep-filter-sql");
        nested.setType(ChangeTypes.SQL);
        nested.setReason("matrix");
        nested.setBody("SELECT 1");
        filter.setChanges(List.of(nested));
        changes.put(ChangeTypes.DB_TYPE_FILTER, filter);
        io.nop.db.migration.model.LoadDataChange load = new io.nop.db.migration.model.LoadDataChange();
        load.setId("rep-load");
        load.setType(ChangeTypes.LOAD_DATA);
        load.setTableName("rep_t");
        load.setFile("nop/db-migration/v3/rep-load-data.csv");
        io.nop.db.migration.model.LoadDataColumnModel loadColumn =
                new io.nop.db.migration.model.LoadDataColumnModel();
        loadColumn.setName("id");
        loadColumn.setType(io.nop.db.migration.LoadDataColumnType.NUMERIC);
        load.setColumns(List.of(loadColumn));
        changes.put(ChangeTypes.LOAD_DATA, load);
        SqlFileChange sqlFile = new SqlFileChange();
        sqlFile.setId("rep-sql-file");
        sqlFile.setType(ChangeTypes.SQL_FILE);
        sqlFile.setPath("nop/db-migration/v3/representative.sql");
        changes.put(ChangeTypes.SQL_FILE, sqlFile);
        return changes;
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private void migrateOk(MigrationContext context) {
        MigrationResult result = engine.migrate(context);
        assertEquals(1, result.getRecords().size());
        assertTrue(result.getRecords().get(0).isSuccess(),
                String.valueOf(result.getRecords().get(0).getErrorMessage()));
        assertEquals(LedgerStates.SUCCEEDED, historyState());
        assertEquals(1L, changeCount(LedgerStates.SUCCEEDED));
    }

    private void assertTypedNonExecutable(MigrationContext context, io.nop.api.core.exceptions.ErrorCode code) {
        NopException error = assertThrows(NopException.class, () -> engine.migrate(context));
        assertEquals(code.getErrorCode(), error.getErrorCode());
        assertEquals(LedgerStates.FAILED, historyState());
        assertEquals(1L, changeCount(LedgerStates.FAILED));
    }

    private void assertModelInvalid(MigrationContext context, io.nop.api.core.exceptions.ErrorCode code) {
        NopException error = assertThrows(NopException.class, () -> engine.migrate(context));
        assertEquals(code.getErrorCode(), error.getErrorCode());
        assertNull(new MigrationHistoryManager(jdbcTemplate, "default").getMigrationByVersion("1.0.0"),
            "a model error is rejected at the command entry, before the seed row");
    }

    private String historyState() {
        return new MigrationHistoryManager(jdbcTemplate, "default")
                .getMigrationByVersion("1.0.0").getState();
    }

    private long changeCount(String state) {
        Long count = jdbcTemplate.findLong(SQL.begin()
                .sql("select count(*) from nop_db_migration_change where version = ? and state = ?",
                        "1.0.0", state).end(), -1L);
        return count == null ? -1L : count;
    }

    private List<String> columnNames(String tableName) {
        List<String> names = new ArrayList<>();
        for (io.nop.dataset.IDataFieldMeta field : jdbcTemplate.getTableMeta("default", tableName).getFieldMetas()) {
            names.add(field.getFieldName().toLowerCase());
        }
        return names;
    }

    private String singleValue(String sql) {
        Object value = jdbcTemplate.findFirst(SQL.begin().append(sql).end());
        return value == null ? null : value.toString();
    }

    private MigrationContext context(DbChangeModel change) {
        MigrationContext context = baseContext(change);
        context.setParseMode(MigrationParseMode.STRICT);
        return context;
    }

    private MigrationContext legacyContext(DbChangeModel change) {
        MigrationContext context = baseContext(change);
        context.setParseMode(MigrationParseMode.LEGACY);
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        return context;
    }

    private MigrationContext allowContext(DbChangeModel change) {
        MigrationContext context = baseContext(change);
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        return context;
    }

    private MigrationContext baseContext(DbChangeModel change) {
        return baseContext(change, new DbChangeModel[0]);
    }

    private MigrationContext baseContext(DbChangeModel first, DbChangeModel... rest) {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace("default");
        context.setInstalledBy("matrix-test");
        // the fixture pre-creates the target table to exercise the change itself
        context.setAllowExisting(true);
        context.setMigrationPaths(new ArrayList<>());
        List<DbChangeModel> changes = new ArrayList<>();
        if (first != null) {
            changes.add(first);
        }
        changes.addAll(List.of(rest));
        context.setMigrations(new ArrayList<>(List.of(migration("1.0.0", changes))));
        return context;
    }

    private static DbMigrationModel migration(String version, List<DbChangeModel> changes) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("matrix " + version);
        migration.setChangeset(new ArrayList<>(changes));
        return migration;
    }

    private static io.nop.core.lang.eval.IEvalAction compileXpl(String source) {
        // mirrors the migration parser: XPL bodies are compiled with unregistered
        // scope variables allowed, so 'sdk' resolves dynamically at runtime
        io.nop.xlang.api.XLangCompileTool tool = XLang.newCompileTool().allowUnregisteredScopeVar(true);
        io.nop.core.reflect.IClassModel sqlClass = io.nop.core.reflect.ReflectionManager.instance()
                .loadClassModel(SQL.class.getName());
        tool.getScope().addImportedClass("SQL",
                new io.nop.xlang.ast.definition.ImportClassDefinition(sqlClass));
        return tool.compileFullExpr(io.nop.api.core.util.SourceLocation.fromPath("matrix.xpl"), source);
    }

    private static CreateTableChange createTable(String id, String tableName) {
        CreateTableChange change = new CreateTableChange();
        change.setId(id);
        change.setType(ChangeTypes.CREATE_TABLE);
        change.setName(tableName);
        ColumnDefinition column = new ColumnDefinition();
        column.setName("id");
        column.setType(StdSqlType.INTEGER);
        column.setPrimaryKey(true);
        column.setNullable(false);
        change.setColumns(List.of(column));
        return change;
    }

    private static DropTableChange dropTable(String id, String tableName) {
        DropTableChange change = new DropTableChange();
        change.setId(id);
        change.setType(ChangeTypes.DROP_TABLE);
        change.setName(tableName);
        return change;
    }

    private static RenameTableChange renameTable(String id, String oldName, String newName) {
        RenameTableChange change = new RenameTableChange();
        change.setId(id);
        change.setType(ChangeTypes.RENAME_TABLE);
        change.setOldTableName(oldName);
        change.setNewTableName(newName);
        return change;
    }

    private static RenameColumnChange renameColumn(String id, String table, String column, String newColumn) {
        RenameColumnChange change = new RenameColumnChange();
        change.setId(id);
        change.setType(ChangeTypes.RENAME_COLUMN);
        change.setTableName(table);
        change.setColumnName(column);
        change.setNewColumnName(newColumn);
        return change;
    }

    private static AddColumnChange addColumn(String id, String table, String column) {
        AddColumnChange change = new AddColumnChange();
        change.setId(id);
        change.setType(ChangeTypes.ADD_COLUMN);
        change.setTableName(table);
        ColumnDefinition definition = new ColumnDefinition();
        definition.setName(column);
        definition.setType(StdSqlType.VARCHAR);
        definition.setSize(50);
        definition.setNullable(true);
        change.setColumns(List.of(definition));
        return change;
    }

    private static DropColumnChange dropColumn(String id, String table, String column) {
        DropColumnChange change = new DropColumnChange();
        change.setId(id);
        change.setType(ChangeTypes.DROP_COLUMN);
        change.setTableName(table);
        change.setColumnName(column);
        return change;
    }
}
