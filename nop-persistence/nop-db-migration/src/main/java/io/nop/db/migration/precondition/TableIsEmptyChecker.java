package io.nop.db.migration.precondition;

import io.nop.core.resource.component.AbstractComponentModel;
import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.PreconditionExpect;
import io.nop.db.migration.model.TableIsEmptyPrecondition;

/**
 * {@code tableIsEmpty}: the count probe returns zero rows. {@code expect=notExists}
 * negates the same probe and therefore expresses "the table is not empty".
 */
public class TableIsEmptyChecker implements IPreconditionChecker {

    public static final String PRECONDITION_TYPE = "tableIsEmpty";

    @Override
    public String getPreconditionType() {
        return PRECONDITION_TYPE;
    }

    @Override
    public PreconditionCheckResult check(AbstractComponentModel precondition,
                                         PreconditionEvaluationContext context) {
        TableIsEmptyPrecondition empty = IPreconditionChecker.requireModel(precondition,
                TableIsEmptyPrecondition.class, PRECONDITION_TYPE, context);
        IJdbcTemplate jdbcTemplate = PreconditionJdbcAccess.requireJdbcTemplate(context);
        IDialect dialect = PreconditionJdbcAccess.requireDialect(context);

        long count = PreconditionTableCounts.countRows(jdbcTemplate, dialect, context.getQuerySpace(),
                empty.getSchemaName(), empty.getTableName(), context, empty.getId(), PRECONDITION_TYPE);

        return PreconditionCheckResult.of(PreconditionExpect.test(empty.getExpect(), count == 0));
    }
}
