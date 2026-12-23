/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.render;

import io.nop.commons.util.StringHelper;
import io.nop.db.migration.api.Atomicity;
import io.nop.db.migration.api.BeforeImageRequirement;
import io.nop.db.migration.api.ChangeDeclarations;
import io.nop.db.migration.api.GuardKind;
import io.nop.db.migration.api.IInverseChangeGenerator;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.MigrationRenderContext;
import io.nop.db.migration.api.ReplayClass;
import io.nop.db.migration.api.Reversibility;
import io.nop.db.migration.api.RenderOutcome;
import io.nop.db.migration.core.InverseDataChange;
import io.nop.db.migration.model.DbChangeModel;

import java.util.ArrayList;
import java.util.List;

/**
 * Internal handlers of the before-image driven data inverses (plan D3/B2).
 *
 * <p>They are registered in the same handler registry as the 18 public types but are not
 * part of the public change matrix: {@code DslModelParser} never produces their types and
 * {@code MigrationHandlerRegistry#getChangeTypes()} excludes them. Each one renders an
 * ordinary {@link io.nop.db.migration.api.DmlStatement}: identifiers escaped by the
 * dialect, every value a {@code ?} placeholder bound from the model's typed parameters.
 * There is no second execution path.</p>
 */
public final class InverseDataHandlers {

    private static final ChangeDeclarations DECLARATIONS = new ChangeDeclarations(
            GuardKind.NONE, ReplayClass.MANUAL, Atomicity.SINGLE_STATEMENT,
            Reversibility.IMPOSSIBLE, null, BeforeImageRequirement.NONE);

    private InverseDataHandlers() {
    }

    public static final class UpdateHandler implements IMigrationChangeHandler {
        @Override
        public String getChangeType() {
            return InverseDataChange.TYPE_UPDATE;
        }

        @Override
        public Class<? extends DbChangeModel> getChangeModelClass() {
            return InverseDataChange.class;
        }

        @Override
        public ChangeDeclarations getDeclarations() {
            return DECLARATIONS;
        }

        @Override
        public void validate(DbChangeModel change, MigrationRenderContext context) {
            InverseDataChange inverse = require(change, InverseDataChange.Kind.UPDATE);
            requireTable(inverse, context);
            if (inverse.getValues().isEmpty()) {
                throw RenderSupport.fieldRequired(context, change, "values");
            }
            if (inverse.getKeyValues().isEmpty()) {
                throw RenderSupport.fieldRequired(context, change, "keyValues");
            }
        }

        @Override
        public RenderOutcome render(DbChangeModel change, MigrationRenderContext context) {
            InverseDataChange inverse = (InverseDataChange) change;
            StringBuilder sql = new StringBuilder("UPDATE ");
            sql.append(context.getDialect().escapeSQLName(inverse.getTableName())).append(" SET ");
            List<Object> params = new ArrayList<>();
            for (int i = 0; i < inverse.getValues().size(); i++) {
                InverseDataChange.ColumnValue value = inverse.getValues().get(i);
                if (i > 0) {
                    sql.append(", ");
                }
                sql.append(context.getDialect().escapeSQLName(value.getName())).append(" = ?");
                params.add(value.getValue());
            }
            appendKeyPredicate(sql, params, inverse, context);
            return RenderOutcome.of(List.of(RenderSupport.dml(context, sql.toString(), params, false)));
        }

        @Override
        public IInverseChangeGenerator getInverseGenerator() {
            return null;
        }
    }

    public static final class DeleteHandler implements IMigrationChangeHandler {
        @Override
        public String getChangeType() {
            return InverseDataChange.TYPE_DELETE;
        }

        @Override
        public Class<? extends DbChangeModel> getChangeModelClass() {
            return InverseDataChange.class;
        }

        @Override
        public ChangeDeclarations getDeclarations() {
            return DECLARATIONS;
        }

        @Override
        public void validate(DbChangeModel change, MigrationRenderContext context) {
            InverseDataChange inverse = require(change, InverseDataChange.Kind.DELETE);
            requireTable(inverse, context);
            if (inverse.getKeyValues().isEmpty()) {
                throw RenderSupport.fieldRequired(context, change, "keyValues");
            }
        }

        @Override
        public RenderOutcome render(DbChangeModel change, MigrationRenderContext context) {
            InverseDataChange inverse = (InverseDataChange) change;
            StringBuilder sql = new StringBuilder("DELETE FROM ");
            sql.append(context.getDialect().escapeSQLName(inverse.getTableName()));
            List<Object> params = new ArrayList<>();
            appendKeyPredicate(sql, params, inverse, context);
            return RenderOutcome.of(List.of(RenderSupport.dml(context, sql.toString(), params, false)));
        }

        @Override
        public IInverseChangeGenerator getInverseGenerator() {
            return null;
        }
    }

    public static final class InsertHandler implements IMigrationChangeHandler {
        @Override
        public String getChangeType() {
            return InverseDataChange.TYPE_INSERT;
        }

        @Override
        public Class<? extends DbChangeModel> getChangeModelClass() {
            return InverseDataChange.class;
        }

        @Override
        public ChangeDeclarations getDeclarations() {
            return DECLARATIONS;
        }

        @Override
        public void validate(DbChangeModel change, MigrationRenderContext context) {
            InverseDataChange inverse = require(change, InverseDataChange.Kind.INSERT);
            requireTable(inverse, context);
            if (inverse.getValues().isEmpty()) {
                throw RenderSupport.fieldRequired(context, change, "values");
            }
        }

        @Override
        public RenderOutcome render(DbChangeModel change, MigrationRenderContext context) {
            InverseDataChange inverse = (InverseDataChange) change;
            StringBuilder sql = new StringBuilder("INSERT INTO ");
            sql.append(context.getDialect().escapeSQLName(inverse.getTableName())).append(" (");
            List<Object> params = new ArrayList<>();
            StringBuilder values = new StringBuilder();
            for (int i = 0; i < inverse.getValues().size(); i++) {
                InverseDataChange.ColumnValue value = inverse.getValues().get(i);
                if (i > 0) {
                    sql.append(", ");
                    values.append(", ");
                }
                sql.append(context.getDialect().escapeSQLName(value.getName()));
                values.append('?');
                params.add(value.getValue());
            }
            sql.append(") VALUES (").append(values).append(')');
            return RenderOutcome.of(List.of(RenderSupport.dml(context, sql.toString(), params, false)));
        }

        @Override
        public IInverseChangeGenerator getInverseGenerator() {
            return null;
        }
    }

    private static InverseDataChange require(DbChangeModel change, InverseDataChange.Kind kind) {
        if (!(change instanceof InverseDataChange) || ((InverseDataChange) change).getKind() != kind) {
            throw new IllegalArgumentException("expected an internal " + kind
                    + " inverse data change, got " + (change == null ? null : change.getType()));
        }
        return (InverseDataChange) change;
    }

    private static void requireTable(InverseDataChange inverse, MigrationRenderContext context) {
        if (StringHelper.isBlank(inverse.getTableName())) {
            throw RenderSupport.fieldRequired(context, inverse, "tableName");
        }
    }

    private static void appendKeyPredicate(StringBuilder sql, List<Object> params,
                                           InverseDataChange inverse, MigrationRenderContext context) {
        sql.append(" WHERE ");
        for (int i = 0; i < inverse.getKeyValues().size(); i++) {
            InverseDataChange.ColumnValue key = inverse.getKeyValues().get(i);
            if (i > 0) {
                sql.append(" AND ");
            }
            sql.append(context.getDialect().escapeSQLName(key.getName()));
            if (key.getValue() == null) {
                sql.append(" IS NULL");
            } else {
                sql.append(" = ?");
                params.add(key.getValue());
            }
        }
    }
}
