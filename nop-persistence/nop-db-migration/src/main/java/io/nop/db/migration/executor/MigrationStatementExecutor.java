/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.executor;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.metrics.GlobalMeterRegistry;
import io.nop.core.lang.sql.SQL;
import io.nop.db.migration.api.DdlStatement;
import io.nop.db.migration.api.DmlStatement;
import io.nop.db.migration.api.EscapeHatchSource;
import io.nop.db.migration.api.EscapeHatchStatement;
import io.nop.db.migration.api.EqlStatement;
import io.nop.db.migration.api.MigrationStatement;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.core.MigrationMetrics;
import io.nop.db.migration.model.CustomChange;
import io.nop.db.migration.model.ScriptChange;
import io.nop.db.migration.ScriptDryRun;
import io.nop.orm.IOrmTemplate;

import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ARG_QUERY_SPACE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_EXECUTION_FAILED;

/**
 * The statement execution seam (D9): it executes the ordered statements
 * through {@link io.nop.dao.jdbc.IJdbcTemplate} only, binds parameters through
 * the {@link SQL} object, and never renders. It has no renderer field or
 * parameter and never opens a connection or manages a transaction.
 *
 * <p>The one exception is the EQL kind (WI18 Phase 1 / D1): an {@link EqlStatement}
 * is executed only through {@link IOrmTemplate} (the {@code ISqlExecutor} update
 * variant), which compiles the source EQL through the platform EQL compiler and
 * dispatches the dialect SQL with its bound parameters through the {@link SQL}
 * binding API. EQL statements are never re-rendered or re-validated here, and
 * their SQL text is never concatenated or routed through the raw JDBC
 * template.</p>
 */
public class MigrationStatementExecutor {

    public void executeAll(List<MigrationStatement> statements, MigrationContext context) {
        if (statements == null) {
            return;
        }
        for (MigrationStatement statement : statements) {
            execute(statement, context);
        }
    }

    public void execute(MigrationStatement statement, MigrationContext context) {
        if (statement == null) {
            throw new NopException(ERR_DB_MIGRATION_EXECUTION_FAILED)
                    .param(ARG_VERSION, (String) null)
                    .param(ARG_DETAIL, "statement is null");
        }
        switch (statement.getKind()) {
            case DDL:
                executeSql(((DdlStatement) statement).getSql(), ((DdlStatement) statement).getParams(),
                        "migration-ddl", context);
                break;
            case DML:
                executeSql(((DmlStatement) statement).getSql(), ((DmlStatement) statement).getParams(),
                        "migration-dml", context);
                break;
            case EQL:
                executeEql((EqlStatement) statement, context);
                break;
            case ESCAPE_HATCH:
                executeEscapeHatch((EscapeHatchStatement) statement, context);
                break;
            default:
                throw new NopException(ERR_DB_MIGRATION_EXECUTION_FAILED)
                        .param(ARG_VERSION, (String) null)
                        .param(ARG_DETAIL, "unknown statement kind: " + statement.getKind());
        }
    }

    private void executeSql(String sqlText, List<Object> params, String name, MigrationContext context) {
        SQL.SqlBuilder builder = SQL.begin()
                .querySpace(context.getQuerySpace())
                .name(name)
                .sqlWithParams(sqlText, params == null ? List.of() : params);
        context.getJdbcTemplate().executeUpdate(builder.end());
    }

    private void executeEql(EqlStatement statement, MigrationContext context) {
        IOrmTemplate ormTemplate = context.getOrmTemplate();
        if (ormTemplate == null) {
            // D4: unreachable when the migration went through the plan phase
            // (the renderer already rejected it there); kept typed so a direct
            // executor call can not fall through to raw SQL
            throw new NopException(ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE)
                    .param(ARG_QUERY_SPACE, context.getQuerySpace());
        }
        SQL sql = SQL.begin()
                .querySpace(context.getQuerySpace())
                .name("migration-eql")
                .sql(statement.getSourceEql())
                .end();
        ormTemplate.executeUpdate(sql);
    }

    private void executeEscapeHatch(EscapeHatchStatement statement, MigrationContext context) {
        if (statement.getSource() == EscapeHatchSource.SQL) {
            SQL.SqlBuilder builder = SQL.begin()
                    .querySpace(context.getQuerySpace())
                    .name("migration-sql")
                    .sqlWithParams(statement.getPayload(), List.of());
            SQL sql = builder.end();
            if (statement.isMultiStatement()) {
                context.getJdbcTemplate().executeMultiSql(sql);
            } else {
                context.getJdbcTemplate().executeUpdate(sql);
            }
            // design 04 §11: every sql escape-hatch use is counted (Phase 4 unsafe-sql meter)
            GlobalMeterRegistry.instance().counter(MigrationMetrics.METRIC_UNSAFE_SQL).increment();
            return;
        }
        if (statement.getSource() == EscapeHatchSource.SCRIPT) {
            if (!(statement.getInput() instanceof ScriptChange)) {
                throw new NopException(ERR_DB_MIGRATION_EXECUTION_FAILED)
                        .param(ARG_VERSION, (String) null)
                        .param(ARG_DETAIL, "a script escape hatch must carry a ScriptChange model");
            }
            ScriptChange script = (ScriptChange) statement.getInput();
            boolean dryRun = context.isDryRun();
            // D3/D8: under a dry run the default strategy (skip) executes nothing;
            // the plan reports the skip. dryRun="execute" runs the body with
            // isDryRun=true (the explicit zero-write carve-out) and writes no ledger
            // row (the engine never executes statements under a dry-run context, so
            // this branch is the defensive seam for direct callers).
            if (dryRun && ScriptDryRun.effective(script.getDryRun()) == ScriptDryRun.SKIP) {
                return;
            }
            // the execution joins the transaction of the running change (D7): the
            // engine's unit transaction is already opened around executeChange, so
            // the runner opens no transaction of its own (migration unit seam
            // MigrationTransactionCoordinator.runUnit, P2 落点裁定: join).
            ScriptChangeRunner.run(script, context, context.getDialect(),
                    statement.getVersion(), dryRun);
            return;
        }
        if (!(statement.getInput() instanceof CustomChange)) {
            throw new NopException(ERR_DB_MIGRATION_EXECUTION_FAILED)
                    .param(ARG_VERSION, (String) null)
                    .param(ARG_DETAIL, "a customChange escape hatch must carry a CustomChange model");
        }
        CustomChangeRunner.run((CustomChange) statement.getInput(), context, context.getDialect());
    }
}
