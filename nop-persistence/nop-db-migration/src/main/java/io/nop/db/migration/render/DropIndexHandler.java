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
import io.nop.db.migration.api.DdlKind;
import io.nop.db.migration.api.DdlRendering;
import io.nop.db.migration.api.GuardEvaluationContext;
import io.nop.db.migration.api.GuardOutcome;
import io.nop.db.migration.api.IInverseChangeGenerator;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.MigrationRenderContext;
import io.nop.db.migration.api.RenderOutcome;
import io.nop.db.migration.executor.DdlSyntax;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DropIndexChange;

import java.util.List;

/**
 * Native {@code dropIndex} handler. The DDL text is still the migrated legacy
 * construction: WI15 owns the {@code DropIndex} template.
 */
public class DropIndexHandler implements IMigrationChangeHandler {

    @Override
    public String getChangeType() {
        return ChangeTypes.DROP_INDEX;
    }

    @Override
    public Class<DropIndexChange> getChangeModelClass() {
        return DropIndexChange.class;
    }

    @Override
    public ChangeDeclarations getDeclarations() {
        return DefaultChangeContracts.declarationsFor(getChangeType());
    }

    @Override
    public DdlRendering getDdlRendering() {
        return DdlRendering.transitional("DropIndex");
    }

    @Override
    public void validate(DbChangeModel change, MigrationRenderContext context) {
        if (StringHelper.isBlank(((DropIndexChange) change).getName())) {
            throw RenderSupport.fieldRequired(context, change, "name");
        }
    }

    @Override
    public RenderOutcome render(DbChangeModel change, MigrationRenderContext context) {
        DropIndexChange dropIndex = (DropIndexChange) change;
        return RenderOutcome.of(List.of(RenderSupport.ddl(context, change, DdlKind.DROP_INDEX,
                buildDropIndexSql(dropIndex, context.getDialect()), null)));
    }

    /**
     * Existence guard: an absent index means the drop is already satisfied. Index
     * metadata is table-scoped, so a change without a table name can not decide
     * existence: it is UNKNOWN, never a false SATISFIED.
     */
    @Override
    public GuardOutcome evaluateGuard(DbChangeModel change, GuardEvaluationContext context) {
        DropIndexChange dropIndex = (DropIndexChange) change;
        if (StringHelper.isBlank(dropIndex.getName())) {
            return GuardOutcome.unsatisfied();
        }
        if (StringHelper.isBlank(dropIndex.getTableName())) {
            return GuardOutcome.unknown("index metadata is table-scoped but the change has no tableName");
        }
        return GuardSupport.absentGuard(
                context.existsIndex(dropIndex.getSchemaName(), dropIndex.getTableName(), dropIndex.getName()),
                "index " + dropIndex.getName());
    }

    public static String buildDropIndexSql(DropIndexChange change, IDialect dialect) {
        StringBuilder sb = new StringBuilder();
        sb.append("DROP INDEX ");
        sb.append(dialect.escapeSQLName(change.getName()));
        // "DROP INDEX i ON t" is MySQL syntax; the other dialects resolve the
        // index by name alone and reject the ON clause
        if (StringHelper.isNotBlank(change.getTableName()) && DdlSyntax.dropIndexNeedsOnTable(dialect)) {
            sb.append(" ON ").append(dialect.escapeSQLName(change.getTableName()));
        }
        return sb.toString();
    }

    @Override
    public IInverseChangeGenerator getInverseGenerator() {
        return InverseGenerators::dropIndex;
    }
}
