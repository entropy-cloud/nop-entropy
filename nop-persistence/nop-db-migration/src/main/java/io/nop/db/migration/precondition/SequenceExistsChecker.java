package io.nop.db.migration.precondition;

import io.nop.core.resource.component.AbstractComponentModel;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.PreconditionExpect;
import io.nop.db.migration.model.SequenceExistsPrecondition;

/**
 * {@code sequenceExists}: the sequence metadata comes from the platform
 * {@link IJdbcTemplate#existsSequence} probe. An unsupported dialect is a typed
 * error, never "the sequence does not exist".
 */
public class SequenceExistsChecker implements IPreconditionChecker {

    public static final String PRECONDITION_TYPE = "sequenceExists";

    private static final String CAPABILITY_EXISTS_SEQUENCE = "existsSequence";

    @Override
    public String getPreconditionType() {
        return PRECONDITION_TYPE;
    }

    @Override
    public PreconditionCheckResult check(AbstractComponentModel precondition,
                                         PreconditionEvaluationContext context) {
        SequenceExistsPrecondition sep = IPreconditionChecker.requireModel(precondition,
                SequenceExistsPrecondition.class, PRECONDITION_TYPE, context);
        IJdbcTemplate jdbcTemplate = PreconditionJdbcAccess.requireJdbcTemplate(context);
        String querySpace = context.getQuerySpace();

        boolean exists = PreconditionJdbcAccess.exists(jdbcTemplate, querySpace, CAPABILITY_EXISTS_SEQUENCE,
                () -> jdbcTemplate.existsSequence(querySpace, sep.getSchemaName(), sep.getSequenceName()));

        return PreconditionCheckResult.of(PreconditionExpect.test(sep.getExpect(), exists));
    }
}
