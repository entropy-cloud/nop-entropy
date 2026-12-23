package io.nop.db.migration.precondition;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.util.StringHelper;
import io.nop.core.resource.component.AbstractComponentModel;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.PreconditionExpect;
import io.nop.db.migration.model.IndexExistsPrecondition;

import static io.nop.db.migration.DbMigrationErrors.ARG_INDEX_NAME;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_INDEX_TABLE_REQUIRED;

/**
 * {@code indexExists}: the index metadata comes from the platform
 * {@link IJdbcTemplate#existsIndex} probe. Index metadata is table-scoped, so an empty
 * table name is an unknown answer - a typed error, never "the index does not exist".
 */
public class IndexExistsChecker implements IPreconditionChecker {

    public static final String PRECONDITION_TYPE = "indexExists";

    private static final String CAPABILITY_EXISTS_INDEX = "existsIndex";

    @Override
    public String getPreconditionType() {
        return PRECONDITION_TYPE;
    }

    @Override
    public PreconditionCheckResult check(AbstractComponentModel precondition,
                                         PreconditionEvaluationContext context) {
        IndexExistsPrecondition iep = IPreconditionChecker.requireModel(precondition,
                IndexExistsPrecondition.class, PRECONDITION_TYPE, context);
        String tableName = iep.getTableName();
        String indexName = iep.getIndexName();
        String schemaName = iep.getSchemaName();

        if (StringHelper.isEmpty(tableName)) {
            // index metadata is table-scoped: an empty table name is "unknown",
            // which must never be reported as "index does not exist"
            throw new NopException(ERR_DB_MIGRATION_INDEX_TABLE_REQUIRED)
                    .param(ARG_INDEX_NAME, indexName);
        }
        IJdbcTemplate jdbcTemplate = PreconditionJdbcAccess.requireJdbcTemplate(context);
        String querySpace = context.getQuerySpace();

        boolean exists = PreconditionJdbcAccess.exists(jdbcTemplate, querySpace, CAPABILITY_EXISTS_INDEX,
                () -> jdbcTemplate.existsIndex(querySpace, schemaName, tableName, indexName));

        // NOT_EXISTS is the negation of the same probe, never a separate query
        return PreconditionCheckResult.of(PreconditionExpect.test(iep.getExpect(), exists));
    }
}
