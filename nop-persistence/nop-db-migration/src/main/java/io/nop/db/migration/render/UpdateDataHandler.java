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
import io.nop.db.migration.model.UpdateColumnModel;
import io.nop.db.migration.model.UpdateDataChange;

import java.util.List;

/**
 * Native {@code updateData} handler.
 *
 * <p>In STRICT mode the {@code <where>} is an EQL boolean expression (WI18
 * Phase 2 / D2): it is compiled to dialect SQL with bound parameters by the
 * platform EQL compiler and rendered into the {@code DmlStatement}; the SET
 * literal rendering is unchanged. In LEGACY mode it is raw SQL, represented as
 * an unsafe legacy predicate and gated by the {@code sql-escape-hatch}
 * policy.</p>
 */
public class UpdateDataHandler implements IMigrationChangeHandler {

    @Override
    public String getChangeType() {
        return ChangeTypes.UPDATE_DATA;
    }

    @Override
    public Class<UpdateDataChange> getChangeModelClass() {
        return UpdateDataChange.class;
    }

    @Override
    public ChangeDeclarations getDeclarations() {
        return DefaultChangeContracts.declarationsFor(getChangeType());
    }

    @Override
    public void validate(DbChangeModel change, MigrationRenderContext context) {
        UpdateDataChange updateData = (UpdateDataChange) change;
        if (StringHelper.isBlank(updateData.getTableName())) {
            throw RenderSupport.fieldRequired(context, change, "tableName");
        }
        if (updateData.getColumns() == null || updateData.getColumns().isEmpty()) {
            throw RenderSupport.fieldRequired(context, change, "columns");
        }
        for (UpdateColumnModel column : updateData.getColumns()) {
            if (column == null || StringHelper.isBlank(column.getName())) {
                throw RenderSupport.fieldRequired(context, change, "columns[].name");
            }
        }
        RenderSupport.validateWhere(context, change, updateData.getWhere());
    }

    @Override
    public RenderOutcome render(DbChangeModel change, MigrationRenderContext context) {
        UpdateDataChange updateData = (UpdateDataChange) change;
        if (RenderSupport.parseMode(context) == io.nop.db.migration.MigrationParseMode.STRICT) {
            // WI18 Phase 2 / D2: the predicate is compiled, its values are bound
            StrictWhereCompiler.CompiledWhere where = StrictWhereCompiler.compile(
                    context, change, updateData.getTableName(), updateData.getWhere());
            String sql = buildUpdateHeadSql(updateData, context.getDialect())
                    + " WHERE " + where.sql();
            return RenderOutcome.of(List.of(RenderSupport.dml(context, sql, where.params(), false)));
        }
        boolean unsafeLegacyWhere = StringHelper.isNotBlank(updateData.getWhere());
        return RenderOutcome.of(List.of(RenderSupport.dml(context,
                buildUpdateSql(updateData, context.getDialect()), null, unsafeLegacyWhere)));
    }

    private static String buildUpdateHeadSql(UpdateDataChange change, IDialect dialect) {
        StringBuilder sb = new StringBuilder();
        sb.append("UPDATE ");
        sb.append(dialect.escapeSQLName(change.getTableName()));
        sb.append(" SET ");

        boolean first = true;
        if (change.getColumns() != null) {
            for (UpdateColumnModel column : change.getColumns()) {
                if (!first) {
                    sb.append(", ");
                }
                first = false;
                sb.append(dialect.escapeSQLName(column.getName()));
                sb.append(" = ");
                sb.append(InsertDataHandler.escapeValue(column.getValue(), column.getValueNumeric(),
                        column.getValueBoolean(), column.getValueDate(), dialect));
            }
        }
        return sb.toString();
    }

    public static String buildUpdateSql(UpdateDataChange change, IDialect dialect) {
        StringBuilder sb = new StringBuilder(buildUpdateHeadSql(change, dialect));

        if (StringHelper.isNotBlank(change.getWhere())) {
            sb.append(" WHERE ");
            sb.append(change.getWhere());
        }
        return sb.toString();
    }

    @Override
    public IInverseChangeGenerator getInverseGenerator() {
        return InverseGenerators::updateData;
    }
}
