package io.nop.db.migration.precondition;

import io.nop.api.core.exceptions.NopException;
import io.nop.core.resource.component.AbstractComponentModel;
import io.nop.db.migration.model.DbPreconditionModel;

import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_PRECONDITION_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID;

/**
 * One leaf precondition checker.
 *
 * <p>The result is structured (satisfied plus an optional message) so the evaluator can
 * express {@code onFail} and diagnostics. Exceptions always propagate: a checker must
 * never turn an error into "not satisfied", otherwise {@code CONTINUE} / {@code WARN}
 * would swallow it.</p>
 */
public interface IPreconditionChecker {

    String getPreconditionType();

    PreconditionCheckResult check(AbstractComponentModel precondition,
                                   PreconditionEvaluationContext context);

    /**
     * Requires the model to be of the checker's type. A mismatch is a typed model
     * error, never {@code false}: a checker that cannot read its model must not report
     * the condition as unsatisfied.
     */
    static <T extends DbPreconditionModel> T requireModel(AbstractComponentModel precondition,
                                                          Class<T> expected, String checkerType,
                                                          PreconditionEvaluationContext context) {
        if (!expected.isInstance(precondition)) {
            String id = precondition instanceof DbPreconditionModel
                    ? ((DbPreconditionModel) precondition).getId() : null;
            throw invalidModel(context, id, "checker [" + checkerType + "] cannot evaluate model ["
                    + (precondition == null ? "null" : precondition.getClass().getName())
                    + "], expected [" + expected.getName() + "]");
        }
        return expected.cast(precondition);
    }

    /**
     * A typed model-value error: a mandatory value is unusable, an identifier is not a
     * plain SQL identifier, or a range is inverted. It is never a boolean answer.
     */
    static NopException invalidModel(PreconditionEvaluationContext context, String id, String detail) {
        return new NopException(ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID)
                .param(ARG_VERSION, context == null ? null : context.getVersion())
                .param(ARG_PRECONDITION_ID, id)
                .param(ARG_DETAIL, detail);
    }
}
