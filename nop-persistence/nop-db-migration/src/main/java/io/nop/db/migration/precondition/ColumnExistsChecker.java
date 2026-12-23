package io.nop.db.migration.precondition;

import io.nop.core.resource.component.AbstractComponentModel;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.PreconditionExpect;
import io.nop.db.migration.model.ColumnExistsPrecondition;

/**
 * {@code columnExists}: the column metadata comes from the platform
 * {@link IJdbcTemplate#existsColumn} probe. There is no hand-written
 * metadata query here.
 */
public class ColumnExistsChecker implements IPreconditionChecker {

    public static final String PRECONDITION_TYPE = "columnExists";

    private static final String CAPABILITY_EXISTS_COLUMN = "existsColumn";

    @Override
    public String getPreconditionType() {
        return PRECONDITION_TYPE;
    }

    @Override
    public PreconditionCheckResult check(AbstractComponentModel precondition,
                                         PreconditionEvaluationContext context) {
        ColumnExistsPrecondition cep = IPreconditionChecker.requireModel(precondition,
                ColumnExistsPrecondition.class, PRECONDITION_TYPE, context);
        IJdbcTemplate jdbcTemplate = PreconditionJdbcAccess.requireJdbcTemplate(context);
        String querySpace = context.getQuerySpace();

        boolean exists = PreconditionJdbcAccess.exists(jdbcTemplate, querySpace, CAPABILITY_EXISTS_COLUMN,
                () -> jdbcTemplate.existsColumn(querySpace, cep.getSchemaName(),
                        cep.getTableName(), cep.getColumnName()));

        return PreconditionCheckResult.of(PreconditionExpect.test(cep.getExpect(), exists));
    }
}
