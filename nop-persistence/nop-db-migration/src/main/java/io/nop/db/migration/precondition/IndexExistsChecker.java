package io.nop.db.migration.precondition;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.util.StringHelper;
import io.nop.core.resource.component.AbstractComponentModel;
import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.PreconditionExpect;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.model.IndexExistsPrecondition;

import static io.nop.db.migration.DbMigrationErrors.ARG_CAPABILITY;
import static io.nop.db.migration.DbMigrationErrors.ARG_DIALECT_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_INDEX_NAME;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_DIALECT_UNSUPPORTED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_INDEX_TABLE_REQUIRED;

public class IndexExistsChecker implements IPreconditionChecker {

    public static final String PRECONDITION_TYPE = "indexExists";

    private static final String CAPABILITY_EXISTS_INDEX = "existsIndex";

    @Override
    public String getPreconditionType() {
        return PRECONDITION_TYPE;
    }

    @Override
    public boolean check(AbstractComponentModel precondition, MigrationContext context) {
        if (!(precondition instanceof IndexExistsPrecondition)) {
            return false;
        }

        IndexExistsPrecondition iep = (IndexExistsPrecondition) precondition;
        String tableName = iep.getTableName();
        String indexName = iep.getIndexName();
        String schemaName = iep.getSchemaName();
        PreconditionExpect expect = iep.getExpect();
        if (expect == null) {
            expect = PreconditionExpect.EXISTS;
        }

        boolean exists = checkIndexExists(context.getJdbcTemplate(), context.getQuerySpace(),
                tableName, indexName, schemaName);

        // NOT_EXISTS is the negation of the same probe, never a separate query
        return expect == PreconditionExpect.EXISTS ? exists : !exists;
    }

    private boolean checkIndexExists(IJdbcTemplate jdbcTemplate, String querySpace, String tableName,
                                     String indexName, String schemaName) {
        if (StringHelper.isEmpty(tableName)) {
            // index metadata is table-scoped: an empty table name is "unknown",
            // which must never be reported as "index does not exist"
            throw new NopException(ERR_DB_MIGRATION_INDEX_TABLE_REQUIRED)
                    .param(ARG_INDEX_NAME, indexName);
        }
        try {
            // the platform abstraction owns the per-dialect metadata query
            return jdbcTemplate.existsIndex(querySpace, schemaName, tableName, indexName);
        } catch (UnsupportedOperationException e) {
            IDialect dialect = jdbcTemplate.getDialectForQuerySpace(querySpace);
            throw new NopException(ERR_DB_MIGRATION_DIALECT_UNSUPPORTED, e)
                    .param(ARG_DIALECT_NAME, dialect == null ? null : dialect.getName())
                    .param(ARG_CAPABILITY, CAPABILITY_EXISTS_INDEX);
        }
    }
}
