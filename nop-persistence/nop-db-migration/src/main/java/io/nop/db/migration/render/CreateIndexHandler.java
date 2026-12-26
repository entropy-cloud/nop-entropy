/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.render;

import io.nop.api.core.exceptions.NopException;
import io.nop.dao.DaoErrors;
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
import io.nop.orm.ddl.DdlSqlCreator;

import java.util.List;

/**
 * Native {@code createIndex} handler. WI15 plan 2677
 * Phase 3: the DDL text comes exclusively from the nop-orm {@link DdlSqlCreator}
 * (input-model entry, xlib templates) via {@link MigrationDdlAdapter}.
 */
public class CreateIndexHandler implements IMigrationChangeHandler {

    public static final String CAPABILITY = "createIndex";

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
        return DdlRendering.ddlSqlCreator();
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
        String sql;
        try {
            sql = buildCreateIndexSql(createIndex, context.getDialect());
        } catch (NopException e) {
            e = RenderSupport.unwrapTemplateError(e);
            if (DaoErrors.ERR_SQL_FEATURE_NOT_SUPPORTED.getErrorCode().equals(e.getErrorCode())) {
                throw RenderSupport.dialectUnsupported(context, CAPABILITY, e);
            }
            throw e;
        }
        return RenderOutcome.of(List.of(RenderSupport.ddl(context, change, DdlKind.CREATE_INDEX, sql, null)));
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
        return DdlSqlCreator.forDialect(dialect).addIndex(MigrationDdlAdapter.tableRefOf(change.getTableName()),
                MigrationDdlAdapter.indexDefOf(change));
    }

    @Override
    public IInverseChangeGenerator getInverseGenerator() {
        return InverseGenerators::createIndex;
    }
}
