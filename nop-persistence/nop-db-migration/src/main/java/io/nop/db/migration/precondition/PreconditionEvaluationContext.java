package io.nop.db.migration.precondition;

import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.IMigrationHistoryView;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.core.MigrationVersionComparator;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.orm.IOrmTemplate;

/**
 * The per-command input of precondition evaluation (D10): the migration identity, the
 * database access surface, the optional ORM runtime, the read-only history view and the
 * current attempt information.
 *
 * <p>It is a separate object on purpose: {@link MigrationContext} is the command
 * context and must not grow ledger fields. The context is read-only for checkers -
 * nothing here exposes a ledger store or a write entry.</p>
 */
public final class PreconditionEvaluationContext {

    private static final String VERSIONED = "VERSIONED";
    private static final String REPEATABLE = "REPEATABLE";

    private final MigrationContext migrationContext;
    private final DbMigrationModel migration;
    private final IMigrationHistoryView historyView;
    private final String historyState;
    private final Integer attempt;

    public PreconditionEvaluationContext(MigrationContext migrationContext, DbMigrationModel migration,
                                         IMigrationHistoryView historyView, String historyState,
                                         Integer attempt) {
        this.migrationContext = migrationContext;
        this.migration = migration;
        this.historyView = historyView;
        this.historyState = historyState;
        this.attempt = attempt;
    }

    /**
     * Evaluation context for a checker-level test or a caller that has no ledger
     * information: version, ORM template and history view stay empty.
     */
    public static PreconditionEvaluationContext of(MigrationContext migrationContext) {
        return new PreconditionEvaluationContext(migrationContext, null, null, null, null);
    }

    public MigrationContext getMigrationContext() {
        return migrationContext;
    }

    /**
     * The migration being evaluated; {@code null} only in checker-level tests.
     */
    public DbMigrationModel getMigration() {
        return migration;
    }

    public String getVersion() {
        return migration == null ? null : migration.getVersion();
    }

    /**
     * {@code VERSIONED} or {@code REPEATABLE}; derived from the version when the model
     * carries no explicit type (programmatic models).
     */
    public String getMigrationType() {
        if (migration != null && migration.getType() != null) {
            return migration.getType();
        }
        return MigrationVersionComparator.isRepeatable(getVersion()) ? REPEATABLE : VERSIONED;
    }

    public IJdbcTemplate getJdbcTemplate() {
        return migrationContext == null ? null : migrationContext.getJdbcTemplate();
    }

    public IDialect getDialect() {
        return migrationContext == null ? null : migrationContext.getDialect();
    }

    public String getQuerySpace() {
        return migrationContext == null ? null : migrationContext.getQuerySpace();
    }

    public IOrmTemplate getOrmTemplate() {
        return migrationContext == null ? null : migrationContext.getOrmTemplate();
    }

    /**
     * Read-only history view of the command, or {@code null} when the caller had no
     * ledger (checker-level tests).
     */
    public IMigrationHistoryView getHistoryView() {
        return historyView;
    }

    /**
     * History state of this migration before the attempt ({@code PENDING},
     * {@code SUCCEEDED}, {@code RUNNING}, ...), or {@code null} when unknown.
     */
    public String getHistoryState() {
        return historyState;
    }

    /**
     * Attempt number of the history row before the unit, or {@code null} when unknown.
     */
    public Integer getAttempt() {
        return attempt;
    }
}
