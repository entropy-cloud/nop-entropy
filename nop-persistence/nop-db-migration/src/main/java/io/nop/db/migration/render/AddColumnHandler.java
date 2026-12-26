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
import io.nop.dao.DaoErrors;
import io.nop.dao.dialect.IDialect;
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
import io.nop.db.migration.model.AddColumnChange;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.orm.ddl.DdlSqlCreator;
import io.nop.orm.ddl.model.DdlColumnDef;
import io.nop.orm.ddl.model.DdlTableDef;

import java.util.ArrayList;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_TYPE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_EMPTY_STATEMENT;

/**
 * Native {@code addColumn} handler: one statement per column plus the
 * dialect-specific comment statement. WI15 plan 2677 Phase 3: the DDL text
 * comes exclusively from the nop-orm {@link DdlSqlCreator} (input-model entry,
 * xlib templates) via {@link MigrationDdlAdapter}; no hand-written SQL here.
 */
public class AddColumnHandler implements IMigrationChangeHandler {

    public static final String CAPABILITY = "addColumn";

    @Override
    public String getChangeType() {
        return ChangeTypes.ADD_COLUMN;
    }

    @Override
    public Class<AddColumnChange> getChangeModelClass() {
        return AddColumnChange.class;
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
        AddColumnChange addColumn = (AddColumnChange) change;
        if (StringHelper.isBlank(addColumn.getTableName())) {
            throw RenderSupport.fieldRequired(context, change, "tableName");
        }
        if (addColumn.getColumns() == null || addColumn.getColumns().isEmpty()) {
            throw RenderSupport.fieldRequired(context, change, "columns");
        }
    }

    @Override
    public RenderOutcome render(DbChangeModel change, MigrationRenderContext context) {
        AddColumnChange addColumn = (AddColumnChange) change;
        DdlSqlCreator creator = DdlSqlCreator.forDialect(context.getDialect());
        List<MigrationStatement> statements = new ArrayList<>();
        try {
            for (ColumnDefinition column : addColumn.getColumns()) {
                for (String sql : buildAddColumnSqls(addColumn, column, context.getDialect())) {
                    if (StringHelper.isNotBlank(sql)) {
                        statements.add(RenderSupport.ddl(context, change, DdlKind.ADD_COLUMN, sql, null));
                    }
                }
            }
        } catch (NopException e) {
            e = RenderSupport.unwrapTemplateError(e);
            if (DaoErrors.ERR_SQL_FEATURE_NOT_SUPPORTED.getErrorCode().equals(e.getErrorCode())) {
                throw RenderSupport.dialectUnsupported(context, CAPABILITY, e);
            }
            throw e;
        }
        if (statements.isEmpty()) {
            throw new NopException(ERR_DB_MIGRATION_EMPTY_STATEMENT)
                    .param(ARG_CHANGE_ID, change.getId())
                    .param(ARG_CHANGE_TYPE, change.getType());
        }
        return RenderOutcome.of(statements);
    }

    /**
     * Existence guard: every declared column must be absent (UNSATISFIED). An existing
     * column is a CONFLICT because nullable/default equivalence can not be proven from
     * the default metadata.
     */
    @Override
    public GuardOutcome evaluateGuard(DbChangeModel change, GuardEvaluationContext context) {
        AddColumnChange addColumn = (AddColumnChange) change;
        if (StringHelper.isBlank(addColumn.getTableName())
                || addColumn.getColumns() == null || addColumn.getColumns().isEmpty()) {
            return GuardOutcome.unsatisfied();
        }
        for (ColumnDefinition column : addColumn.getColumns()) {
            if (StringHelper.isBlank(column.getName())) {
                return GuardOutcome.unsatisfied();
            }
            if (context.existsColumn(addColumn.getSchemaName(), addColumn.getTableName(), column.getName())) {
                return GuardSupport.presenceGuard(true,
                        "column " + addColumn.getTableName() + '.' + column.getName());
            }
        }
        return GuardOutcome.unsatisfied();
    }

    /**
     * The ADD COLUMN statement plus, on dialects without inline COMMENT
     * support, the separate COMMENT ON COLUMN statement. WI15 Phase 3：DDL 文本
     * 唯一来源是 {@link DdlSqlCreator}（输入模型 → xlib）。
     */
    public static List<String> buildAddColumnSqls(AddColumnChange change, ColumnDefinition column,
                                                  IDialect dialect) {
        DdlSqlCreator creator = DdlSqlCreator.forDialect(dialect);
        DdlTableDef table = MigrationDdlAdapter.tableWithColumnOf(change.getTableName(), column);
        List<String> statements = new ArrayList<>();
        statements.add(creator.addColumn(table, table.getColumns().get(0)));
        statements.addAll(MigrationDdlAdapter.splitStatements(creator.addComment(table)));
        return statements;
    }

    public static String buildAddColumnSql(AddColumnChange change, ColumnDefinition column, IDialect dialect) {
        DdlTableDef table = MigrationDdlAdapter.tableWithColumnOf(change.getTableName(), column);
        return DdlSqlCreator.forDialect(dialect).addColumn(table, table.getColumns().get(0));
    }

    public static String buildColumnType(ColumnDefinition column, IDialect dialect) {
        StdSqlType type = column.getType();
        if (type == null) {
            type = StdSqlType.VARCHAR;
        }
        int size = column.getSize() != null && column.getSize() > 0 ? column.getSize() : -1;
        int decimalDigits = column.getDecimalDigits() != null && column.getDecimalDigits() > 0
                ? column.getDecimalDigits() : -1;
        return dialect.stdToNativeSqlType(type, size, decimalDigits).toString();
    }

    @Override
    public IInverseChangeGenerator getInverseGenerator() {
        return InverseGenerators::addColumn;
    }
}
