/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.render;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.type.StdSqlType;
import io.nop.commons.util.StringHelper;
import io.nop.dao.dialect.IDialect;
import io.nop.dataset.IDataFieldMeta;
import io.nop.dataset.IDataSetMeta;
import io.nop.db.migration.ForeignKeyAction;
import io.nop.db.migration.api.ChangeDeclarations;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.api.DdlKind;
import io.nop.db.migration.api.DdlRendering;
import io.nop.db.migration.api.GuardEvaluationContext;
import io.nop.db.migration.api.GuardOutcome;
import io.nop.db.migration.api.IInverseChangeGenerator;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.MigrationRenderContext;
import io.nop.db.migration.api.MigrationStatement;
import io.nop.db.migration.api.RenderOutcome;
import io.nop.db.migration.executor.DdlSyntax;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.ForeignKeyConstraint;
import io.nop.db.migration.model.PrimaryKeyConstraint;
import io.nop.db.migration.model.UniqueConstraint;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_TYPE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_EMPTY_STATEMENT;

/**
 * Native {@code createTable} handler: the CREATE TABLE statement plus the
 * dialect-specific comment statements.
 */
public class CreateTableHandler implements IMigrationChangeHandler {

    @Override
    public String getChangeType() {
        return ChangeTypes.CREATE_TABLE;
    }

    @Override
    public Class<CreateTableChange> getChangeModelClass() {
        return CreateTableChange.class;
    }

    @Override
    public ChangeDeclarations getDeclarations() {
        return DefaultChangeContracts.declarationsFor(getChangeType());
    }

    @Override
    public DdlRendering getDdlRendering() {
        return DdlRendering.transitional("CreateTable");
    }

    @Override
    public void validate(DbChangeModel change, MigrationRenderContext context) {
        CreateTableChange createTable = (CreateTableChange) change;
        if (StringHelper.isBlank(createTable.getName())) {
            throw RenderSupport.fieldRequired(context, change, "name");
        }
        if (createTable.getColumns() == null || createTable.getColumns().isEmpty()) {
            throw RenderSupport.fieldRequired(context, change, "columns");
        }
    }

    @Override
    public RenderOutcome render(DbChangeModel change, MigrationRenderContext context) {
        CreateTableChange createTable = (CreateTableChange) change;
        List<MigrationStatement> statements = new ArrayList<>();
        for (String sql : buildCreateTableStatements(createTable, context.getDialect())) {
            if (StringHelper.isNotBlank(sql)) {
                statements.add(RenderSupport.ddl(context, change, DdlKind.CREATE_TABLE, sql, null));
            }
        }
        if (statements.isEmpty()) {
            throw new NopException(ERR_DB_MIGRATION_EMPTY_STATEMENT)
                    .param(ARG_CHANGE_ID, change.getId())
                    .param(ARG_CHANGE_TYPE, change.getType());
        }
        return RenderOutcome.of(statements);
    }

    /**
     * Existence guard: absent means UNSATISFIED; present is only SATISFIED when the
     * platform metadata proves the declared column names and types are equivalent.
     * Constraints and indexes are not comparable through {@code IDataFieldMeta}, and
     * an existing table whose metadata is empty is a CONFLICT, never an assumed success.
     */
    @Override
    public GuardOutcome evaluateGuard(DbChangeModel change, GuardEvaluationContext context) {
        CreateTableChange createTable = (CreateTableChange) change;
        String tableName = createTable.getName();
        if (StringHelper.isBlank(tableName)) {
            // the renderer's validate() reports the typed missing-field error next
            return GuardOutcome.unsatisfied();
        }
        if (!context.existsTable(createTable.getSchemaName(), tableName)) {
            return GuardOutcome.unsatisfied();
        }

        String expected = describeColumns(createTable.getColumns());
        IDataSetMeta meta = context.getTableMeta(tableName);
        List<? extends IDataFieldMeta> fields = meta == null ? null : meta.getFieldMetas();
        if (fields == null || fields.isEmpty()) {
            return GuardOutcome.conflict(expected, "table " + tableName + " has no column metadata");
        }

        Map<String, StdSqlType> actual = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (IDataFieldMeta field : fields) {
            actual.put(field.getFieldName(), field.getStdSqlType());
        }
        if (createTable.getColumns() == null || createTable.getColumns().isEmpty()) {
            return GuardOutcome.conflict(expected,
                    "table " + tableName + " exists with columns " + actual.keySet());
        }
        if (actual.size() != createTable.getColumns().size()) {
            return GuardOutcome.conflict(expected,
                    "table " + tableName + " has columns " + actual.keySet());
        }
        for (ColumnDefinition column : createTable.getColumns()) {
            StdSqlType declaredType = column.getType() == null ? StdSqlType.VARCHAR : column.getType();
            StdSqlType actualType = actual.get(column.getName());
            if (actualType == null) {
                return GuardOutcome.conflict(expected,
                        "table " + tableName + " has no column " + column.getName());
            }
            if (actualType != declaredType) {
                return GuardOutcome.conflict(expected, "column " + column.getName() + " is " + actualType
                        + " but the change declares " + declaredType);
            }
        }
        return GuardOutcome.satisfied("table " + tableName + " has the declared columns and types");
    }

    private static String describeColumns(List<ColumnDefinition> columns) {
        if (columns == null || columns.isEmpty()) {
            return "the declared columns";
        }
        StringBuilder sb = new StringBuilder("columns [");
        for (int i = 0; i < columns.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            ColumnDefinition column = columns.get(i);
            sb.append(column.getName()).append(':')
                    .append(column.getType() == null ? StdSqlType.VARCHAR : column.getType());
        }
        return sb.append(']').toString();
    }

    /**
     * The CREATE TABLE statement plus, on dialects without inline COMMENT
     * support (PostgreSQL/H2/Oracle), the separate COMMENT ON statement.
     */
    public static List<String> buildCreateTableStatements(CreateTableChange change, IDialect dialect) {
        List<String> statements = new ArrayList<>();
        statements.add(buildCreateTableSql(change, dialect));
        statements.addAll(DdlSyntax.buildTableCommentSql(dialect, change.getName(), change.getRemark()));
        return statements;
    }

    public static String buildCreateTableSql(CreateTableChange change, IDialect dialect) {
        StringBuilder sb = new StringBuilder();
        sb.append("CREATE TABLE ");
        sb.append(dialect.escapeSQLName(change.getName()));
        sb.append(" (\n");

        boolean first = true;
        if (change.getColumns() != null) {
            for (ColumnDefinition column : change.getColumns()) {
                if (!first) {
                    sb.append(",\n");
                }
                first = false;
                sb.append("  ");
                sb.append(dialect.escapeSQLName(column.getName()));
                sb.append(" ");
                sb.append(buildColumnType(column, dialect));

                if (column.isPrimaryKey()) {
                    sb.append(" PRIMARY KEY");
                }
                if (!column.isNullable()) {
                    sb.append(" NOT NULL");
                }
                if (column.isAutoIncrement()) {
                    sb.append(DdlSyntax.autoIncrementClause(dialect));
                }
                String defaultLiteral = DdlSyntax.renderDefaultValue(column, dialect, change.getName());
                if (defaultLiteral != null) {
                    sb.append(" DEFAULT ").append(defaultLiteral);
                }
            }
        }

        // Table-level constraints: composite primary keys / unique constraints /
        // foreign keys can only be expressed here (column-level primaryKey
        // covers single-column keys only)
        String constraintSql = buildConstraintSql(change, dialect);
        if (!constraintSql.isEmpty()) {
            if (!first) {
                sb.append(",\n");
            }
            sb.append(constraintSql);
        }

        sb.append("\n)");

        if (StringHelper.isNotBlank(change.getRemark()) && DdlSyntax.supportsInlineComment(dialect)) {
            sb.append(" COMMENT '").append(DdlSyntax.escapeComment(change.getRemark())).append("'");
        }

        return sb.toString();
    }

    private static String buildConstraintSql(CreateTableChange change, IDialect dialect) {
        StringBuilder sb = new StringBuilder();

        PrimaryKeyConstraint primaryKey = change.getPrimaryKey();
        if (primaryKey != null && primaryKey.getColumnNames() != null && !primaryKey.getColumnNames().isEmpty()) {
            if (sb.length() > 0) {
                sb.append(",\n  ");
            }
            sb.append("  ");
            if (StringHelper.isNotBlank(primaryKey.getName())) {
                sb.append("CONSTRAINT ").append(dialect.escapeSQLName(primaryKey.getName())).append(" ");
            }
            sb.append("PRIMARY KEY (").append(escapeNameList(dialect, primaryKey.getColumnNames())).append(")");
        }

        UniqueConstraint unique = change.getUniqueConstraint();
        if (unique != null && unique.getColumnNames() != null && !unique.getColumnNames().isEmpty()) {
            if (sb.length() > 0) {
                sb.append(",\n  ");
            }
            sb.append("  ");
            if (StringHelper.isNotBlank(unique.getName())) {
                sb.append("CONSTRAINT ").append(dialect.escapeSQLName(unique.getName())).append(" ");
            }
            sb.append("UNIQUE (").append(escapeNameList(dialect, unique.getColumnNames())).append(")");
        }

        ForeignKeyConstraint foreignKey = change.getForeignKey();
        if (foreignKey != null && foreignKey.getColumnNames() != null && !foreignKey.getColumnNames().isEmpty()) {
            if (sb.length() > 0) {
                sb.append(",\n  ");
            }
            sb.append("  ");
            if (StringHelper.isNotBlank(foreignKey.getName())) {
                sb.append("CONSTRAINT ").append(dialect.escapeSQLName(foreignKey.getName())).append(" ");
            }
            sb.append("FOREIGN KEY (").append(escapeNameList(dialect, foreignKey.getColumnNames())).append(")")
                    .append(" REFERENCES ");

            String refSchema = foreignKey.getRefSchemaName();
            if (StringHelper.isNotBlank(refSchema)) {
                sb.append(dialect.escapeSQLName(refSchema)).append(".");
            }
            sb.append(dialect.escapeSQLName(foreignKey.getRefTableName()));
            sb.append(" (").append(escapeNameList(dialect, foreignKey.getRefColumnNames())).append(")");

            String onDelete = foreignActionSql(foreignKey.getOnDelete());
            if (onDelete != null) {
                sb.append(" ON DELETE ").append(onDelete);
            }
            String onUpdate = foreignActionSql(foreignKey.getOnUpdate());
            if (onUpdate != null) {
                sb.append(" ON UPDATE ").append(onUpdate);
            }
        }

        return sb.toString();
    }

    private static String escapeNameList(IDialect dialect, Iterable<String> columnNames) {
        StringBuilder sb = new StringBuilder();
        boolean first = true;
        for (String columnName : columnNames) {
            if (!first) {
                sb.append(", ");
            }
            first = false;
            sb.append(dialect.escapeSQLName(columnName));
        }
        return sb.toString();
    }

    private static String foreignActionSql(ForeignKeyAction action) {
        if (action == null) {
            return null;
        }
        switch (action) {
            case CASCADE:
                return "CASCADE";
            case SET_NULL:
                return "SET NULL";
            case RESTRICT:
                return "RESTRICT";
            case NO_ACTION:
            default:
                return "NO ACTION";
        }
    }

    public static String buildColumnType(ColumnDefinition column, IDialect dialect) {
        return AddColumnHandler.buildColumnType(column, dialect);
    }

    @Override
    public IInverseChangeGenerator getInverseGenerator() {
        return InverseGenerators::createTable;
    }
}
