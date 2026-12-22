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
import io.nop.core.resource.component.AbstractComponentModel;
import io.nop.dao.DaoErrors;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dataset.impl.BaseDataSetMeta;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.DbMigrationErrors;
import io.nop.db.migration.api.Atomicity;
import io.nop.db.migration.api.BeforeImageRequirement;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.api.ChangeDeclarations;
import io.nop.db.migration.api.GuardEvaluationContext;
import io.nop.db.migration.api.GuardKind;
import io.nop.db.migration.api.GuardOutcome;
import io.nop.db.migration.api.GuardResult;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.MigrationRenderContext;
import io.nop.db.migration.api.RenderOutcome;
import io.nop.db.migration.api.ReplayClass;
import io.nop.db.migration.api.Reversibility;
import io.nop.db.migration.model.AddColumnChange;
import io.nop.db.migration.model.AlterColumnChange;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateIndexChange;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.CreateViewChange;
import io.nop.db.migration.model.CustomChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbTypeFilterChange;
import io.nop.db.migration.model.DeleteDataChange;
import io.nop.db.migration.model.DropColumnChange;
import io.nop.db.migration.model.DropIndexChange;
import io.nop.db.migration.model.DropTableChange;
import io.nop.db.migration.model.DropViewChange;
import io.nop.db.migration.model.EqlChange;
import io.nop.db.migration.model.InsertDataChange;
import io.nop.db.migration.model.RenameColumnChange;
import io.nop.db.migration.model.RenameTableChange;
import io.nop.db.migration.model.SqlChange;
import io.nop.db.migration.model.UpdateDataChange;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guard evaluation (D5): the four values per change type on H2, the
 * {@code guardKind=NONE} types that are never evaluated, the three error kinds of F7 and
 * the source-scan proof that no guard writes its own metadata query.
 */
class TestChangeGuards extends AbstractMigrationTestCase {

    private static final String QS = "default";

    // ------------------------------------------------------------------
    // per-type guard matrix
    // ------------------------------------------------------------------

    @Test
    void testCreateTableGuard() {
        executeSql("CREATE TABLE t_ct (id VARCHAR(36), n INT)");
        assertResult(GuardResult.SATISFIED, evaluate(createTable("ct-1", "t_ct",
                column("id", StdSqlType.VARCHAR), column("n", StdSqlType.INTEGER))));

        GuardOutcome differentType = evaluate(createTable("ct-2", "t_ct",
                column("id", StdSqlType.INTEGER), column("n", StdSqlType.INTEGER)));
        assertResult(GuardResult.CONFLICT, differentType);
        assertNotNull(differentType.getExpected());
        assertNotNull(differentType.getActual());

        executeSql("CREATE TABLE t_ct_extra (id VARCHAR(36), n INT, extra INT)");
        assertResult(GuardResult.CONFLICT, evaluate(createTable("ct-3", "t_ct_extra",
                column("id", StdSqlType.VARCHAR), column("n", StdSqlType.INTEGER))),
                "an existing table with more columns than declared is not provably equivalent");

        assertResult(GuardResult.UNSATISFIED, evaluate(createTable("ct-4", "t_ct_absent",
                column("id", StdSqlType.VARCHAR))));
    }

    @Test
    void testDropTableGuard() {
        executeSql("CREATE TABLE t_dt (id INT)");
        assertResult(GuardResult.UNSATISFIED, evaluate(dropTable("dt-1", "t_dt")),
                "an existing table still needs the drop");
        assertResult(GuardResult.SATISFIED, evaluate(dropTable("dt-2", "t_dt_absent")),
                "an absent table means the drop is already satisfied");
    }

    @Test
    void testAddColumnGuard() {
        executeSql("CREATE TABLE t_ac (id INT, c1 INT)");
        assertResult(GuardResult.CONFLICT, evaluate(addColumn("ac-1", "t_ac", "c1")),
                "an existing column is never assumed equivalent (nullable/default are not comparable)");
        assertResult(GuardResult.UNSATISFIED, evaluate(addColumn("ac-2", "t_ac", "c2")));
    }

    @Test
    void testDropColumnGuard() {
        executeSql("CREATE TABLE t_dc (id INT, c1 INT)");
        assertResult(GuardResult.UNSATISFIED, evaluate(dropColumn("dc-1", "t_dc", "c1")));
        assertResult(GuardResult.SATISFIED, evaluate(dropColumn("dc-2", "t_dc", "c_absent")));
    }

    @Test
    void testCreateAndDropIndexGuard() {
        executeSql("CREATE TABLE t_idx (id INT)");
        executeSql("CREATE INDEX idx_t_idx ON t_idx (id)");

        assertResult(GuardResult.CONFLICT, evaluate(createIndex("ci-1", "idx_t_idx", "t_idx")));
        assertResult(GuardResult.UNSATISFIED, evaluate(createIndex("ci-2", "idx_absent", "t_idx")));

        assertResult(GuardResult.UNSATISFIED, evaluate(dropIndex("di-1", "idx_t_idx", "t_idx")));
        assertResult(GuardResult.SATISFIED, evaluate(dropIndex("di-2", "idx_absent", "t_idx")));
    }

    @Test
    void testDropIndexWithoutTableNameIsUnknownNotSatisfied() {
        GuardOutcome outcome = evaluate(dropIndex("di-3", "idx_absent", null));
        assertResult(GuardResult.UNKNOWN, outcome);
        assertTrue(outcome.getActual().contains("tableName"), outcome.getActual());
    }

    @Test
    void testCreateAndDropViewGuard() {
        executeSql("CREATE VIEW v_guard AS SELECT 1 AS x");

        assertResult(GuardResult.CONFLICT, evaluate(createView("cv-1", "v_guard")));
        assertResult(GuardResult.UNSATISFIED, evaluate(createView("cv-2", "v_absent")));

        assertResult(GuardResult.UNSATISFIED, evaluate(dropView("dv-1", "v_guard")));
        assertResult(GuardResult.SATISFIED, evaluate(dropView("dv-2", "v_absent")));
    }

    @Test
    void testRenameTableFourQuadrants() {
        executeSql("CREATE TABLE t_old (id INT)");
        executeSql("CREATE TABLE t_new (id INT)");

        assertResult(GuardResult.UNSATISFIED, evaluate(renameTable("rt-1", "t_old", "t_target")));
        assertResult(GuardResult.SATISFIED, evaluate(renameTable("rt-2", "t_source", "t_new")));
        assertResult(GuardResult.CONFLICT, evaluate(renameTable("rt-3", "t_old", "t_new")));
        assertResult(GuardResult.CONFLICT, evaluate(renameTable("rt-4", "t_none_a", "t_none_b")),
                "neither object present is contradictory, not 'already done'");
    }

    @Test
    void testRenameColumnFourQuadrants() {
        executeSql("CREATE TABLE t_rc (old_col INT, new_col INT)");

        assertResult(GuardResult.UNSATISFIED, evaluate(renameColumn("rc-1", "t_rc", "old_col", "target_col")));
        assertResult(GuardResult.SATISFIED, evaluate(renameColumn("rc-2", "t_rc", "source_col", "new_col")));
        assertResult(GuardResult.CONFLICT, evaluate(renameColumn("rc-3", "t_rc", "old_col", "new_col")));
        assertResult(GuardResult.CONFLICT, evaluate(renameColumn("rc-4", "t_rc", "none_a", "none_b")));
    }

    @Test
    void testNoneGuardTypesAreNeverEvaluated() throws Exception {
        IJdbcTemplate mustNotBeUsed = proxyTemplate((proxy, method, args) -> {
            throw new AssertionError("a guardKind=NONE change must not touch the database: " + method.getName());
        });

        Map<String, DbChangeModel> changes = new LinkedHashMap<>();
        changes.put(ChangeTypes.ALTER_COLUMN, typed(new AlterColumnChange(), "alterColumn", "none-1"));
        changes.put(ChangeTypes.SQL, typed(new SqlChange(), "sql", "none-2"));
        changes.put(ChangeTypes.INSERT_DATA, typed(new InsertDataChange(), "insertData", "none-3"));
        changes.put(ChangeTypes.UPDATE_DATA, typed(new UpdateDataChange(), "updateData", "none-4"));
        changes.put(ChangeTypes.DELETE_DATA, typed(new DeleteDataChange(), "deleteData", "none-5"));
        changes.put(ChangeTypes.CUSTOM_CHANGE, typed(new CustomChange(), "customChange", "none-6"));
        changes.put(ChangeTypes.EQL, typed(new EqlChange(), "eql", "none-7"));
        changes.put(ChangeTypes.DB_TYPE_FILTER, typed(new DbTypeFilterChange(), "dbTypeFilter", "none-8"));

        for (Map.Entry<String, DbChangeModel> entry : changes.entrySet()) {
            IMigrationChangeHandler handler = handler(entry.getKey());
            assertEquals(GuardKind.NONE, handler.getDeclarations().getGuardKind(), entry.getKey());
            assertNull(MigrationGuardEvaluator.evaluate(handler, entry.getValue(), guardContext(mustNotBeUsed)),
                    entry.getKey() + ": no guard exists, so nothing is evaluated and nothing defaults to SATISFIED");
        }
    }

    @Test
    void testEveryExistsHandlerImplementsTheGuardAndNoNoneHandlerDoes() throws Exception {
        MigrationHandlerRegistry registry = new MigrationEngine().getHandlerRegistry();
        for (String changeType : ChangeTypes.ALL) {
            IMigrationChangeHandler handler = registry.get(changeType);
            boolean declared = handler.getDeclarations().getGuardKind() == GuardKind.EXISTS;
            boolean implemented = handler.getClass()
                    .getMethod("evaluateGuard", DbChangeModel.class, GuardEvaluationContext.class)
                    .getDeclaringClass() != IMigrationChangeHandler.class;
            assertEquals(declared, implemented, changeType
                    + ": exactly the EXISTS handlers implement the guard (no hollow declaration,"
                    + " no undeclared guard)");
        }
    }

    @Test
    void testMalformedGuardAnswersAreTypedErrors() {
        IMigrationChangeHandler nullOutcome = fixedHandler(GuardKind.EXISTS, (change, context) -> null);
        NopException noOutcome = assertThrows(NopException.class,
                () -> MigrationGuardEvaluator.evaluate(nullOutcome, createTable("bad-1", "t", column("id",
                        StdSqlType.VARCHAR)), guardContext(jdbcTemplate)));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_INVALID_HANDLER_DECLARATION.getErrorCode(),
                noOutcome.getErrorCode());

        // a CONFLICT without expected/actual can not even be constructed
        assertThrows(IllegalArgumentException.class, () -> GuardOutcome.conflict("", "actual"));
        assertThrows(IllegalArgumentException.class, () -> GuardOutcome.conflict("expected", null));
    }

    // ------------------------------------------------------------------
    // F7: the three error kinds
    // ------------------------------------------------------------------

    @Test
    void testUnsupportedInterfaceIsUnknown() {
        IJdbcTemplate unsupported = proxyTemplate((proxy, method, args) -> {
            if (method.getName().equals("existsTable")) {
                throw new UnsupportedOperationException("not supported by this dialect");
            }
            return invoke(method, args);
        });

        assertResult(GuardResult.UNKNOWN, evaluate(dropTable("u-1", "t_any"), unsupported));
    }

    @Test
    void testInsufficientMetadataWithoutExceptionIsConflict() {
        IJdbcTemplate emptyMeta = proxyTemplate((proxy, method, args) -> {
            if (method.getName().equals("existsTable")) {
                return true;
            }
            if (method.getName().equals("getTableMeta")) {
                return new BaseDataSetMeta(List.of());
            }
            return invoke(method, args);
        });

        GuardOutcome outcome = evaluate(createTable("m-1", "t_any", column("id", StdSqlType.VARCHAR)), emptyMeta);
        assertResult(GuardResult.CONFLICT, outcome);
        assertNotNull(outcome.getExpected());
        assertNotNull(outcome.getActual());
    }

    @Test
    void testDatabaseErrorPropagatesUnchangedAndIsNeverConflict() {
        NopException failure = new NopException(DaoErrors.ERR_DAO_UNKNOWN_QUERY_SPACE);
        IJdbcTemplate failing = proxyTemplate((proxy, method, args) -> {
            if (method.getName().equals("existsTable")) {
                throw failure;
            }
            return invoke(method, args);
        });

        NopException thrown = assertThrows(NopException.class, () -> evaluate(dropTable("e-1", "t_any"), failing));
        assertSame(failure, thrown,
                "a database/permission error is propagated unchanged, never translated into a guard result");
        assertEquals(DaoErrors.ERR_DAO_UNKNOWN_QUERY_SPACE.getErrorCode(), thrown.getErrorCode());
    }

    // ------------------------------------------------------------------
    // source scan: no hand-written metadata query
    // ------------------------------------------------------------------

    /**
     * Pre-existing hand-written metadata queries of the precondition framework. They are not
     * part of the guard surface and their v2 rework belongs to the precondition work item; the
     * guard code (and every other main source) must not add another one.
     */
    private static final java.util.Set<String> PRE_EXISTING_PRECONDITION_QUERIES = java.util.Set.of(
            "TableExistsChecker.java", "ForeignKeyExistsChecker.java", "ColumnExistsChecker.java");

    @Test
    void testNoInformationSchemaOrDatabaseMetaDataInMainSources() throws IOException {
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(TestZeroBareJdbcSourceScan.realSourceRoot())) {
            for (Path file : files.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".java"))
                    .collect(Collectors.toList())) {
                String source = Files.readString(file, StandardCharsets.UTF_8);
                boolean precondition = PRE_EXISTING_PRECONDITION_QUERIES.contains(file.getFileName().toString());
                if (source.contains("INFORMATION_SCHEMA") && !precondition) {
                    offenders.add(file.getFileName() + ": INFORMATION_SCHEMA");
                }
                if (source.contains("DatabaseMetaData")) {
                    offenders.add(file.getFileName() + ": DatabaseMetaData");
                }
            }
        }
        assertTrue(offenders.isEmpty(),
                "guards must only use IJdbcTemplate.exists*/getTableMeta (the precondition framework's "
                        + "pre-existing queries are excluded, their rework is out of scope): " + offenders);
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private GuardOutcome evaluate(DbChangeModel change) {
        return evaluate(change, jdbcTemplate);
    }

    private GuardOutcome evaluate(DbChangeModel change, IJdbcTemplate template) {
        return MigrationGuardEvaluator.evaluate(handler(change.getType()), change, guardContext(template));
    }

    private GuardEvaluationContext guardContext(IJdbcTemplate template) {
        return new GuardEvaluationContext(template, QS, "1.0.0", "change-1", "any");
    }

    private IMigrationChangeHandler handler(String changeType) {
        IMigrationChangeHandler handler = new MigrationEngine().getHandlerRegistry().get(changeType);
        assertNotNull(handler, changeType);
        return handler;
    }

    private interface GuardAnswer {
        GuardOutcome answer(DbChangeModel change, GuardEvaluationContext context);
    }

    private static IMigrationChangeHandler fixedHandler(GuardKind guardKind, GuardAnswer answer) {
        return new IMigrationChangeHandler() {
            @Override
            public String getChangeType() {
                return "guardTest";
            }

            @Override
            public Class<? extends AbstractComponentModel> getChangeModelClass() {
                return DbChangeModel.class;
            }

            @Override
            public ChangeDeclarations getDeclarations() {
                return new ChangeDeclarations(guardKind, ReplayClass.GUARDED,
                        Atomicity.SINGLE_STATEMENT, Reversibility.IMPOSSIBLE, null,
                        BeforeImageRequirement.NONE);
            }

            @Override
            public void validate(DbChangeModel change, MigrationRenderContext context) {
            }

            @Override
            public RenderOutcome render(DbChangeModel change, MigrationRenderContext context) {
                return RenderOutcome.empty("test handler");
            }

            @Override
            public GuardOutcome evaluateGuard(DbChangeModel change, GuardEvaluationContext context) {
                return answer.answer(change, context);
            }
        };
    }

    private static void assertResult(GuardResult expected, GuardOutcome outcome) {
        assertResult(expected, outcome, null);
    }

    private static void assertResult(GuardResult expected, GuardOutcome outcome, String message) {
        assertNotNull(outcome, "expected a guard outcome");
        assertEquals(expected, outcome.getResult(),
                message == null ? String.valueOf(outcome) : message + ": " + outcome);
    }

    private IJdbcTemplate proxyTemplate(java.lang.reflect.InvocationHandler body) {
        return (IJdbcTemplate) Proxy.newProxyInstance(IJdbcTemplate.class.getClassLoader(),
                new Class<?>[]{IJdbcTemplate.class}, body);
    }

    private Object invoke(java.lang.reflect.Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(jdbcTemplate, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private static <T extends DbChangeModel> T typed(T change, String type, String id) {
        change.setType(type);
        change.setId(id);
        return change;
    }

    private static ColumnDefinition column(String name, StdSqlType type) {
        ColumnDefinition column = new ColumnDefinition();
        column.setName(name);
        column.setType(type);
        return column;
    }

    private static CreateTableChange createTable(String id, String tableName, ColumnDefinition... columns) {
        CreateTableChange change = new CreateTableChange();
        change.setId(id);
        change.setType(ChangeTypes.CREATE_TABLE);
        change.setName(tableName);
        change.setColumns(List.of(columns));
        return change;
    }

    private static DropTableChange dropTable(String id, String tableName) {
        DropTableChange change = new DropTableChange();
        change.setId(id);
        change.setType(ChangeTypes.DROP_TABLE);
        change.setName(tableName);
        return change;
    }

    private static AddColumnChange addColumn(String id, String tableName, String columnName) {
        AddColumnChange change = new AddColumnChange();
        change.setId(id);
        change.setType(ChangeTypes.ADD_COLUMN);
        change.setTableName(tableName);
        change.setColumns(List.of(column(columnName, StdSqlType.VARCHAR)));
        return change;
    }

    private static DropColumnChange dropColumn(String id, String tableName, String columnName) {
        DropColumnChange change = new DropColumnChange();
        change.setId(id);
        change.setType(ChangeTypes.DROP_COLUMN);
        change.setTableName(tableName);
        change.setColumnName(columnName);
        return change;
    }

    private static CreateIndexChange createIndex(String id, String indexName, String tableName) {
        CreateIndexChange change = new CreateIndexChange();
        change.setId(id);
        change.setType(ChangeTypes.CREATE_INDEX);
        change.setName(indexName);
        change.setTableName(tableName);
        change.setColumnNames(java.util.Set.of("id"));
        return change;
    }

    private static DropIndexChange dropIndex(String id, String indexName, String tableName) {
        DropIndexChange change = new DropIndexChange();
        change.setId(id);
        change.setType(ChangeTypes.DROP_INDEX);
        change.setName(indexName);
        change.setTableName(tableName);
        return change;
    }

    private static CreateViewChange createView(String id, String viewName) {
        CreateViewChange change = new CreateViewChange();
        change.setId(id);
        change.setType(ChangeTypes.CREATE_VIEW);
        change.setName(viewName);
        change.setSelectSql("SELECT 1 AS x");
        return change;
    }

    private static DropViewChange dropView(String id, String viewName) {
        DropViewChange change = new DropViewChange();
        change.setId(id);
        change.setType(ChangeTypes.DROP_VIEW);
        change.setName(viewName);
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

    private static RenameColumnChange renameColumn(String id, String tableName, String columnName,
                                                   String newColumnName) {
        RenameColumnChange change = new RenameColumnChange();
        change.setId(id);
        change.setType(ChangeTypes.RENAME_COLUMN);
        change.setTableName(tableName);
        change.setColumnName(columnName);
        change.setNewColumnName(newColumnName);
        return change;
    }
}
