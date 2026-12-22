/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.util.StringHelper;
import io.nop.db.migration.api.GuardEvaluationContext;
import io.nop.db.migration.api.GuardKind;
import io.nop.db.migration.api.GuardOutcome;
import io.nop.db.migration.api.GuardResult;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.model.DbChangeModel;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_TYPE;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_INVALID_HANDLER_DECLARATION;

/**
 * The single guard evaluation rule (D5): it decides whether a handler is asked at all and
 * how the three error kinds are classified.
 *
 * <ul>
 *   <li>{@code guardKind=NONE}: no guard exists, nothing is evaluated. This is not an
 *       {@code UNKNOWN} result: "no guard" and "undecidable guard" are different facts and
 *       neither is replayable evidence.</li>
 *   <li>{@link UnsupportedOperationException}: the platform interface (or the handler) is
 *       unsupported, so existence can not be decided: {@link GuardResult#UNKNOWN}.</li>
 *   <li>Insufficient metadata without an exception (for example an existing table whose
 *       column metadata is empty): the handler answers {@link GuardResult#CONFLICT}; this
 *       class only rejects a malformed answer.</li>
 *   <li>Database / permission / IO errors are not caught here: they propagate unchanged and
 *       are never translated into a guard result.</li>
 * </ul>
 */
public final class MigrationGuardEvaluator {
    private MigrationGuardEvaluator() {
    }

    /**
     * Evaluates the guard of one change.
     *
     * @return {@code null} when the handler declares no guard ({@code guardKind=NONE});
     * otherwise a complete four-valued outcome
     */
    public static GuardOutcome evaluate(IMigrationChangeHandler handler, DbChangeModel change,
                                        GuardEvaluationContext context) {
        if (handler.getDeclarations().getGuardKind() == GuardKind.NONE) {
            return null;
        }

        GuardOutcome outcome;
        try {
            outcome = handler.evaluateGuard(change, context);
        } catch (UnsupportedOperationException e) {
            // the interface is unsupported: undecidable, not a conflict and not a success
            return GuardOutcome.unknown("the platform interface is unsupported: " + e);
        }

        if (outcome == null) {
            throw invalidDeclaration(handler, "the guard returned no outcome");
        }
        if (outcome.getResult() == GuardResult.CONFLICT
                && (StringHelper.isBlank(outcome.getExpected()) || StringHelper.isBlank(outcome.getActual()))) {
            throw invalidDeclaration(handler, "a CONFLICT guard must report expected and actual");
        }
        return outcome;
    }

    private static NopException invalidDeclaration(IMigrationChangeHandler handler, String detail) {
        return new NopException(ERR_DB_MIGRATION_INVALID_HANDLER_DECLARATION)
                .param(ARG_CHANGE_TYPE, handler.getChangeType())
                .param(ARG_DETAIL, detail);
    }
}
