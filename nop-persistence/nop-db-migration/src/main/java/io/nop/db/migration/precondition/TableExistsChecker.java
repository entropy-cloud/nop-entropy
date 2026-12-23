package io.nop.db.migration.precondition;

import io.nop.core.resource.component.AbstractComponentModel;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.PreconditionExpect;
import io.nop.db.migration.model.TableExistsPrecondition;

/**
 * {@code tableExists}: the table metadata comes from the platform
 * {@link IJdbcTemplate#existsTable} probe. There is no hand-written
 * metadata query here.
 */
public class TableExistsChecker implements IPreconditionChecker {

    public static final String PRECONDITION_TYPE = "tableExists";

    private static final String CAPABILITY_EXISTS_TABLE = "existsTable";

    @Override
    public String getPreconditionType() {
        return PRECONDITION_TYPE;
    }

    @Override
    public PreconditionCheckResult check(AbstractComponentModel precondition,
                                         PreconditionEvaluationContext context) {
        TableExistsPrecondition tep = IPreconditionChecker.requireModel(precondition,
                TableExistsPrecondition.class, PRECONDITION_TYPE, context);
        IJdbcTemplate jdbcTemplate = PreconditionJdbcAccess.requireJdbcTemplate(context);
        String querySpace = context.getQuerySpace();

        boolean exists = PreconditionJdbcAccess.exists(jdbcTemplate, querySpace, CAPABILITY_EXISTS_TABLE,
                () -> jdbcTemplate.existsTable(querySpace, tep.getSchemaName(), tep.getTableName()));

        return PreconditionCheckResult.of(PreconditionExpect.test(tep.getExpect(), exists));
    }
}
