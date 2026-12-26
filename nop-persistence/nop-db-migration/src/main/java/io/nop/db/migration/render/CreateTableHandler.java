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
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.dao.DaoErrors;
import io.nop.orm.ddl.DdlSqlCreator;
import io.nop.orm.ddl.model.DdlForeignKeyDef;
import io.nop.orm.ddl.model.DdlTableDef;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_TYPE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_EMPTY_STATEMENT;

/**
 * Native {@code createTable} handler: the CREATE TABLE statement plus the
 * dialect-specific comment statements. WI15 plan 2677 Phase 3: the DDL text
 * comes exclusively from the nop-orm {@link DdlSqlCreator} (input-model entry,
 * xlib templates) via {@link MigrationDdlAdapter}; no hand-written SQL here.
 */
public class CreateTableHandler implements IMigrationChangeHandler {

    public static final String CAPABILITY = "createTable";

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
        return DdlRendering.ddlSqlCreator();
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
        List<String> sqls;
        try {
            sqls = buildCreateTableStatements(createTable, context.getDialect());
        } catch (NopException e) {
            e = RenderSupport.unwrapTemplateError(e);
            if (DaoErrors.ERR_SQL_FEATURE_NOT_SUPPORTED.getErrorCode().equals(e.getErrorCode())) {
                throw RenderSupport.dialectUnsupported(context, CAPABILITY, e);
            }
            throw e;
        }
        List<MigrationStatement> statements = new ArrayList<>(sqls.size());
        for (String sql : sqls) {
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
     * WI15 Phase 3：DDL 文本唯一来源是 {@link DdlSqlCreator}（输入模型 → xlib）；
     * 注释语句经 AddComment 标签并按语句拆分。
     */
    public static List<String> buildCreateTableStatements(CreateTableChange change, IDialect dialect) {
        DdlSqlCreator creator = DdlSqlCreator.forDialect(dialect);
        DdlTableDef table = MigrationDdlAdapter.tableDefOf(change);
        List<String> statements = new ArrayList<>();
        statements.add(creator.createTable(table));
        // 表级外键：xlib 建表标签按 ORM 语义不渲染外键，迁移侧以独立 ALTER 语句表达
        //（旧实现为 CREATE TABLE 内联；约束语义一致，形态为命名 ALTER CONSTRAINT）。
        for (DdlForeignKeyDef foreignKey : table.getForeignKeys()) {
            statements.add(creator.addForeignKey(table, foreignKey));
        }
        statements.addAll(MigrationDdlAdapter.splitStatements(creator.addComment(table)));
        return statements;
    }

    public static String buildCreateTableSql(CreateTableChange change, IDialect dialect) {
        return DdlSqlCreator.forDialect(dialect).createTable(MigrationDdlAdapter.tableDefOf(change));
    }

    public static String buildColumnType(ColumnDefinition column, IDialect dialect) {
        return AddColumnHandler.buildColumnType(column, dialect);
    }

    @Override
    public IInverseChangeGenerator getInverseGenerator() {
        return InverseGenerators::createTable;
    }
}
