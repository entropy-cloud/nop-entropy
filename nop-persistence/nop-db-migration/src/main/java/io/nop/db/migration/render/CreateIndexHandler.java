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
import io.nop.db.migration.model.CreateIndexChange;
import io.nop.db.migration.model.DbChangeModel;

import java.util.List;

/**
 * Native {@code createIndex} handler. The DDL text is still the migrated
 * legacy construction: WI15 owns the {@code AddIndex} template.
 */
public class CreateIndexHandler implements IMigrationChangeHandler {

    @Override
    public String getChangeType() {
        return ChangeTypes.CREATE_INDEX;
    }

    @Override
    public Class<CreateIndexChange> getChangeModelClass() {
        return CreateIndexChange.class;
    }

    @Override
    public ChangeDeclarations getDeclarations() {
        return DefaultChangeContracts.declarationsFor(getChangeType());
    }

    @Override
    public DdlRendering getDdlRendering() {
        return DdlRendering.transitional("AddIndex");
    }

    @Override
    public void validate(DbChangeModel change, MigrationRenderContext context) {
        CreateIndexChange createIndex = (CreateIndexChange) change;
        if (StringHelper.isBlank(createIndex.getName())) {
            throw RenderSupport.fieldRequired(context, change, "name");
        }
        if (StringHelper.isBlank(createIndex.getTableName())) {
            throw RenderSupport.fieldRequired(context, change, "tableName");
        }
        if (createIndex.getColumnNames() == null || createIndex.getColumnNames().isEmpty()) {
            throw RenderSupport.fieldRequired(context, change, "columnNames");
        }
    }

    @Override
    public RenderOutcome render(DbChangeModel change, MigrationRenderContext context) {
        CreateIndexChange createIndex = (CreateIndexChange) change;
        return RenderOutcome.of(List.of(RenderSupport.ddl(context, change, DdlKind.CREATE_INDEX,
                buildCreateIndexSql(createIndex, context.getDialect()), null)));
    }

    /**
     * Existence guard: an existing index is a CONFLICT (no definition metadata is
     * comparable by default).
     */
    @Override
    public GuardOutcome evaluateGuard(DbChangeModel change, GuardEvaluationContext context) {
        CreateIndexChange createIndex = (CreateIndexChange) change;
        if (StringHelper.isBlank(createIndex.getName()) || StringHelper.isBlank(createIndex.getTableName())) {
            return GuardOutcome.unsatisfied();
        }
        return GuardSupport.presenceGuard(
                context.existsIndex(createIndex.getSchemaName(), createIndex.getTableName(),
                        createIndex.getName()),
                "index " + createIndex.getName());
    }

    public static String buildCreateIndexSql(CreateIndexChange change, IDialect dialect) {
        StringBuilder sb = new StringBuilder();
        sb.append(change.isUnique() ? "CREATE UNIQUE INDEX " : "CREATE INDEX ");
        sb.append(dialect.escapeSQLName(change.getName()));
        sb.append(" ON ");
        sb.append(dialect.escapeSQLName(change.getTableName()));
        sb.append(" (");
        boolean first = true;
        if (change.getColumnNames() != null) {
            for (String columnName : change.getColumnNames()) {
                if (!first) {
                    sb.append(", ");
                }
                first = false;
                sb.append(dialect.escapeSQLName(columnName));
            }
        }
        sb.append(")");
        return sb.toString();
    }

    @Override
    public IInverseChangeGenerator getInverseGenerator() {
        return InverseGenerators::createIndex;
    }
}
