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
import io.nop.db.migration.MigrationParseMode;
import io.nop.db.migration.api.ChangeDeclarations;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.api.IInverseChangeGenerator;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.MigrationRenderContext;
import io.nop.db.migration.api.RenderOutcome;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DeleteDataChange;

import java.util.List;

/**
 * Native {@code deleteData} handler.
 *
 * <p>In STRICT mode the {@code <where>} is an EQL boolean expression (WI18
 * Phase 2 / D2): it is compiled to dialect SQL with bound parameters by the
 * platform EQL compiler and rendered into the {@code DmlStatement}. In LEGACY
 * mode it is raw SQL, represented as an unsafe legacy predicate and gated by
 * the {@code sql-escape-hatch} policy.</p>
 */
public class DeleteDataHandler implements IMigrationChangeHandler {

    @Override
    public String getChangeType() {
        return ChangeTypes.DELETE_DATA;
    }

    @Override
    public Class<DeleteDataChange> getChangeModelClass() {
        return DeleteDataChange.class;
    }

    @Override
    public ChangeDeclarations getDeclarations() {
        return DefaultChangeContracts.declarationsFor(getChangeType());
    }

    @Override
    public void validate(DbChangeModel change, MigrationRenderContext context) {
        DeleteDataChange deleteData = (DeleteDataChange) change;
        if (StringHelper.isBlank(deleteData.getTableName())) {
            throw RenderSupport.fieldRequired(context, change, "tableName");
        }
        RenderSupport.validateWhere(context, change, deleteData.getWhere());
    }

    @Override
    public RenderOutcome render(DbChangeModel change, MigrationRenderContext context) {
        DeleteDataChange deleteData = (DeleteDataChange) change;
        if (RenderSupport.parseMode(context) == MigrationParseMode.STRICT) {
            // WI18 Phase 2 / D2: the predicate is compiled, its values are bound
            StrictWhereCompiler.CompiledWhere where = StrictWhereCompiler.compile(
                    context, change, deleteData.getTableName(), deleteData.getWhere());
            String sql = "DELETE FROM " + context.getDialect().escapeSQLName(deleteData.getTableName())
                    + " WHERE " + where.sql();
            return RenderOutcome.of(List.of(RenderSupport.dml(context, sql, where.params(), false)));
        }
        boolean unsafeLegacyWhere = StringHelper.isNotBlank(deleteData.getWhere());
        return RenderOutcome.of(List.of(RenderSupport.dml(context,
                buildDeleteSql(deleteData, context.getDialect()), null, unsafeLegacyWhere)));
    }

    public static String buildDeleteSql(DeleteDataChange change, IDialect dialect) {
        StringBuilder sb = new StringBuilder();
        sb.append("DELETE FROM ");
        sb.append(dialect.escapeSQLName(change.getTableName()));
        if (StringHelper.isNotBlank(change.getWhere())) {
            sb.append(" WHERE ");
            sb.append(change.getWhere());
        }
        return sb.toString();
    }

    @Override
    public IInverseChangeGenerator getInverseGenerator() {
        return InverseGenerators::deleteData;
    }
}
