package io.nop.db.migration.precondition;

import io.nop.core.resource.component.AbstractComponentModel;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.PreconditionExpect;
import io.nop.db.migration.model.ForeignKeyExistsPrecondition;

/**
 * {@code foreignKeyExists}: the constraint metadata comes from the platform
 * {@link IJdbcTemplate#existsForeignKey} probe. There is no hand-written
 * metadata query here.
 */
public class ForeignKeyExistsChecker implements IPreconditionChecker {

    public static final String PRECONDITION_TYPE = "foreignKeyExists";

    private static final String CAPABILITY_EXISTS_FOREIGN_KEY = "existsForeignKey";

    @Override
    public String getPreconditionType() {
        return PRECONDITION_TYPE;
    }

    @Override
    public PreconditionCheckResult check(AbstractComponentModel precondition,
                                         PreconditionEvaluationContext context) {
        ForeignKeyExistsPrecondition fkep = IPreconditionChecker.requireModel(precondition,
                ForeignKeyExistsPrecondition.class, PRECONDITION_TYPE, context);
        IJdbcTemplate jdbcTemplate = PreconditionJdbcAccess.requireJdbcTemplate(context);
        String querySpace = context.getQuerySpace();

        boolean exists = PreconditionJdbcAccess.exists(jdbcTemplate, querySpace, CAPABILITY_EXISTS_FOREIGN_KEY,
                () -> jdbcTemplate.existsForeignKey(querySpace, fkep.getSchemaName(),
                        fkep.getTableName(), fkep.getConstraintName()));

        return PreconditionCheckResult.of(PreconditionExpect.test(fkep.getExpect(), exists));
    }
}
