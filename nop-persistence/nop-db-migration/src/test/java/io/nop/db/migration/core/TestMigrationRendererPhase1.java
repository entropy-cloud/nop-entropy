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
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.api.Atomicity;
import io.nop.db.migration.api.BeforeImageRequirement;
import io.nop.db.migration.api.ChangeDeclarations;
import io.nop.db.migration.api.DdlKind;
import io.nop.db.migration.api.DdlStatement;
import io.nop.db.migration.api.DmlStatement;
import io.nop.db.migration.api.EscapeHatchSource;
import io.nop.db.migration.api.EscapeHatchStatement;
import io.nop.db.migration.api.GuardKind;
import io.nop.db.migration.api.MigrationStatement;
import io.nop.db.migration.api.MigrationStatementKind;
import io.nop.db.migration.api.ReplayClass;
import io.nop.db.migration.api.Reversibility;
import io.nop.db.migration.model.AddColumnChange;
import io.nop.db.migration.model.AlterColumnChange;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.CustomChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbTypeFilterChange;
import io.nop.db.migration.model.EqlChange;
import io.nop.db.migration.model.InsertColumnModel;
import io.nop.db.migration.model.InsertDataChange;
import io.nop.db.migration.model.RenameTableChange;
import io.nop.db.migration.model.SqlChange;
import io.nop.db.migration.render.MigrationRenderer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Set;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_EMPTY_STATEMENT;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_HANDLER_CLASS_MISMATCH;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_INVALID_DEFAULT_VALUE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The renderer facade (D2/D11): one entry, ordered statements, determinism,
 * identity, empty-list rules and no static dialect state.
 */
class TestMigrationRendererPhase1 extends AbstractMigrationTestCase {

    private MigrationEngine engine;
    private MigrationRenderer renderer;

    @BeforeEach
    @Override
    protected void setUp() throws Exception {
        super.setUp();
        engine = new MigrationEngine();
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace("default");
        // the sql escape hatch is used explicitly by several tests below
        context.setSqlEscapeHatchPolicy(io.nop.db.migration.SqlEscapeHatchPolicy.ALLOW);
        renderer = new MigrationRenderer(engine.getHandlerRegistry(), context, dialect);
    }

    @Test
    void testRendererHasNoStaticDialectState() {
        for (Field field : MigrationRenderer.class.getDeclaredFields()) {
            assertFalse(Modifier.isStatic(field.getModifiers()),
                    "renderer state must be per instance, not static: " + field.getName());
        }
    }

    @Test
    void testDeterministicRenderingTextAndParameterOrder() {
        // WI23 D1: customChange renders only through the LEGACY compatibility mode
        for (DbChangeModel change : List.of(createTable("ct-1"), addColumn("ac-1"),
                renameTable("rt-1"), insertData("in-1"), sql("sql-1"))) {
            List<MigrationStatement> first = renderer.render(change, "1.0.0", 0);
            List<MigrationStatement> second = renderer.render(change, "1.0.0", 0);
            assertEquals(describe(first), describe(second),
                    "rendering must be deterministic for " + change.getType());
        }
    }

    @Test
    void testNativeAndTransitionalKinds() {
        assertKinds(createTable("ct-1"), MigrationStatementKind.DDL);
        assertKinds(addColumn("ac-1"), MigrationStatementKind.DDL);
        assertKinds(renameTable("rt-1"), MigrationStatementKind.DDL);
        assertKinds(insertData("in-1"), MigrationStatementKind.DML);
        assertKinds(sql("sql-1"), MigrationStatementKind.ESCAPE_HATCH);
        assertKindsLegacy(customChange("cc-1"), MigrationStatementKind.ESCAPE_HATCH);
    }

    @Test
    void testDdlKeepsTopLevelIdentity() {
        List<MigrationStatement> statements = renderer.render(createTable("ct-identity"), "2.3.4", 5);

        assertEquals(1, statements.size());
        DdlStatement ddl = (DdlStatement) statements.get(0);
        assertEquals("ct-identity", ddl.getChangeId());
        assertEquals("2.3.4", ddl.getVersion());
        assertEquals(5, ddl.getChangeOrder());
        assertEquals(DdlKind.CREATE_TABLE, ddl.getDdlKind());
    }

    /**
     * 2678 WI16 Phase 1 / D1③：legacy 裸缺省值经 live 渲染路径（MigrationDdlAdapter
     * → xlib）原样透传——原 db-migration 死代码 renderDefaultValue 专属测试的等价语义迁移。
     */
    @Test
    void testLegacyRawDefaultIsPassedThroughUnchanged() {
        CreateTableChange change = createTable("ct-raw-default");
        change.getColumns().get(0).setDefaultValue("'x'");

        List<MigrationStatement> statements = renderer.render(change, "1.0.0", 0);

        String sql = ((DdlStatement) statements.get(0)).getSql();
        assertTrue(sql.contains("'x'"), "legacy raw default must pass through unchanged: " + sql);
    }

    /**
     * 2678 WI16 Phase 1 / D1③：legacy 裸缺省值的注入防护经 live 渲染路径类型化失败。
     */
    @Test
    void testInvalidLegacyRawDefaultIsRejectedTyped() {
        CreateTableChange change = createTable("ct-bad-default");
        change.getColumns().get(0).setDefaultValue("1; drop table t");

        NopException e = assertThrows(NopException.class, () -> renderer.render(change, "1.0.0", 0));
        assertEquals(ERR_DB_MIGRATION_INVALID_DEFAULT_VALUE.getErrorCode(), e.getErrorCode());
    }

    /**
     * 2678 WI16 Phase 1 / D1③：alterColumn 的新缺省值走同一 live 渲染路径，
     * 经方言字面量方法输出（原死代码 renderNewDefaultValue 的等价语义）。
     */
    @Test
    void testAlterColumnTypedNewDefaultRendersDialectLiteral() {
        AlterColumnChange change = new AlterColumnChange();
        change.setId("ac-new-default");
        change.setType("alterColumn");
        change.setTableName("t_default_probe");
        change.setColumnName("c");
        change.setNewType(StdSqlType.VARCHAR);
        change.setNewDefaultString("x");

        List<MigrationStatement> statements = renderer.render(change, "1.0.0", 0);

        StringBuilder sql = new StringBuilder();
        for (MigrationStatement statement : statements) {
            sql.append(((DdlStatement) statement).getSql()).append('\n');
        }
        assertTrue(sql.toString().contains(dialect.getStringLiteral("x")),
                "typed new default must render via the dialect literal method: " + sql);
    }

    @Test
    void testNestedDbTypeFilterDispatchesThroughTheSameRegistry() {
        // the nested change set is restricted to sql/customChange (D10)
        DbTypeFilterChange filter = dbTypeFilter("filter-1", Set.of("h2"), List.of(sql("nested-sql")));

        List<MigrationStatement> statements = renderer.render(filter, "1.0.0", 2);

        assertEquals(1, statements.size());
        EscapeHatchStatement escape = (EscapeHatchStatement) statements.get(0);
        assertEquals(EscapeHatchSource.SQL, escape.getSource());
        assertEquals("SELECT 1", escape.getPayload());
    }

    @Test
    void testDbTypeFilterRejectsIllegalNestedChangeType() {
        DbTypeFilterChange filter = dbTypeFilter("filter-3", Set.of("h2"), List.of(createTable("nested-ct")));

        NopException error = assertThrows(NopException.class,
                () -> renderer.render(filter, "1.0.0", 0));
        assertEquals("nop.err.db-migration.db-type-filter-nested-change", error.getErrorCode());
    }

    @Test
    void testDialectFilterIsTheOnlyLegalEmptyList() {
        DbTypeFilterChange filtered = dbTypeFilter("filter-2", Set.of("mysql"), List.of(sql("nested-ct")));
        assertTrue(renderer.render(filtered, "1.0.0", 0).isEmpty());

        engine.overrideHandler(new TestHandlers.FixedHandler("createTable",
                new ChangeDeclarations(GuardKind.NONE, ReplayClass.MANUAL, Atomicity.MULTI_STATEMENT,
                        Reversibility.IMPOSSIBLE, null, BeforeImageRequirement.NONE)));
        NopException error = assertThrows(NopException.class,
                () -> renderer.render(createTable("ct-2"), "1.0.0", 0));
        assertEquals(ERR_DB_MIGRATION_EMPTY_STATEMENT.getErrorCode(), error.getErrorCode());
    }

    @Test
    void testHandlerModelClassMismatchIsTyped() {
        engine.overrideHandler(new TestHandlers.WrongModelHandler("createTable",
                io.nop.db.migration.model.RenameTableChange.class));

        NopException error = assertThrows(NopException.class,
                () -> renderer.render(createTable("ct-3"), "1.0.0", 0));
        assertEquals(ERR_DB_MIGRATION_HANDLER_CLASS_MISMATCH.getErrorCode(), error.getErrorCode());
    }

    @Test
    void testEqlChangeWithoutOrmRuntimeFailsTypedAtRender() {
        EqlChange change = new EqlChange();
        change.setId("eql-1");
        change.setType(EqlChange.CHANGE_TYPE);
        change.setBody("update t set a = 1");

        // WI18 D4: the render (plan) seam is where the ORM runtime requirement
        // is enforced - the same typed rejection as the eqlCheck preflight
        NopException error = assertThrows(NopException.class,
                () -> renderer.render(change, "1.0.0", 0));
        assertEquals(ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE.getErrorCode(), error.getErrorCode());
    }

    @Test
    void testDataChangeIsDmlWithUnsafeLegacyWhere() {
        InsertDataChange insert = insertData("in-2");
        DmlStatement dml = (DmlStatement) renderer.render(insert, "1.0.0", 0).get(0);
        assertEquals("in-2", dml.getChangeId());
        assertFalse(dml.isUnsafeLegacyWhere());

        // strict mode: a <where> is EQL and is not executable in this work item
        io.nop.db.migration.model.UpdateDataChange update = new io.nop.db.migration.model.UpdateDataChange();
        update.setId("up-1");
        update.setType("updateData");
        update.setTableName("t_data");
        io.nop.db.migration.model.UpdateColumnModel column = new io.nop.db.migration.model.UpdateColumnModel();
        column.setName("name");
        column.setValue("x");
        update.setColumns(List.of(column));
        update.setWhere("id = 1");
        // WI18 Phase 2: the strict predicate is compiled by the EQL data plane; this
        // harness has no ORM runtime, so the render (plan) rejection is the typed D4 error
        NopException strict = assertThrows(NopException.class,
                () -> renderer.render(update, "1.0.0", 0));
        assertEquals(ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE.getErrorCode(), strict.getErrorCode());

        // legacy mode: the SQL predicate is an unsafe legacy where
        MigrationContext legacyContext = new MigrationContext();
        legacyContext.setJdbcTemplate(jdbcTemplate);
        legacyContext.setDialect(dialect);
        legacyContext.setQuerySpace("default");
        legacyContext.setParseMode(io.nop.db.migration.MigrationParseMode.LEGACY);
        legacyContext.setSqlEscapeHatchPolicy(io.nop.db.migration.SqlEscapeHatchPolicy.ALLOW);
        MigrationRenderer legacyRenderer = new MigrationRenderer(engine.getHandlerRegistry(),
                legacyContext, dialect);
        DmlStatement updateDml = (DmlStatement) legacyRenderer.render(update, "1.0.0", 0).get(0);
        assertTrue(updateDml.isUnsafeLegacyWhere(), "legacy SQL where must be flagged");
    }

    @Test
    void testStrictWhereMustBeEql() {
        io.nop.db.migration.model.DeleteDataChange delete = new io.nop.db.migration.model.DeleteDataChange();
        delete.setId("del-1");
        delete.setType("deleteData");
        delete.setTableName("t_data");
        delete.setWhere("id in (select id from t where broken(");

        NopException error = assertThrows(NopException.class,
                () -> renderer.render(delete, "1.0.0", 0));
        assertEquals(io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_INVALID_EQL.getErrorCode(),
                error.getErrorCode());
    }

    @Test
    void testSqlEscapeHatchKeepsMultiStatementFlag() {
        SqlChange change = sql("sql-2");
        change.setSplitStatements(true);

        EscapeHatchStatement statement = (EscapeHatchStatement) renderer.render(change, "1.0.0", 0).get(0);
        assertEquals(EscapeHatchSource.SQL, statement.getSource());
        assertTrue(statement.isMultiStatement());
        assertTrue(statement.isUnsafe());
    }

    private void assertKinds(DbChangeModel change, MigrationStatementKind expected) {
        List<MigrationStatement> statements = renderer.render(change, "1.0.0", 0);
        assertFalse(statements.isEmpty());
        for (MigrationStatement statement : statements) {
            assertEquals(expected, statement.getKind(), change.getType());
            assertFalse(statement.getKind() == MigrationStatementKind.EQL,
                    "this work item has no EQL producer: " + change.getType());
        }
    }

    /**
     * WI23 D1: the legacy-form assertion twin of {@link #assertKinds}; customChange
     * renders only under the LEGACY compatibility mode.
     */
    private void assertKindsLegacy(DbChangeModel change, MigrationStatementKind expected) {
        MigrationContext legacyContext = new MigrationContext();
        legacyContext.setJdbcTemplate(jdbcTemplate);
        legacyContext.setDialect(dialect);
        legacyContext.setQuerySpace("default");
        legacyContext.setParseMode(io.nop.db.migration.MigrationParseMode.LEGACY);
        legacyContext.setSqlEscapeHatchPolicy(io.nop.db.migration.SqlEscapeHatchPolicy.ALLOW);
        MigrationRenderer legacyRenderer = new MigrationRenderer(engine.getHandlerRegistry(),
                legacyContext, dialect);
        List<MigrationStatement> statements = legacyRenderer.render(change, "1.0.0", 0);
        assertFalse(statements.isEmpty());
        for (MigrationStatement statement : statements) {
            assertEquals(expected, statement.getKind(), change.getType());
        }
    }

    private static List<String> describe(List<MigrationStatement> statements) {
        return statements.stream().map(statement -> {
            if (statement instanceof DdlStatement) {
                DdlStatement ddl = (DdlStatement) statement;
                return ddl.getKind() + "|" + ddl.getDdlKind() + "|" + ddl.getSql() + "|" + ddl.getParams();
            }
            if (statement instanceof DmlStatement) {
                DmlStatement dml = (DmlStatement) statement;
                return dml.getKind() + "|" + dml.getSql() + "|" + dml.getParams() + "|"
                        + dml.isUnsafeLegacyWhere();
            }
            EscapeHatchStatement escape = (EscapeHatchStatement) statement;
            return escape.getKind() + "|" + escape.getSource() + "|" + escape.getPayload() + "|"
                    + escape.isMultiStatement();
        }).toList();
    }

    private static CreateTableChange createTable(String id) {
        CreateTableChange change = new CreateTableChange();
        change.setId(id);
        change.setType("createTable");
        change.setName("t_render");
        ColumnDefinition column = new ColumnDefinition();
        column.setName("id");
        column.setType(StdSqlType.VARCHAR);
        column.setSize(36);
        column.setPrimaryKey(true);
        column.setNullable(false);
        change.setColumns(List.of(column));
        return change;
    }

    private static AddColumnChange addColumn(String id) {
        AddColumnChange change = new AddColumnChange();
        change.setId(id);
        change.setType("addColumn");
        change.setTableName("t_render");
        ColumnDefinition column = new ColumnDefinition();
        column.setName("email");
        column.setType(StdSqlType.VARCHAR);
        column.setSize(100);
        column.setNullable(true);
        change.setColumns(List.of(column));
        return change;
    }

    private static RenameTableChange renameTable(String id) {
        RenameTableChange change = new RenameTableChange();
        change.setId(id);
        change.setType("renameTable");
        change.setOldTableName("t_render");
        change.setNewTableName("t_render_new");
        return change;
    }

    private static InsertDataChange insertData(String id) {
        InsertDataChange change = new InsertDataChange();
        change.setId(id);
        change.setType("insertData");
        change.setTableName("t_data");
        InsertColumnModel column = new InsertColumnModel();
        column.setName("name");
        column.setValue("x");
        change.setColumns(List.of(column));
        return change;
    }

    private static SqlChange sql(String id) {
        SqlChange change = new SqlChange();
        change.setId(id);
        change.setType("sql");
        change.setReason("test");
        change.setBody("SELECT 1");
        return change;
    }

    private static CustomChange customChange(String id) {
        CustomChange change = new CustomChange();
        change.setId(id);
        change.setType("customChange");
        // XPL is not previewable; rendering only needs an implementation to exist
        change.setImplementation(evalContext -> null);
        return change;
    }

    private static DbTypeFilterChange dbTypeFilter(String id, Set<String> dbTypes,
                                                   List<DbChangeModel> nested) {
        DbTypeFilterChange change = new DbTypeFilterChange();
        change.setId(id);
        change.setType("dbTypeFilter");
        change.setDbTypes(dbTypes);
        change.setChanges(nested);
        return change;
    }
}
