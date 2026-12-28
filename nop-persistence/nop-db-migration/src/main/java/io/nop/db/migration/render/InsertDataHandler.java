/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.render;

import io.nop.commons.util.StringHelper;
import io.nop.dao.dialect.IDialect;
import io.nop.db.migration.api.ChangeDeclarations;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.api.IInverseChangeGenerator;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.MigrationRenderContext;
import io.nop.db.migration.api.RenderOutcome;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.InsertColumnModel;
import io.nop.db.migration.model.InsertDataChange;

import java.time.LocalDate;
import java.util.List;

/**
 * Native {@code insertData} handler: a rendered DML statement (not DDL, not
 * compiled EQL, not an escape hatch).
 */
public class InsertDataHandler implements IMigrationChangeHandler {

    @Override
    public String getChangeType() {
        return ChangeTypes.INSERT_DATA;
    }

    @Override
    public Class<InsertDataChange> getChangeModelClass() {
        return InsertDataChange.class;
    }

    @Override
    public ChangeDeclarations getDeclarations() {
        return DefaultChangeContracts.declarationsFor(getChangeType());
    }

    @Override
    public void validate(DbChangeModel change, MigrationRenderContext context) {
        InsertDataChange insertData = (InsertDataChange) change;
        if (StringHelper.isBlank(insertData.getTableName())) {
            throw RenderSupport.fieldRequired(context, change, "tableName");
        }
        if (insertData.getColumns() == null || insertData.getColumns().isEmpty()) {
            throw RenderSupport.fieldRequired(context, change, "columns");
        }
        for (InsertColumnModel column : insertData.getColumns()) {
            if (column == null || StringHelper.isBlank(column.getName())) {
                throw RenderSupport.fieldRequired(context, change, "columns[].name");
            }
        }
    }

    @Override
    public RenderOutcome render(DbChangeModel change, MigrationRenderContext context) {
        InsertDataChange insertData = (InsertDataChange) change;
        return RenderOutcome.of(List.of(RenderSupport.dml(context,
                buildInsertSql(insertData, context.getDialect()), null, false)));
    }

    public static String buildInsertSql(InsertDataChange change, IDialect dialect) {
        StringBuilder sb = new StringBuilder();
        sb.append("INSERT INTO ");
        sb.append(dialect.escapeSQLName(change.getTableName()));
        sb.append(" (");

        StringBuilder values = new StringBuilder();
        boolean first = true;
        if (change.getColumns() != null) {
            for (InsertColumnModel column : change.getColumns()) {
                if (!first) {
                    sb.append(", ");
                    values.append(", ");
                }
                first = false;
                sb.append(dialect.escapeSQLName(column.getName()));
                values.append(escapeValue(column.getValue(), column.getValueNumeric(),
                        column.getValueBoolean(), column.getValueDate(), dialect));
            }
        }

        sb.append(") VALUES (");
        sb.append(values);
        sb.append(")");
        return sb.toString();
    }

    public static String escapeValue(String value, Number valueNumeric, Boolean valueBoolean,
                                     LocalDate valueDate, IDialect dialect) {
        // The column model carries typed value fields (valueNumeric/valueBoolean/valueDate,
        // see migration.xdef); rendering them as unquoted literals keeps numeric and
        // boolean columns valid on all dialects.
        if (valueBoolean != null) {
            return valueBoolean ? "TRUE" : "FALSE";
        }
        if (valueNumeric != null) {
            return valueNumeric.toString();
        }
        if (valueDate != null) {
            return "'" + valueDate.toString() + "'";
        }
        if (value == null) {
            return "NULL";
        }
        // v3 F2/F1 sentinel proof: string escaping has one owner, the dialect literal
        // implementation (quote doubling and, for backslash-escaping dialects, slash
        // escaping). loadData must not build a second quote/escape path.
        if (dialect == null) {
            throw new IllegalArgumentException("a dialect is required for SQL string literal escaping");
        }
        return dialect.getStringLiteral(value);
    }

    @Override
    public IInverseChangeGenerator getInverseGenerator() {
        return InverseGenerators::insertData;
    }
}
