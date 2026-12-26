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
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.model.CreateViewChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.orm.IOrmTemplate;
import io.nop.orm.ddl.DdlSqlCreator;
import io.nop.orm.eql.ICompiledSql;
import io.nop.orm.eql.ast.SqlStatementKind;

import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_EQL;
import static io.nop.db.migration.DbMigrationErrors.ARG_QUERY_SPACE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_INVALID_EQL;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_VIEW_BODY_CONFLICT;

/**
 * Native {@code createView} handler.
 *
 * <p>A view declares exactly one body: {@code <body>} is EQL and is compiled to
 * dialect SQL by the platform EQL compiler (WI18 Phase 3 / D3); {@code <selectSql>}
 * is the legacy SQL text and is rendered unchanged behind the escape-hatch gate.
 * Neither or both is a typed conflict. The DDL shell tags now exist: base
 * {@code ddl.xlib} provides {@code CreateView}/{@code DropView} since WI15 plan
 * 2677 Phase 2; the view shell DDL single source is
 * {@link DdlSqlCreator#createView} via {@link MigrationDdlAdapter} - both bodies
 * travel through the same adapter path, there is no second concatenation path.</p>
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
     * The view statement. An EQL {@code <body>} is compiled to dialect SQL by the
     * platform EQL compiler (read-only SELECT, WI18 Phase 3 / D3); the legacy
     * {@code <selectSql>} text is rendered unchanged. Both travel through
     * {@link DdlSqlCreator#createView}: there is no second CREATE VIEW path.
     * WI15 Phase 3：视图外壳 DDL 唯一来源是 {@link DdlSqlCreator#createView}
     * （基础 {@code CreateView} 标签）。
     */
    public static String buildCreateViewSql(CreateViewChange change, IDialect dialect,
                                            MigrationRenderContext context) {
        return DdlSqlCreator.forDialect(dialect).createView(
                MigrationDdlAdapter.viewDefOf(change, resolveSelectSql(change, context)));
    }

    /**
     * The SELECT text of the view. The legacy {@code <selectSql>} is returned as-is
     * (LEGACY 档 UNSAFE_SQL 渲染与 {@code sql-escape-hatch} 门控行为零变化)；an EQL
     * {@code <body>} is validated at the shared {@link EqlSupport} seam (exactly one
     * read-only SELECT, no runtime parameter markers), compiled against the ORM model
     * by the platform EQL compiler, and must compile to a parameter-free SELECT -
     * a view definition carries no binding values (D3). Without an ORM runtime the
     * compilation can not resolve entities, so the render (plan) phase fails with
     * the same typed error as the {@code eql} change and the STRICT predicate (D4):
     * never a fallback to raw SQL, never a deferred execution-time failure.
     */
    private static String resolveSelectSql(CreateViewChange change, MigrationRenderContext context) {
        String body = change.getBody();
        if (body == null) {
            if (StringHelper.isBlank(change.getSelectSql())) {
                throw new NopException(ERR_DB_MIGRATION_VIEW_BODY_CONFLICT)
                        .param(ARG_CHANGE_ID, change.getId());
            }
            return change.getSelectSql();
        }

        String changeId = change.getId();
        EqlSupport.requireSingleSelect(body, changeId);
        EqlSupport.requireNoParameters(body, changeId);

        MigrationContext migrationContext = context == null ? null : context.getMigrationContext();
        IOrmTemplate ormTemplate = migrationContext == null ? null : migrationContext.getOrmTemplate();
        if (ormTemplate == null) {
            // D4: plan-time typed rejection, the eqlCheck / eql-change precedent
            throw new NopException(ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE)
                    .param(ARG_QUERY_SPACE, migrationContext == null ? null : migrationContext.getQuerySpace())
                    .param(ARG_CHANGE_ID, changeId);
        }

        ICompiledSql compiled;
        try {
            compiled = ormTemplate.getSessionFactory()
                    .compileSql("createView:" + changeId, body, false);
        } catch (NopException e) {
            if (ERR_DB_MIGRATION_INVALID_EQL.getErrorCode().equals(e.getErrorCode())) {
                throw e;
            }
            throw new NopException(ERR_DB_MIGRATION_INVALID_EQL, e)
                    .param(ARG_CHANGE_ID, changeId)
                    .param(ARG_EQL, body)
                    .param("detail", "EQL view body entity/column resolution failed: " + e.getMessage());
        }

        if (compiled.getStatementKind() != SqlStatementKind.SELECT) {
            throw EqlSupport.invalid(changeId,
                    "compiled statement kind " + compiled.getStatementKind()
                            + " is not a SELECT: a view body is read-only", body);
        }
        if (compiled.getSql().getParams() != null && !compiled.getSql().getParams().isEmpty()) {
            throw EqlSupport.invalid(changeId,
                    "the compiled view body carries binding parameters; a view definition"
                            + " must be literal SQL", body);
        }
        return compiled.getSql().getText();
    }

    @Override
    public IInverseChangeGenerator getInverseGenerator() {
        return InverseGenerators::createView;
    }
}
