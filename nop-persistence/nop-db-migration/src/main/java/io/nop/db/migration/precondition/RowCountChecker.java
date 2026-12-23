package io.nop.db.migration.precondition;

import io.nop.core.resource.component.AbstractComponentModel;
import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.PreconditionExpect;
import io.nop.db.migration.model.RowCountPrecondition;

/**
 * {@code rowCount}: {@code min <= count <= max} (either bound optional, at least one
 * required). An inverted range is a typed model error, and {@code expect} negates the
 * range result.
 */
public class RowCountChecker implements IPreconditionChecker {

    public static final String PRECONDITION_TYPE = "rowCount";

    @Override
    public String getPreconditionType() {
        return PRECONDITION_TYPE;
    }

    @Override
    public PreconditionCheckResult check(AbstractComponentModel precondition,
                                         PreconditionEvaluationContext context) {
        RowCountPrecondition rowCount = IPreconditionChecker.requireModel(precondition,
                RowCountPrecondition.class, PRECONDITION_TYPE, context);
        Long min = rowCount.getMin();
        Long max = rowCount.getMax();
        if (min == null && max == null) {
            throw IPreconditionChecker.invalidModel(context, rowCount.getId(),
                    "rowCount requires at least one of min / max");
        }
        if (min != null && max != null && min > max) {
            throw IPreconditionChecker.invalidModel(context, rowCount.getId(),
                    "rowCount min [" + min + "] must not be greater than max [" + max + "]");
        }
        IJdbcTemplate jdbcTemplate = PreconditionJdbcAccess.requireJdbcTemplate(context);
        IDialect dialect = PreconditionJdbcAccess.requireDialect(context);

        long count = PreconditionTableCounts.countRows(jdbcTemplate, dialect, context.getQuerySpace(),
                rowCount.getSchemaName(), rowCount.getTableName(), context, rowCount.getId(),
                PRECONDITION_TYPE);

        boolean inRange = (min == null || count >= min) && (max == null || count <= max);
        return PreconditionCheckResult.of(PreconditionExpect.test(rowCount.getExpect(), inRange));
    }
}
