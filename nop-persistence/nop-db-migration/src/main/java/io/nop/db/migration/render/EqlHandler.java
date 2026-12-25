/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.render;

import io.nop.api.core.exceptions.NopException;
import io.nop.core.lang.sql.SQL;
import io.nop.db.migration.api.ChangeDeclarations;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.api.EqlStatement;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.MigrationRenderContext;
import io.nop.db.migration.api.MigrationStatement;
import io.nop.db.migration.api.RenderOutcome;
import io.nop.db.migration.core.EqlSupport;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.EqlChange;
import io.nop.orm.IOrmTemplate;
import io.nop.orm.eql.ICompiledSql;
import io.nop.orm.eql.ast.SqlStatementKind;

import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_EQL;
import static io.nop.db.migration.DbMigrationErrors.ARG_QUERY_SPACE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_INVALID_EQL;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE;

/**
 * Native {@code eql} handler.
 *
 * <p>Producer of the EQL data plane (WI18 Phase 1 / D1): the body is validated
 * at the shared syntax seam ({@link EqlSupport}: exactly one DML statement, no
 * runtime parameter markers), compiled against the ORM model through the
 * platform EQL compiler, and rendered as an executable {@link EqlStatement}
 * (dialect SQL + ordered binding parameters).</p>
 *
 * <p>Without an ORM runtime the compilation can not resolve entities, so the
 * render (plan) phase fails with the same typed error as {@code eqlCheck}
 * (D4): never a fallback to raw SQL, never a deferred execution-time failure.
 * The statement is executed later by the executor's EQL branch through
 * {@link IOrmTemplate} only.</p>
 */
public class EqlHandler implements IMigrationChangeHandler {

    @Override
    public String getChangeType() {
        return ChangeTypes.EQL;
    }

    @Override
    public Class<EqlChange> getChangeModelClass() {
        return EqlChange.class;
    }

    @Override
    public ChangeDeclarations getDeclarations() {
        return DefaultChangeContracts.declarationsFor(getChangeType());
    }

    @Override
    public void validate(DbChangeModel change, MigrationRenderContext context) {
        EqlSupport.requireSingleDml(((EqlChange) change).getBody(), change.getId());
    }

    @Override
    public RenderOutcome render(DbChangeModel change, MigrationRenderContext context) {
        EqlChange eqlChange = (EqlChange) change;
        String body = eqlChange.getBody();
        String changeId = change.getId();
        // the same syntax seam as the model validator: statement kind/count and
        // the parameter-marker rejection happen before any compilation
        EqlSupport.requireSingleDml(body, changeId);
        EqlSupport.requireNoParameters(body, changeId);

        MigrationContext migrationContext = context.getMigrationContext();
        IOrmTemplate ormTemplate = migrationContext.getOrmTemplate();
        if (ormTemplate == null) {
            // D4: plan-time typed rejection, the eqlCheck precedent - there is
            // no raw SQL fallback and no deferred execution-time failure
            throw new NopException(ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE)
                    .param(ARG_QUERY_SPACE, migrationContext.getQuerySpace())
                    .param(ARG_CHANGE_ID, changeId);
        }

        ICompiledSql compiled;
        try {
            // the same compile entry as eqlCheck preflight: resolves entity and
            // property names against the ORM model and produces the dialect SQL
            compiled = ormTemplate.getSessionFactory()
                    .compileSql("eql:" + changeId, body, false);
        } catch (NopException e) {
            if (ERR_DB_MIGRATION_INVALID_EQL.getErrorCode().equals(e.getErrorCode())) {
                throw e;
            }
            throw new NopException(ERR_DB_MIGRATION_INVALID_EQL, e)
                    .param(ARG_CHANGE_ID, changeId)
                    .param(ARG_EQL, body)
                    .param("detail", "EQL entity/column resolution failed: " + e.getMessage());
        }

        SqlStatementKind kind = compiled.getStatementKind();
        boolean dml = kind == SqlStatementKind.INSERT || kind == SqlStatementKind.UPSERT
                || kind == SqlStatementKind.UPDATE || kind == SqlStatementKind.DELETE;
        if (!dml) {
            throw EqlSupport.invalid(changeId,
                    "compiled statement kind " + kind + " is not a DML statement", body);
        }

        SQL sql = compiled.getSql();
        List<MigrationStatement> statements = List.of(
                new EqlStatement(sql.getText(), sql.getParams(), body));
        return RenderOutcome.of(statements);
    }
}
