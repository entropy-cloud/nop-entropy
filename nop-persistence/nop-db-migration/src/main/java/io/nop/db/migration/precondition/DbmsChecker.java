package io.nop.db.migration.precondition;

import io.nop.core.resource.component.AbstractComponentModel;
import io.nop.dao.dialect.IDialect;
import io.nop.db.migration.DbTypeNames;
import io.nop.db.migration.PreconditionExpect;
import io.nop.db.migration.model.DbmsPrecondition;

import java.util.Set;

/**
 * {@code dbms}: the current dialect family, normalized by the single
 * {@link DbTypeNames} table, is compared with the declared set. It is a user selector,
 * not a rendering branch: no dialect capability bit is consulted, and an unmatched
 * name is an ordinary {@code false} (the dialect set is open).
 */
public class DbmsChecker implements IPreconditionChecker {

    public static final String PRECONDITION_TYPE = "dbms";

    @Override
    public String getPreconditionType() {
        return PRECONDITION_TYPE;
    }

    @Override
    public PreconditionCheckResult check(AbstractComponentModel precondition,
                                         PreconditionEvaluationContext context) {
        DbmsPrecondition dbms = IPreconditionChecker.requireModel(precondition,
                DbmsPrecondition.class, PRECONDITION_TYPE, context);
        IDialect dialect = PreconditionJdbcAccess.requireDialect(context);

        Set<String> dbTypes = dbms.getDbTypes();
        if (dbTypes == null || dbTypes.isEmpty()) {
            throw IPreconditionChecker.invalidModel(context, dbms.getId(),
                    "dbms requires a non-empty dbTypes set");
        }

        String currentDbType = DbTypeNames.normalizeDbType(dialect.getName());
        boolean matched = false;
        for (String dbType : dbTypes) {
            if (currentDbType != null && currentDbType.equals(DbTypeNames.normalizeDbType(dbType))) {
                matched = true;
            }
        }
        return PreconditionCheckResult.of(PreconditionExpect.test(dbms.getExpect(), matched));
    }
}
