package io.nop.db.migration.precondition;

import io.nop.core.resource.component.AbstractComponentModel;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.PreconditionExpect;
import io.nop.db.migration.model.ViewExistsPrecondition;

/**
 * {@code viewExists}: the view metadata comes from the platform
 * {@link IJdbcTemplate#existsView} probe. An unsupported dialect is a typed error,
 * never "the view does not exist".
 */
public class ViewExistsChecker implements IPreconditionChecker {

    public static final String PRECONDITION_TYPE = "viewExists";

    private static final String CAPABILITY_EXISTS_VIEW = "existsView";

    @Override
    public String getPreconditionType() {
        return PRECONDITION_TYPE;
    }

    @Override
    public PreconditionCheckResult check(AbstractComponentModel precondition,
                                         PreconditionEvaluationContext context) {
        ViewExistsPrecondition vep = IPreconditionChecker.requireModel(precondition,
                ViewExistsPrecondition.class, PRECONDITION_TYPE, context);
        IJdbcTemplate jdbcTemplate = PreconditionJdbcAccess.requireJdbcTemplate(context);
        String querySpace = context.getQuerySpace();

        boolean exists = PreconditionJdbcAccess.exists(jdbcTemplate, querySpace, CAPABILITY_EXISTS_VIEW,
                () -> jdbcTemplate.existsView(querySpace, vep.getSchemaName(), vep.getViewName()));

        // NOT_EXISTS is the negation of the same probe, never a second query
        return PreconditionCheckResult.of(PreconditionExpect.test(vep.getExpect(), exists));
    }
}
