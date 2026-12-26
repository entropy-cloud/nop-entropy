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
import io.nop.dao.DaoErrors;
import io.nop.dao.dialect.IDialect;
import io.nop.db.migration.api.ChangeDeclarations;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.api.DdlKind;
import io.nop.db.migration.api.DdlRendering;
import io.nop.db.migration.api.IInverseChangeGenerator;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.MigrationRenderContext;
import io.nop.db.migration.api.MigrationStatement;
import io.nop.db.migration.api.RenderOutcome;
import io.nop.db.migration.model.AlterColumnChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.orm.ddl.DdlSqlCreator;
import io.nop.orm.ddl.model.DdlColumnDef;

import java.util.ArrayList;
import java.util.Locale;
import java.util.Set;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_TYPE;
import static io.nop.db.migration.DbMigrationErrors.ARG_COLUMN_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_TABLE_NAME;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_EMPTY_STATEMENT;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_EXECUTION_FAILED;

/**
 * Native {@code alterColumn} handler. WI15 plan 2677 Phase 3: the DDL text comes
 * exclusively from the nop-orm {@link DdlSqlCreator} (input-model entry, xlib
 * {@code ModifyColumn} templates) via {@link MigrationDdlAdapter}; the
 * full-definition-dialect behavior check (F3) runs as a typed pre-check here.
 */
public class AlterColumnHandler implements IMigrationChangeHandler {
    public static final String CAPABILITY = "alterColumn";

    /**
     * F3/WI16 登记项：整列定义（full column definition）改列形态的方言精确前缀
     * 集合（MODIFY/ALTER COLUMN 替换整列定义，nullability/default 变更必须携带
     * 新类型）。这是模板无法封装的 pre-render 行为分流，按 D7 登记 WI16 输入
     * （能力位显式化），本 Phase 以精确名集合表达（RenameColumnHandler 先例）。
     */
    static final Set<String> FULL_DEFINITION_DIALECT_PREFIXES = Set.of("mysql", "mariadb", "oracle", "mssql");

    @Override
    public String getChangeType() {
        return ChangeTypes.ALTER_COLUMN;
    }

    @Override
    public Class<AlterColumnChange> getChangeModelClass() {
        return AlterColumnChange.class;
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
        AlterColumnChange alterColumn = (AlterColumnChange) change;
        if (StringHelper.isBlank(alterColumn.getTableName())) {
            throw RenderSupport.fieldRequired(context, change, "tableName");
        }
        if (StringHelper.isBlank(alterColumn.getColumnName())) {
            throw RenderSupport.fieldRequired(context, change, "columnName");
        }
        if (alterColumn.getNewType() == null && alterColumn.getNewNullable() == null
                && StringHelper.isBlank(alterColumn.getNewDefaultValue())
                && alterColumn.getNewDefaultString() == null && alterColumn.getNewDefaultNumeric() == null
                && alterColumn.getNewDefaultBoolean() == null && alterColumn.getNewDefaultDate() == null
                && alterColumn.getNewDefaultDateTime() == null) {
            throw RenderSupport.fieldRequired(context, change, "newType|newNullable|newDefault*");
        }
    }

    @Override
    public RenderOutcome render(DbChangeModel change, MigrationRenderContext context) {
        AlterColumnChange alterColumn = (AlterColumnChange) change;
        List<String> sqls;
        try {
            sqls = buildAlterColumnSqls(alterColumn, context.getDialect());
        } catch (NopException e) {
            e = RenderSupport.unwrapTemplateError(e);
            if (ERR_DB_MIGRATION_EXECUTION_FAILED.getErrorCode().equals(e.getErrorCode())
                    || DaoErrors.ERR_SQL_FEATURE_NOT_SUPPORTED.getErrorCode().equals(e.getErrorCode())) {
                throw RenderSupport.dialectUnsupported(context, CAPABILITY, e);
            }
            throw e;
        }
        if (sqls.isEmpty()) {
            throw new NopException(ERR_DB_MIGRATION_EMPTY_STATEMENT)
                    .param(ARG_CHANGE_ID, change.getId())
                    .param(ARG_CHANGE_TYPE, change.getType());
        }
        List<MigrationStatement> statements = new ArrayList<>(sqls.size());
        for (String sql : sqls) {
            if (StringHelper.isNotBlank(sql)) {
                statements.add(RenderSupport.ddl(context, change, DdlKind.ALTER_COLUMN, sql, null));
            }
        }
        if (statements.isEmpty()) {
            throw new NopException(ERR_DB_MIGRATION_EMPTY_STATEMENT)
                    .param(ARG_CHANGE_ID, change.getId())
                    .param(ARG_CHANGE_TYPE, change.getType());
        }
        return RenderOutcome.of(statements);
    }

    /**
     * WI15 Phase 3：F3 前置行为校验（整列定义方言：改 nullability/default 必须
     * 带新类型）+ 适配器 → {@link DdlSqlCreator#modifyColumn}（xlib ModifyColumn
     * 标签；PostgreSQL/H2 的按变更面拆分由方言模板表达）。
     */
    public static List<String> buildAlterColumnSqls(AlterColumnChange change, IDialect dialect) {
        Boolean newNullable = change.getNewNullable();
        // F3 前置校验（适配器渲染之前）：整列定义方言改 nullability/default 必须带新类型
        if (isFullDefinitionDialect(dialect) && change.getNewType() == null
                && (newNullable != null || hasNewDefault(change))) {
            throw new NopException(ERR_DB_MIGRATION_EXECUTION_FAILED)
                    .param(ARG_TABLE_NAME, change.getTableName())
                    .param(ARG_COLUMN_NAME,
                            change.getColumnName() + ": newType is required on this dialect to alter"
                                    + " nullability or default value");
        }

        DdlColumnDef[] pair = MigrationDdlAdapter.alterColumnPairOf(change);
        String sql = DdlSqlCreator.forDialect(dialect)
                .modifyColumn(pair[0].getOwnerEntityModel(), pair[0], pair[1]);
        return MigrationDdlAdapter.splitStatements(sql);
    }

    /**
     * 旧缺省值声明（legacy 裸字符串或类型化字面量）是否存在。
     */
    static boolean hasNewDefault(AlterColumnChange change) {
        return StringHelper.isNotBlank(change.getNewDefaultValue())
                || change.getNewDefaultString() != null || change.getNewDefaultNumeric() != null
                || change.getNewDefaultBoolean() != null || change.getNewDefaultDate() != null
                || change.getNewDefaultDateTime() != null;
    }

    /**
     * 整列定义改列形态的方言判定（WI16 输入：未来以能力位显式声明）。
     */
    static boolean isFullDefinitionDialect(IDialect dialect) {
        String name = dialect == null ? null : dialect.getName();
        if (name == null) {
            return false;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        for (String prefix : FULL_DEFINITION_DIALECT_PREFIXES) {
            if (lower.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public IInverseChangeGenerator getInverseGenerator() {
        return InverseGenerators::alterColumn;
    }
}
