package io.nop.db.migration.precondition;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.util.StringHelper;
import io.nop.core.resource.component.AbstractComponentModel;
import io.nop.db.migration.IMigrationHistoryView;
import io.nop.db.migration.PreconditionExpect;
import io.nop.db.migration.model.ChangeSetAppliedPrecondition;

import static io.nop.db.migration.DbMigrationErrors.ARG_PRECONDITION_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_PRECONDITION_TYPE;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_HISTORY_UNAVAILABLE;

/**
 * {@code changeSetApplied}: whether the version is already applied (history exists and
 * its state is applied - {@code SUCCEEDED} or {@code MARKED_RAN}). It reads the
 * command's read-only history view, never the ledger entities and never JDBC.
 *
 * <p>A missing view is a typed error, and an unknown stored state is rejected by the
 * view itself: neither is ever reported as "not applied".</p>
 */
public class ChangeSetAppliedChecker implements IPreconditionChecker {

    public static final String PRECONDITION_TYPE = "changeSetApplied";

    @Override
    public String getPreconditionType() {
        return PRECONDITION_TYPE;
    }

    @Override
    public PreconditionCheckResult check(AbstractComponentModel precondition,
                                         PreconditionEvaluationContext context) {
        ChangeSetAppliedPrecondition applied = IPreconditionChecker.requireModel(precondition,
                ChangeSetAppliedPrecondition.class, PRECONDITION_TYPE, context);
        if (StringHelper.isBlank(applied.getVersion())) {
            throw IPreconditionChecker.invalidModel(context, applied.getId(),
                    "changeSetApplied requires a version");
        }

        IMigrationHistoryView historyView = context == null ? null : context.getHistoryView();
        if (historyView == null) {
            throw new NopException(ERR_DB_MIGRATION_PRECONDITION_HISTORY_UNAVAILABLE)
                    .param(ARG_PRECONDITION_ID, applied.getId())
                    .param(ARG_PRECONDITION_TYPE, PRECONDITION_TYPE)
                    .param(ARG_VERSION, context == null ? null : context.getVersion());
        }

        // isApplied validates the stored state token: an unknown state is a typed
        // error inside the view, never "false"
        boolean isApplied = historyView.isApplied(applied.getVersion());
        return PreconditionCheckResult.of(PreconditionExpect.test(applied.getExpect(), isApplied));
    }
}
