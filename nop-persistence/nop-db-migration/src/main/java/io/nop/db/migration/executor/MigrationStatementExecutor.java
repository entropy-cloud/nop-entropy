/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.executor;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.metrics.GlobalMeterRegistry;
import io.nop.api.core.annotations.txn.TransactionPropagation;
import io.nop.core.lang.sql.SQL;
import io.nop.db.migration.api.DdlStatement;
import io.nop.db.migration.api.DmlStatement;
import io.nop.db.migration.api.EscapeHatchSource;
import io.nop.db.migration.api.EscapeHatchStatement;
import io.nop.db.migration.api.EqlStatement;
import io.nop.db.migration.api.LoadDataStatement;
import io.nop.db.migration.api.SqlFileStatement;
import io.nop.db.migration.api.SqlScript;
import io.nop.db.migration.api.MigrationStatement;
import io.nop.db.migration.core.LoadDataCsvSupport;
import io.nop.db.migration.core.MigrationChangeMetrics;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.core.MigrationMetrics;
import io.nop.db.migration.core.MigrationSqlScripts;
import io.nop.db.migration.model.CustomChange;
import io.nop.db.migration.model.ScriptChange;
import io.nop.db.migration.model.LoadDataChange;
import io.nop.db.migration.ScriptDryRun;
import io.nop.orm.IOrmTemplate;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dao.jdbc.SqlExceptionStates;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SQL_SCRIPT_MALFORMED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SQL_PARTIAL_FAILURE;
import static io.nop.db.migration.DbMigrationErrors.ARG_FILE_PATH;
import static io.nop.db.migration.DbMigrationErrors.ARG_LINE;
import static io.nop.db.migration.DbMigrationErrors.ARG_QUERY_SPACE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_EXECUTION_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOAD_DATA_PARTIAL_FAILURE;

/**
 * The statement execution seam (D9): it executes the ordered statements
 * through {@link io.nop.dao.jdbc.IJdbcTemplate} only, binds parameters through
 * the {@link SQL} object, and never renders. It has no renderer field or
 * parameter and never opens a connection or manages a transaction.
 *
 * <p>The one exception is the EQL kind (WI18 Phase 1 / D1): an {@link EqlStatement}
 * is executed only through {@link IOrmTemplate} (the {@code ISqlExecutor} update
 * variant), which compiles the source EQL through the platform EQL compiler and
 * dispatches the dialect SQL with its bound parameters through the {@link SQL}
 * binding API. EQL statements are never re-rendered or re-validated here, and
 * their SQL text is never concatenated or routed through the raw JDBC
 * template.</p>
 */
public class MigrationStatementExecutor {
    private static final Set<String> PROVABLY_REJECTED_SQL_CLASSES = Set.of("21", "22", "23", "42");

    public void executeAll(List<MigrationStatement> statements, MigrationContext context) {
        if (statements == null) {
            return;
        }
        for (MigrationStatement statement : statements) {
            execute(statement, context);
        }
    }

    public void execute(MigrationStatement statement, MigrationContext context) {
        if (statement == null) {
            throw new NopException(ERR_DB_MIGRATION_EXECUTION_FAILED)
                    .param(ARG_VERSION, (String) null)
                    .param(ARG_DETAIL, "statement is null");
        }
        switch (statement.getKind()) {
            case DDL:
                executeSql(((DdlStatement) statement).getSql(), ((DdlStatement) statement).getParams(),
                        "migration-ddl", context);
                break;
            case DML:
                executeSql(((DmlStatement) statement).getSql(), ((DmlStatement) statement).getParams(),
                        "migration-dml", context);
                break;
            case EQL:
                executeEql((EqlStatement) statement, context);
                break;
            case LOAD_DATA:
                executeLoadData((LoadDataStatement) statement, context);
                break;
            case ESCAPE_HATCH:
                executeEscapeHatch((EscapeHatchStatement) statement, context);
                break;
            case SQL_FILE:
                executeSqlFile((SqlFileStatement) statement, context);
                break;
            default:
                throw new NopException(ERR_DB_MIGRATION_EXECUTION_FAILED)
                        .param(ARG_VERSION, (String) null)
                        .param(ARG_DETAIL, "unknown statement kind: " + statement.getKind());
        }
    }

    /**
     * v3 WI1: streams the CSV source, builds one INSERT per data row and executes
     * the rows in chunks of {@code batchSize}. Each chunk runs in a REQUIRED
     * transaction: inside a DDL-transaction-capable unit it joins the outer unit
     * transaction and rolls back with the whole unit; otherwise it is an independent
     * chunk transaction that commits only after every statement in the chunk succeeds
     * and rolls back the whole chunk on any statement failure. The source bytes consumed
     * by this execution pass are digested and the render-time fingerprint is verified
     * at EOF; the verified value is handed to evidence capture through the context.
     */
    private void executeLoadData(LoadDataStatement statement, MigrationContext context) {
        if (context.isDryRun() || statement.isDryRunSkip()) {
            return;
        }
        LoadDataChange change = statement.getChange();
        int batchSize = change.getBatchSize();
        if (statement.isCompensation()) {
            executeCompensation(statement, context, change, batchSize);
            return;
        }
        List<SQL> batch = new ArrayList<>(batchSize);
        long[] committedRows = {0};
        MigrationChangeMetrics metrics = new MigrationChangeMetrics();
        if (statement.getFingerprint() != null) {
            metrics.setSourceBytes(statement.getFingerprint().getByteCount());
            metrics.setDataRows(statement.getFingerprint().getRowCount());
        }
        metrics.setProcessedRows(0L);
        metrics.setInsertedRows(0L);
        metrics.setUncommittedInsertedRows(0L);
        context.setChangeMetrics(metrics);
        try {
            LoadDataCsvSupport.ScanResult scan = LoadDataCsvSupport.scanVerified(change, context,
                    statement.getResourcePath(), statement.getFingerprint(),
                    (rowIndex, names, literals) -> {
                        metrics.setProcessedRows(metrics.getProcessedRows() + 1);
                        batch.add(buildInsert(context, change.getTableName(), names, literals));
                        if (batch.size() >= batchSize) {
                            flushLoadDataBatch(batch, context, committedRows, change);
                        }
                    });
            flushLoadDataBatch(batch, context, committedRows, change);
            // Persist exactly what the execution stream read; evidence capture must
            // not re-open the file after this point.
            context.setVerifiedSourceFingerprint(scan.getFingerprint());
            context.setVerifiedSourceResourcePath(statement.getResourcePath());
        } catch (RuntimeException e) {
            throw partialOrOriginal(change, committedRows[0], e, false);
        }
    }

    /**
     * v3 WI1 D4: the delete compensation only runs when the current source still
     * matches the fingerprint recorded with the applied change. The complete delete
     * stream is one transaction: its rows are never committed before the source has
     * been verified through EOF. A changed or unreadable source is a typed rejection;
     * rows are never deleted from a file that does not describe what was originally
     * loaded. Rollback enters a suspended scope, so this REQUIRED transaction is the
     * compensation's own atomic boundary.
     */
    private void executeCompensation(LoadDataStatement statement, MigrationContext context,
                                     LoadDataChange change, int batchSize) {
        verifyCompensationFingerprint(statement, context);
        List<String> keys = LoadDataCsvSupport.deleteKeys(change.getId(), change.getDeleteKey());
        boolean[] streamVerified = {false};
        try {
            context.getJdbcTemplate().txn().runInTransaction(context.getQuerySpace(),
                    TransactionPropagation.REQUIRED, txn -> {
                        List<SQL> batch = new ArrayList<>(batchSize);
                        long[] committedRows = {0};
                        LoadDataCsvSupport.scanVerified(change, context, statement.getResourcePath(),
                                statement.getFingerprint(), (rowIndex, names, literals) -> {
                                    batch.add(buildDelete(context, change.getTableName(), names, literals, keys));
                                    if (batch.size() >= batchSize) {
                                        flushLoadDataBatch(batch, context, committedRows, change);
                                    }
                                });
                        flushLoadDataBatch(batch, context, committedRows, change);
                        streamVerified[0] = true;
                        return null;
                    });
        } catch (RuntimeException e) {
            // The whole delete stream rolls back when verification or any DELETE fails. Only
            // a failure after the verified stream returned can be an unknown commit outcome.
            throw partialOrOriginal(change, 0L, e, streamVerified[0]);
        }
    }

    /**
     * v3 WI1 D4: the delete compensation only runs when the current source still
     * matches the fingerprint recorded with the applied change. A modified or
     * unreadable source is a typed rejection; rows are never deleted from a file
     * that does not describe what was originally loaded.
     */
    private void verifyCompensationFingerprint(LoadDataStatement statement, MigrationContext context) {
        String version = statement.getVersion();
        String changeId = statement.getChangeId();
        String forwardId = changeId != null
                && changeId.startsWith(io.nop.db.migration.api.InverseChangeContext.GENERATED_ID_PREFIX)
                ? changeId.substring(io.nop.db.migration.api.InverseChangeContext.GENERATED_ID_PREFIX.length())
                : changeId;
        io.nop.db.migration.ledger.MigrationLedgerStore store =
                new io.nop.db.migration.ledger.MigrationLedgerStore(context.getJdbcTemplate(),
                        context.getQuerySpace());
        io.nop.db.migration.entity.NopDbMigrationHistory history =
                version == null ? null : store.loadHistory(version);
        String recordedJson = null;
        if (history != null && history.getApplyAttempt() != null) {
            recordedJson = store.loadBeforeImageContent(version, history.getApplyAttempt(), forwardId);
        }
        io.nop.db.migration.api.MigrationFileFingerprint recorded =
                io.nop.db.migration.core.MigrationSourceEvidence.fingerprintOf(recordedJson);
        if (recorded == null || !recorded.equals(statement.getFingerprint())) {
            throw new NopException(io.nop.db.migration.DbMigrationErrors
                    .ERR_DB_MIGRATION_SOURCE_FINGERPRINT_MISMATCH)
                    .param(io.nop.db.migration.DbMigrationErrors.ARG_FILE_PATH,
                            statement.getResourcePath())
                    .param(ARG_CHANGE_ID, changeId)
                    .param(ARG_DETAIL, recorded == null
                            ? "no readable fingerprint evidence is recorded for the applied change"
                            : "current checksum/rows do not match the recorded fingerprint");
        }
    }

    private void flushLoadDataBatch(List<SQL> batch, MigrationContext context, long[] committedRows,
                                    LoadDataChange change) {
        if (batch.isEmpty()) {
            return;
        }
        List<SQL> chunk = new ArrayList<>(batch);
        boolean[] statementsExecuted = {false};
        // A DDL-transaction-capable unit already owns an outer transaction. REQUIRED joins it so
        // a later chunk/change failure rolls back the whole unit; no chunk can then be a
        // committed prefix. On dialects without DDL transactions the unit is suspended, so
        // REQUIRED opens one independent transaction per chunk and prior chunks stay committed.
        boolean joinedOuter = context.getJdbcTemplate().txn().isTransactionOpened(context.getQuerySpace());
        try {
            context.getJdbcTemplate().txn().runInTransaction(context.getQuerySpace(),
                    TransactionPropagation.REQUIRED, txn -> {
                        context.getJdbcTemplate().executeBatch(chunk);
                        statementsExecuted[0] = true;
                        return null;
                    });
            if (!joinedOuter) {
                // This chunk's own transaction committed successfully: only now are these rows
                // proven committed. When joined to the outer unit, commit proof belongs to that
                // outer transaction and the engine's unit outcome, not to this callback.
                committedRows[0] += chunk.size();
            }
            MigrationChangeMetrics metrics = context.getChangeMetrics();
            if (metrics != null) {
                if (joinedOuter) {
                    // The outer unit has not committed yet: these rows are pending, never
                    // committed insertedRows until a deferred success event is published.
                    metrics.setUncommittedInsertedRows((metrics.getUncommittedInsertedRows() == null
                            ? 0L : metrics.getUncommittedInsertedRows()) + chunk.size());
                } else {
                    metrics.setInsertedRows((metrics.getInsertedRows() == null
                            ? 0L : metrics.getInsertedRows()) + chunk.size());
                }
            }
            batch.clear();
        } catch (RuntimeException e) {
            if (statementsExecuted[0] && !joinedOuter) {
                // The statements ran but this chunk's own commit failed: the chunk is neither
                // proven committed nor proven rolled back. Classify it as partial/DIRTY
                // even when no earlier chunk committed.
                throw partialOrOriginal(change, committedRows[0], e, true);
            }
            // The chunk rolled back; only independently committed earlier chunks remain.
            // Inside the outer unit committedRows stays zero and the engine rolls back all.
            throw partialOrOriginal(change, joinedOuter ? 0L : committedRows[0], e, false);
        }
    }

    private RuntimeException partialOrOriginal(LoadDataChange change, long committedRows,
                                               RuntimeException e, boolean uncertainCommit) {
        if (e instanceof NopException
                && ERR_DB_MIGRATION_LOAD_DATA_PARTIAL_FAILURE.getErrorCode()
                .equals(((NopException) e).getErrorCode())) {
            return e;
        }
        if (committedRows <= 0 && !uncertainCommit) {
            return e;
        }
        StringBuilder detail = new StringBuilder("the chunk execution failed after ")
                .append(committedRows).append(" committed row(s)");
        if (uncertainCommit) {
            detail.append("; the commit outcome of the failing chunk is unknown and rows may have been applied");
        }
        detail.append("; cause=").append(e == null ? null : e.getClass().getSimpleName());
        return new NopException(ERR_DB_MIGRATION_LOAD_DATA_PARTIAL_FAILURE, e)
                .param(ARG_CHANGE_ID, change.getId())
                .param(io.nop.db.migration.DbMigrationErrors.ARG_ROW_INDEX, committedRows)
                .param(ARG_DETAIL, detail.toString());
    }

    private SQL buildInsert(MigrationContext context, String tableName, List<String> names,
                            List<String> literals) {
        StringBuilder sql = new StringBuilder(128);
        sql.append("INSERT INTO ").append(context.getDialect().escapeSQLName(tableName)).append(" (");
        appendIdentifiers(sql, context, names);
        sql.append(") VALUES (");
        for (int i = 0; i < literals.size(); i++) {
            if (i > 0) {
                sql.append(", ");
            }
            sql.append(literals.get(i));
        }
        sql.append(")");
        return SQL.begin().querySpace(context.getQuerySpace()).name("migration-load-data")
                .sql(sql.toString()).end();
    }

    private SQL buildDelete(MigrationContext context, String tableName, List<String> names,
                            List<String> literals, List<String> keys) {
        StringBuilder sql = new StringBuilder(128);
        sql.append("DELETE FROM ").append(context.getDialect().escapeSQLName(tableName)).append(" WHERE ");
        for (int i = 0; i < keys.size(); i++) {
            String key = keys.get(i);
            int index = indexOfName(names, key);
            if (index < 0) {
                throw LoadDataCsvSupport.invalidConfig(null, "deleteKey [" + key
                        + "] is not present in the CSV mapping");
            }
            if (i > 0) {
                sql.append(" AND ");
            }
            sql.append(context.getDialect().escapeSQLName(names.get(index)));
            String literal = literals.get(index);
            if ("NULL".equals(literal)) {
                sql.append(" IS NULL");
            } else {
                sql.append(" = ").append(literal);
            }
        }
        return SQL.begin().querySpace(context.getQuerySpace()).name("migration-load-data-compensation")
                .sql(sql.toString()).end();
    }

    private static int indexOfName(List<String> names, String key) {
        for (int i = 0; i < names.size(); i++) {
            if (names.get(i).equalsIgnoreCase(key)) {
                return i;
            }
        }
        return -1;
    }

    private void appendIdentifiers(StringBuilder sql, MigrationContext context, List<String> names) {
        for (int i = 0; i < names.size(); i++) {
            if (i > 0) {
                sql.append(", ");
            }
            sql.append(context.getDialect().escapeSQLName(names.get(i)));
        }
    }

    private void executeSql(String sqlText, List<Object> params, String name, MigrationContext context) {
        SQL.SqlBuilder builder = SQL.begin()
                .querySpace(context.getQuerySpace())
                .name(name)
                .sqlWithParams(sqlText, params == null ? List.of() : params);
        context.getJdbcTemplate().executeUpdate(builder.end());
    }

    private void executeEql(EqlStatement statement, MigrationContext context) {
        IOrmTemplate ormTemplate = context.getOrmTemplate();
        if (ormTemplate == null) {
            // D4: unreachable when the migration went through the plan phase
            // (the renderer already rejected it there); kept typed so a direct
            // executor call can not fall through to raw SQL
            throw new NopException(ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE)
                    .param(ARG_QUERY_SPACE, context.getQuerySpace());
        }
        SQL sql = SQL.begin()
                .querySpace(context.getQuerySpace())
                .name("migration-eql")
                .sql(statement.getSourceEql())
                .end();
        ormTemplate.executeUpdate(sql);
    }

    private void executeSqlFile(SqlFileStatement statement, MigrationContext context) {
        SqlScript.Unit unit = new SqlScript.Unit(statement.getSql(), statement.getLine(), 0,
                statement.isOpaque());
        executeSqlUnits(List.of(unit), statement.getStatementIndex(), statement.getChangeId(), true, context);
    }

    /**
     * Executes validated units sequentially through one JDBC primitive. An outer
     * transaction keeps the original error for whole-unit rollback. Without one, a
     * committed prefix or an opaque/non-H2/uncertain JDBC failure becomes the distinct
     * partial-failure marker; only an H2 split single command with every reachable
     * SQLException provably rejected keeps the original clean failure.
     */
    private void executeSqlUnits(List<SqlScript.Unit> units, int completedBefore, String changeId,
                                 boolean sqlFile, MigrationContext context) {
        IJdbcTemplate jdbcTemplate = context.getJdbcTemplate();
        boolean outerTransaction = jdbcTemplate.txn().isTransactionOpened(context.getQuerySpace());
        int completed = completedBefore;
        for (SqlScript.Unit unit : units) {
            try {
                SQL sql = SQL.begin().querySpace(context.getQuerySpace())
                        .name("migration-sql").sqlWithParams(unit.getSql(), List.of()).end();
                jdbcTemplate.executeUpdate(sql);
            } catch (RuntimeException e) {
                if (outerTransaction) {
                    throw e;
                }
                if (completed > 0) {
                    throw partialFailure(changeId, "failed after " + completed
                            + " successfully executed statement(s); cause=" + e.getClass().getSimpleName(), e);
                }
                if (unit.isOpaque() || !isProvenSingleCommandDialect(context)
                        || !SqlExceptionStates.allSqlExceptionsInClasses(e, PROVABLY_REJECTED_SQL_CLASSES)) {
                    throw partialFailure(changeId, "execution outcome is unknown at statement "
                            + (completedBefore + 1) + "; cause=" + e.getClass().getSimpleName(), e);
                }
                throw e;
            }
            completed++;
            if (sqlFile) {
                incrementUnsafeSqlMeter();
            }
        }
        if (!sqlFile) {
            incrementUnsafeSqlMeter();
        }
    }

    private static NopException partialFailure(String changeId, String detail, RuntimeException cause) {
        return new NopException(ERR_DB_MIGRATION_SQL_PARTIAL_FAILURE, cause)
                .param(ARG_CHANGE_ID, changeId).param(ARG_DETAIL, detail);
    }

    private static void incrementUnsafeSqlMeter() {
        GlobalMeterRegistry.instance().counter(MigrationMetrics.METRIC_UNSAFE_SQL).increment();
    }

    private static boolean isProvenSingleCommandDialect(MigrationContext context) {
        return io.nop.db.migration.DbTypeNames.isH2Dialect(context.getDialect());
    }

    private void executeEscapeHatch(EscapeHatchStatement statement, MigrationContext context) {
        if (statement.getSource() == EscapeHatchSource.SQL) {
            SqlScript script = statement.getSqlScript();
            if (script == null) {
                String changeId = statement.getInput() == null ? null : statement.getInput().getId();
                script = MigrationSqlScripts.parse(statement.getPayload(), statement.isMultiStatement(),
                        statement.isStripComments(), changeId, MigrationSqlScripts.INLINE);
            }
            if (script.getUnits().isEmpty()) {
                throw new NopException(ERR_DB_MIGRATION_SQL_SCRIPT_MALFORMED)
                        .param(ARG_CHANGE_ID, statement.getInput() == null ? null : statement.getInput().getId())
                        .param(ARG_FILE_PATH, MigrationSqlScripts.INLINE)
                        .param(ARG_LINE, 1)
                        .param(ARG_DETAIL, "no executable SQL statement");
            }
            executeSqlUnits(script.getUnits(), 0, statement.getInput() == null
                    ? null : statement.getInput().getId(), false, context);
            return;
        }
        if (statement.getSource() == EscapeHatchSource.SCRIPT) {
            if (!(statement.getInput() instanceof ScriptChange)) {
                throw new NopException(ERR_DB_MIGRATION_EXECUTION_FAILED)
                        .param(ARG_VERSION, (String) null)
                        .param(ARG_DETAIL, "a script escape hatch must carry a ScriptChange model");
            }
            ScriptChange script = (ScriptChange) statement.getInput();
            boolean dryRun = context.isDryRun();
            // D3/D8: under a dry run the default strategy (skip) executes nothing;
            // the plan reports the skip. dryRun="execute" runs the body with
            // isDryRun=true (the explicit zero-write carve-out) and writes no ledger
            // row (the engine never executes statements under a dry-run context, so
            // this branch is the defensive seam for direct callers).
            if (dryRun && ScriptDryRun.effective(script.getDryRun()) == ScriptDryRun.SKIP) {
                return;
            }
            // the execution joins the transaction of the running change (D7): the
            // engine's unit transaction is already opened around executeChange, so
            // the runner opens no transaction of its own (migration unit seam
            // MigrationTransactionCoordinator.runUnit, P2 落点裁定: join).
            ScriptChangeRunner.run(script, context, context.getDialect(),
                    statement.getVersion(), dryRun);
            return;
        }
        if (!(statement.getInput() instanceof CustomChange)) {
            throw new NopException(ERR_DB_MIGRATION_EXECUTION_FAILED)
                    .param(ARG_VERSION, (String) null)
                    .param(ARG_DETAIL, "a customChange escape hatch must carry a CustomChange model");
        }
        CustomChangeRunner.run((CustomChange) statement.getInput(), context, context.getDialect());
    }
}
