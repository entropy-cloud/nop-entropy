package io.nop.db.migration.precondition;

import io.nop.api.core.exceptions.NopException;
import io.nop.core.lang.sql.SQL;
import io.nop.core.resource.component.AbstractComponentModel;
import io.nop.db.migration.PreconditionExpect;
import io.nop.db.migration.core.EqlSupport;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.model.DbPreconditionModel;
import io.nop.db.migration.model.EqlCheckPrecondition;
import io.nop.db.migration.model.IPreconditionContainer;
import io.nop.orm.IOrmTemplate;
import io.nop.orm.eql.ICompiledSql;
import io.nop.orm.eql.ast.SqlStatementKind;

import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_EQL;
import static io.nop.db.migration.DbMigrationErrors.ARG_PRECONDITION_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_QUERY_SPACE;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_INVALID_EQL;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE;

/**
 * {@code eqlCheck}: one read-only EQL SELECT, executed only through the command's
 * {@link IOrmTemplate} (which compiles the EQL against the ORM model and runs it through
 * an ORM session). There is no fallback to raw SQL through the JDBC template.
 *
 * <p>Existence semantics: at least one returned row means the condition holds, zero
 * rows means it does not; {@code expect=notExists} negates that. Note that an aggregate
 * query such as {@code count(*)} always returns one row - write a predicate returning
 * zero rows when the decision depends on a value.</p>
 *
 * <p>Entity and column resolution happens at plan time in {@link #preflight}: the EQL is
 * compiled against the ORM model before the changeset executes, so an unresolvable
 * entity or property is a typed error, not a runtime {@code false}.</p>
 */
public class EqlCheckChecker implements IPreconditionChecker {

    public static final String PRECONDITION_TYPE = "eqlCheck";

    private static final String ARG_EQL_DETAIL = "detail";

    @Override
    public String getPreconditionType() {
        return PRECONDITION_TYPE;
    }

    @Override
    public PreconditionCheckResult check(AbstractComponentModel precondition,
                                         PreconditionEvaluationContext context) {
        EqlCheckPrecondition eqlCheck = IPreconditionChecker.requireModel(precondition,
                EqlCheckPrecondition.class, PRECONDITION_TYPE, context);
        String body = eqlCheck.getBody();
        // the checker repeats the kind/count/parameter validation: a checker-level
        // caller may not have gone through the model validator
        EqlSupport.requireSingleSelect(body, eqlCheck.getId());
        EqlSupport.requireNoParameters(body, eqlCheck.getId());

        IOrmTemplate ormTemplate = requireOrmTemplate(context == null ? null : context.getOrmTemplate(),
                context == null ? null : context.getQuerySpace());

        SQL sql = SQL.begin()
                .name("eqlCheck:" + eqlCheck.getId())
                .querySpace(context.getQuerySpace())
                .sql(body)
                .end();
        boolean hasRow = ormTemplate.exists(sql);

        return PreconditionCheckResult.of(PreconditionExpect.test(eqlCheck.getExpect(), hasRow));
    }

    /**
     * Plan-time preflight: compiles every {@code eqlCheck} of the tree against the ORM
     * model. Compilation resolves entity names and property paths (columns), and rejects
     * EQL that needs runtime parameters, which this work item does not support.
     *
     * @param nodes   the precondition tree roots of one migration
     * @param context the command context (its ORM template is the only compiler)
     * @param version the migration version, for error location
     */
    public static void preflight(List<DbPreconditionModel> nodes, MigrationContext context, String version) {
        if (nodes == null) {
            return;
        }
        for (DbPreconditionModel node : nodes) {
            preflightNode(node, context, version);
        }
    }

    private static void preflightNode(DbPreconditionModel node, MigrationContext context, String version) {
        if (node == null) {
            throw new NopException(ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID)
                    .param(ARG_VERSION, version)
                    .param(ARG_PRECONDITION_ID, (String) null)
                    .param(ARG_DETAIL, "precondition node is null");
        }
        if (node instanceof IPreconditionContainer) {
            List<DbPreconditionModel> children = ((IPreconditionContainer) node).getPreconditions();
            if (children != null) {
                for (DbPreconditionModel child : children) {
                    preflightNode(child, context, version);
                }
            }
            return;
        }
        if (node instanceof EqlCheckPrecondition) {
            preflightEqlCheck((EqlCheckPrecondition) node, context);
        }
    }

    private static void preflightEqlCheck(EqlCheckPrecondition eqlCheck, MigrationContext context) {
        String body = eqlCheck.getBody();
        EqlSupport.requireSingleSelect(body, eqlCheck.getId());
        EqlSupport.requireNoParameters(body, eqlCheck.getId());

        IOrmTemplate ormTemplate = requireOrmTemplate(context == null ? null : context.getOrmTemplate(),
                context == null ? null : context.getQuerySpace());
        try {
            // same flags as the execution SQL (no logical-delete override, no filter):
            // the preflight must resolve exactly what will run
            ICompiledSql compiled = ormTemplate.getSessionFactory()
                    .compileSql("eqlCheck:" + eqlCheck.getId(), body, false);
            if (compiled.getStatementKind() != SqlStatementKind.SELECT) {
                throw EqlSupport.invalid(eqlCheck.getId(),
                        "compiled statement kind " + compiled.getStatementKind()
                                + " is not a read-only SELECT", body);
            }
        } catch (NopException e) {
            if (ERR_DB_MIGRATION_INVALID_EQL.getErrorCode().equals(e.getErrorCode())) {
                throw e;
            }
            throw new NopException(ERR_DB_MIGRATION_INVALID_EQL, e)
                    .param(ARG_CHANGE_ID, eqlCheck.getId())
                    .param(ARG_EQL, body)
                    .param(ARG_EQL_DETAIL, "EQL entity/column resolution failed: " + e.getMessage());
        }
    }

    private static IOrmTemplate requireOrmTemplate(IOrmTemplate ormTemplate, String querySpace) {
        if (ormTemplate == null) {
            // the same error code as the SDK seam: no ORM runtime means this entry
            // point can not execute the check, and it never falls back to SQL
            throw new NopException(ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE)
                    .param(ARG_QUERY_SPACE, querySpace);
        }
        return ormTemplate;
    }
}
