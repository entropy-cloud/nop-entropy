/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.render;

import io.nop.api.core.exceptions.NopException;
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
import io.nop.db.migration.core.EqlSupport;
import io.nop.db.migration.model.CreateViewChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.orm.ddl.DdlSqlCreator;

import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_PURPOSE;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_EQL_CONTENT_NOT_AVAILABLE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_VIEW_BODY_CONFLICT;

/**
 * Native {@code createView} handler.
 *
 * <p>A view declares exactly one body: {@code <body>} is EQL and is validated
 * (single SELECT) but not executable before WI18; {@code <selectSql>} is the
 * legacy SQL text and is rendered. Neither or both is a typed conflict. The DDL
 * shell tags now exist: base {@code ddl.xlib} provides {@code CreateView}/
 * {@code DropView} since WI15 plan 2677 Phase 2; Phase 3 rewired this handler
 * to the nop-orm input-model entry ({@link DdlSqlCreator#createView}) via
 * {@link MigrationDdlAdapter}.</p>
 */
public class CreateViewHandler implements IMigrationChangeHandler {

    public static final String CAPABILITY = "createView";

    @Override
    public String getChangeType() {
        return ChangeTypes.CREATE_VIEW;
    }

    @Override
    public Class<CreateViewChange> getChangeModelClass() {
        return CreateViewChange.class;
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
        CreateViewChange view = (CreateViewChange) change;
        if (StringHelper.isBlank(view.getName())) {
            throw RenderSupport.fieldRequired(context, change, "name");
        }
        boolean hasBody = view.getBody() != null;
        boolean hasSelectSql = StringHelper.isNotBlank(view.getSelectSql());
        if (hasBody == hasSelectSql) {
            throw new NopException(ERR_DB_MIGRATION_VIEW_BODY_CONFLICT)
                    .param(ARG_CHANGE_ID, change.getId());
        }
        if (hasBody) {
            EqlSupport.requireSingleSelect(view.getBody(), change.getId());
        }
    }

    @Override
    public RenderOutcome render(DbChangeModel change, MigrationRenderContext context) {
        CreateViewChange view = (CreateViewChange) change;
        String sql;
        try {
            sql = buildCreateViewSql(view, context.getDialect(), context);
        } catch (NopException e) {
            e = RenderSupport.unwrapTemplateError(e);
            if (io.nop.dao.DaoErrors.ERR_SQL_FEATURE_NOT_SUPPORTED.getErrorCode().equals(e.getErrorCode())) {
                throw RenderSupport.dialectUnsupported(context, CAPABILITY, e);
            }
            throw e;
        }
        return RenderOutcome.of(List.of(RenderSupport.ddl(context, change, DdlKind.CREATE_VIEW, sql, null)));
    }

    /**
     * Existence guard: an existing view is a CONFLICT (its body is not comparable by
     * default).
     */
    @Override
    public GuardOutcome evaluateGuard(DbChangeModel change, GuardEvaluationContext context) {
        CreateViewChange view = (CreateViewChange) change;
        if (StringHelper.isBlank(view.getName())) {
            return GuardOutcome.unsatisfied();
        }
        return GuardSupport.presenceGuard(context.existsView(view.getSchemaName(), view.getName()),
                "view " + view.getName());
    }

    /**
     * The legacy SQL view statement. An EQL body is a typed "content not
     * available" failure: it is never emitted as raw SQL.
     * WI15 Phase 3：视图外壳 DDL 唯一来源是 {@link DdlSqlCreator#createView}
     * （基础 {@code CreateView} 标签）。
     */
    public static String buildCreateViewSql(CreateViewChange change, IDialect dialect,
                                            MigrationRenderContext context) {
        if (change.getBody() != null) {
            NopException error = new NopException(ERR_DB_MIGRATION_EQL_CONTENT_NOT_AVAILABLE)
                    .param(ARG_CHANGE_ID, change.getId())
                    .param(ARG_PURPOSE, "view body");
            if (context != null) {
                error.param(ARG_VERSION, context.getVersion());
            }
            throw error;
        }
        if (StringHelper.isBlank(change.getSelectSql())) {
            throw new NopException(ERR_DB_MIGRATION_VIEW_BODY_CONFLICT)
                    .param(ARG_CHANGE_ID, change.getId());
        }
        return DdlSqlCreator.forDialect(dialect).createView(MigrationDdlAdapter.viewDefOf(change));
    }

    @Override
    public IInverseChangeGenerator getInverseGenerator() {
        return InverseGenerators::createView;
    }
}
