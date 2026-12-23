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
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DropViewChange;

import java.util.List;

/**
 * Native {@code dropView} handler. The DDL text is still the migrated legacy
 * construction: {@code ddl.xlib} has no {@code DropView} tag yet (WI15).
 */
public class DropViewHandler implements IMigrationChangeHandler {

    @Override
    public String getChangeType() {
        return ChangeTypes.DROP_VIEW;
    }

    @Override
    public Class<DropViewChange> getChangeModelClass() {
        return DropViewChange.class;
    }

    @Override
    public ChangeDeclarations getDeclarations() {
        return DefaultChangeContracts.declarationsFor(getChangeType());
    }

    @Override
    public DdlRendering getDdlRendering() {
        return DdlRendering.transitional("DropView");
    }

    @Override
    public void validate(DbChangeModel change, MigrationRenderContext context) {
        if (StringHelper.isBlank(((DropViewChange) change).getName())) {
            throw RenderSupport.fieldRequired(context, change, "name");
        }
    }

    @Override
    public RenderOutcome render(DbChangeModel change, MigrationRenderContext context) {
        DropViewChange dropView = (DropViewChange) change;
        return RenderOutcome.of(List.of(RenderSupport.ddl(context, change, DdlKind.DROP_VIEW,
                buildDropViewSql(dropView, context.getDialect()), null)));
    }

    /**
     * Existence guard: an absent view means the drop is already satisfied.
     */
    @Override
    public GuardOutcome evaluateGuard(DbChangeModel change, GuardEvaluationContext context) {
        DropViewChange dropView = (DropViewChange) change;
        if (StringHelper.isBlank(dropView.getName())) {
            return GuardOutcome.unsatisfied();
        }
        return GuardSupport.absentGuard(context.existsView(dropView.getSchemaName(), dropView.getName()),
                "view " + dropView.getName());
    }

    public static String buildDropViewSql(DropViewChange change, IDialect dialect) {
        return "DROP VIEW " + dialect.escapeSQLName(change.getName());
    }

    @Override
    public IInverseChangeGenerator getInverseGenerator() {
        return InverseGenerators::dropView;
    }
}
