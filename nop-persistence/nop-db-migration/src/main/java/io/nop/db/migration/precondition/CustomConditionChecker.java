package io.nop.db.migration.precondition;

import io.nop.api.core.exceptions.NopException;
import io.nop.core.lang.eval.IEvalScope;
import io.nop.core.resource.component.AbstractComponentModel;
import io.nop.db.migration.PreconditionExpect;
import io.nop.db.migration.model.CustomConditionPrecondition;
import io.nop.xlang.api.XLang;

import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_PRECONDITION_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID;

public class CustomConditionChecker implements IPreconditionChecker {

    public static final String PRECONDITION_TYPE = "customCondition";

    @Override
    public String getPreconditionType() {
        return PRECONDITION_TYPE;
    }

    @Override
    public PreconditionCheckResult check(AbstractComponentModel precondition, PreconditionEvaluationContext context) {
        CustomConditionPrecondition ccp = IPreconditionChecker.requireModel(precondition,
                CustomConditionPrecondition.class, PRECONDITION_TYPE, context);

        if (ccp.getExpression() == null) {
            // the xdef keeps the expression optional; an empty expression is a typed
            // checker failure, never "condition satisfied"
            throw new NopException(ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID)
                    .param(ARG_VERSION, context == null ? null : context.getVersion())
                    .param(ARG_PRECONDITION_ID, ccp.getId())
                    .param(ARG_DETAIL, "customCondition requires a non-empty XPL expression");
        }

        IEvalScope scope = XLang.newEvalScope();
        // the legacy names stay readable; context is a read-only getter view and
        // jdbcTemplate is a default-deny query facade (D9)
        scope.setLocalValue("context",
                new ReadOnlyMigrationContext(context == null ? null : context.getMigrationContext()));
        scope.setLocalValue("jdbcTemplate",
                PreconditionJdbcTemplates.readOnly(context == null ? null : context.getJdbcTemplate()));
        scope.setLocalValue("dialect", context == null ? null : context.getDialect());
        scope.setLocalValue("change", ccp);

        Object result = ccp.getExpression().invoke(scope);

        boolean conditionMet = Boolean.TRUE.equals(result);

        return PreconditionCheckResult.of(PreconditionExpect.test(ccp.getExpect(), conditionMet));
    }
}
