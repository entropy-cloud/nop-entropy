/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.ErrorCode;
import io.nop.api.core.exceptions.NopException;
import io.nop.commons.type.StdSqlType;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.api.ChangeTypes;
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
import io.nop.db.migration.render.MigrationRenderer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CHANGE_FIELD_REQUIRED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CUSTOM_CHANGE_FORBIDDEN_IN_STRICT;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_INVALID_EQL;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SOURCE_FILE_PATH_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_DIALECT_UNSUPPORTED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_VIEW_BODY_CONFLICT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * No silent no-op (Minimum Rules #24): every change type with a missing
 * required field or an empty statement path fails with a typed error instead of
 * returning silently.
 */
class TestNoSilentNoOp extends AbstractMigrationTestCase {

    private MigrationRenderer renderer;

    @BeforeEach
    @Override
    protected void setUp() throws Exception {
        super.setUp();
        MigrationEngine engine = new MigrationEngine();
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace("default");
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        renderer = new MigrationRenderer(engine.getHandlerRegistry(), context, dialect);
    }

    @Test
    void testEveryChangeTypeFailsTypedOnItsEmptyRequiredField() {
        Map<String, DbChangeModel> changes = new LinkedHashMap<>();
        changes.put(ChangeTypes.CREATE_TABLE, createTable());
        changes.put(ChangeTypes.DROP_TABLE, dropTable());
        changes.put(ChangeTypes.RENAME_TABLE, renameTable());
        changes.put(ChangeTypes.RENAME_COLUMN, renameColumn());
        changes.put(ChangeTypes.ADD_COLUMN, addColumn());
        changes.put(ChangeTypes.DROP_COLUMN, dropColumn());
        changes.put(ChangeTypes.ALTER_COLUMN, alterColumn());
        changes.put(ChangeTypes.CREATE_INDEX, createIndex());
        changes.put(ChangeTypes.DROP_INDEX, dropIndex());
        changes.put(ChangeTypes.CREATE_VIEW, createView());
        changes.put(ChangeTypes.DROP_VIEW, dropView());
        changes.put(ChangeTypes.SQL, sql());
        changes.put(ChangeTypes.INSERT_DATA, insertData());
        changes.put(ChangeTypes.UPDATE_DATA, updateData());
        changes.put(ChangeTypes.DELETE_DATA, deleteData());
        changes.put(ChangeTypes.CUSTOM_CHANGE, customChange());
        changes.put(ChangeTypes.SCRIPT, script());
        changes.put(ChangeTypes.EQL, eql());
        changes.put(ChangeTypes.DB_TYPE_FILTER, dbTypeFilter());
        changes.put(ChangeTypes.LOAD_DATA, loadData());
        changes.put(ChangeTypes.SQL_FILE, sqlFile());

        Map<String, ErrorCode> expected = new LinkedHashMap<>();
        expected.put(ChangeTypes.CREATE_TABLE, ERR_DB_MIGRATION_CHANGE_FIELD_REQUIRED);
        expected.put(ChangeTypes.DROP_TABLE, ERR_DB_MIGRATION_CHANGE_FIELD_REQUIRED);
        expected.put(ChangeTypes.RENAME_TABLE, ERR_DB_MIGRATION_CHANGE_FIELD_REQUIRED);
        expected.put(ChangeTypes.RENAME_COLUMN, ERR_DB_MIGRATION_CHANGE_FIELD_REQUIRED);
        expected.put(ChangeTypes.ADD_COLUMN, ERR_DB_MIGRATION_CHANGE_FIELD_REQUIRED);
        expected.put(ChangeTypes.DROP_COLUMN, ERR_DB_MIGRATION_CHANGE_FIELD_REQUIRED);
        expected.put(ChangeTypes.ALTER_COLUMN, ERR_DB_MIGRATION_CHANGE_FIELD_REQUIRED);
        expected.put(ChangeTypes.CREATE_INDEX, ERR_DB_MIGRATION_CHANGE_FIELD_REQUIRED);
        expected.put(ChangeTypes.DROP_INDEX, ERR_DB_MIGRATION_CHANGE_FIELD_REQUIRED);
        expected.put(ChangeTypes.CREATE_VIEW, ERR_DB_MIGRATION_CHANGE_FIELD_REQUIRED);
        expected.put(ChangeTypes.DROP_VIEW, ERR_DB_MIGRATION_CHANGE_FIELD_REQUIRED);
        expected.put(ChangeTypes.SQL, ERR_DB_MIGRATION_DIALECT_UNSUPPORTED);
        expected.put(ChangeTypes.INSERT_DATA, ERR_DB_MIGRATION_CHANGE_FIELD_REQUIRED);
        expected.put(ChangeTypes.UPDATE_DATA, ERR_DB_MIGRATION_CHANGE_FIELD_REQUIRED);
        expected.put(ChangeTypes.DELETE_DATA, ERR_DB_MIGRATION_CHANGE_FIELD_REQUIRED);
        // WI23 D1: the STRICT render context rejects the legacy form before the
        // implementation check runs
        expected.put(ChangeTypes.CUSTOM_CHANGE, ERR_DB_MIGRATION_CUSTOM_CHANGE_FORBIDDEN_IN_STRICT);
        expected.put(ChangeTypes.SCRIPT, ERR_DB_MIGRATION_CHANGE_FIELD_REQUIRED);
        expected.put(ChangeTypes.EQL, ERR_DB_MIGRATION_INVALID_EQL);
        expected.put(ChangeTypes.DB_TYPE_FILTER, ERR_DB_MIGRATION_CHANGE_FIELD_REQUIRED);
        expected.put(ChangeTypes.LOAD_DATA, ERR_DB_MIGRATION_CHANGE_FIELD_REQUIRED);
        expected.put(ChangeTypes.SQL_FILE, ERR_DB_MIGRATION_SOURCE_FILE_PATH_INVALID);

        assertEquals(ChangeTypes.ALL, changes.keySet());
        for (Map.Entry<String, DbChangeModel> entry : changes.entrySet()) {
            String changeType = entry.getKey();
            NopException error = assertThrows(NopException.class,
                    () -> renderer.render(entry.getValue(), "1.0.0", 0), changeType);
            assertEquals(expected.get(changeType).getErrorCode(), error.getErrorCode(), changeType);
        }
    }

    @Test
    void testViewWithoutBodyOrSelectSqlIsTypedConflict() {
        CreateViewChange view = new CreateViewChange();
        view.setId("no-body");
        view.setType(ChangeTypes.CREATE_VIEW);
        view.setName("v_no_body");

        NopException error = assertThrows(NopException.class, () -> renderer.render(view, "1.0.0", 0));

        assertEquals(ERR_DB_MIGRATION_VIEW_BODY_CONFLICT.getErrorCode(), error.getErrorCode());
    }

    private static io.nop.db.migration.model.LoadDataChange loadData() {
        io.nop.db.migration.model.LoadDataChange change = new io.nop.db.migration.model.LoadDataChange();
        change.setId("noop-loadData");
        change.setType(ChangeTypes.LOAD_DATA);
        return change;
    }

    private static io.nop.db.migration.model.SqlFileChange sqlFile() {
        io.nop.db.migration.model.SqlFileChange change = new io.nop.db.migration.model.SqlFileChange();
        change.setId("noop-sqlFile");
        change.setType(ChangeTypes.SQL_FILE);
        change.setPath("");
        return change;
    }

    private static CreateTableChange createTable() {
        CreateTableChange change = new CreateTableChange();
        change.setId("noop-createTable");
        change.setType(ChangeTypes.CREATE_TABLE);
        return change;
    }

    private static DropTableChange dropTable() {
        DropTableChange change = new DropTableChange();
        change.setId("noop-dropTable");
        change.setType(ChangeTypes.DROP_TABLE);
        return change;
    }

    private static RenameTableChange renameTable() {
        RenameTableChange change = new RenameTableChange();
        change.setId("noop-renameTable");
        change.setType(ChangeTypes.RENAME_TABLE);
        change.setNewTableName("new_t");
        return change;
    }

    private static RenameColumnChange renameColumn() {
        RenameColumnChange change = new RenameColumnChange();
        change.setId("noop-renameColumn");
        change.setType(ChangeTypes.RENAME_COLUMN);
        change.setColumnName("c");
        change.setNewColumnName("c2");
        return change;
    }

    private static AddColumnChange addColumn() {
        AddColumnChange change = new AddColumnChange();
        change.setId("noop-addColumn");
        change.setType(ChangeTypes.ADD_COLUMN);
        ColumnDefinition column = new ColumnDefinition();
        column.setName("c");
        column.setType(StdSqlType.VARCHAR);
        change.setColumns(List.of(column));
        return change;
    }

    private static DropColumnChange dropColumn() {
        DropColumnChange change = new DropColumnChange();
        change.setId("noop-dropColumn");
        change.setType(ChangeTypes.DROP_COLUMN);
        change.setTableName("t");
        return change;
    }

    private static AlterColumnChange alterColumn() {
        AlterColumnChange change = new AlterColumnChange();
        change.setId("noop-alterColumn");
        change.setType(ChangeTypes.ALTER_COLUMN);
        change.setTableName("t");
        change.setNewType(StdSqlType.VARCHAR);
        return change;
    }

    private static CreateIndexChange createIndex() {
        CreateIndexChange change = new CreateIndexChange();
        change.setId("noop-createIndex");
        change.setType(ChangeTypes.CREATE_INDEX);
        change.setTableName("t");
        change.setColumnNames(new java.util.LinkedHashSet<>(List.of("c")));
        return change;
    }

    private static DropIndexChange dropIndex() {
        DropIndexChange change = new DropIndexChange();
        change.setId("noop-dropIndex");
        change.setType(ChangeTypes.DROP_INDEX);
        return change;
    }

    private static CreateViewChange createView() {
        CreateViewChange change = new CreateViewChange();
        change.setId("noop-createView");
        change.setType(ChangeTypes.CREATE_VIEW);
        change.setSelectSql("SELECT 1");
        return change;
    }

    private static DropViewChange dropView() {
        DropViewChange change = new DropViewChange();
        change.setId("noop-dropView");
        change.setType(ChangeTypes.DROP_VIEW);
        return change;
    }

    private static SqlChange sql() {
        SqlChange change = new SqlChange();
        change.setId("noop-sql");
        change.setType(ChangeTypes.SQL);
        change.setReason("noop");
        return change;
    }

    private static InsertDataChange insertData() {
        InsertDataChange change = new InsertDataChange();
        change.setId("noop-insertData");
        change.setType(ChangeTypes.INSERT_DATA);
        return change;
    }

    private static UpdateDataChange updateData() {
        UpdateDataChange change = new UpdateDataChange();
        change.setId("noop-updateData");
        change.setType(ChangeTypes.UPDATE_DATA);
        return change;
    }

    private static DeleteDataChange deleteData() {
        DeleteDataChange change = new DeleteDataChange();
        change.setId("noop-deleteData");
        change.setType(ChangeTypes.DELETE_DATA);
        return change;
    }

    private static CustomChange customChange() {
        CustomChange change = new CustomChange();
        change.setId("noop-customChange");
        change.setType(ChangeTypes.CUSTOM_CHANGE);
        return change;
    }

    private static io.nop.db.migration.model.ScriptChange script() {
        io.nop.db.migration.model.ScriptChange change = new io.nop.db.migration.model.ScriptChange();
        change.setId("noop-script");
        change.setType(ChangeTypes.SCRIPT);
        return change;
    }

    private static EqlChange eql() {
        EqlChange change = new EqlChange();
        change.setId("noop-eql");
        change.setType(ChangeTypes.EQL);
        return change;
    }

    private static DbTypeFilterChange dbTypeFilter() {
        DbTypeFilterChange change = new DbTypeFilterChange();
        change.setId("noop-dbTypeFilter");
        change.setType(ChangeTypes.DB_TYPE_FILTER);
        change.setChanges(List.of());
        return change;
    }
}
