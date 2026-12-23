package io.nop.db.migration.ledger;

import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.time.CoreMetrics;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dataset.IDataRow;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.orm.model.IColumnModel;
import io.nop.orm.support.DynamicOrmEntity;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static io.nop.db.migration.DbMigrationErrors.ARG_ACTUAL_ATTEMPT;
import static io.nop.db.migration.DbMigrationErrors.ARG_ACTUAL_STATE;
import static io.nop.db.migration.DbMigrationErrors.ARG_ATTEMPT;
import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_EXPECTED_ATTEMPT;
import static io.nop.db.migration.DbMigrationErrors.ARG_EXPECTED_STATE;
import static io.nop.db.migration.DbMigrationErrors.ARG_QUERY_SPACE;
import static io.nop.db.migration.DbMigrationErrors.ARG_TABLE_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CHANGE_CONCURRENT_MODIFICATION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CONCURRENT_MODIFICATION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_HISTORY_QUERY_FAILED;

/**
 * Row access of the migration ledger (design 01 §6.1/§6.3, D10).
 *
 * <p>Every state change is a <b>conditional update</b> with the expected state (and,
 * for history rows, the expected attempt) in the {@code WHERE} clause. Zero updated
 * rows is never retried: the row is re-loaded for diagnosis and a typed
 * {@code CONCURRENT_MODIFICATION} error is raised with the expected and the actual
 * values. The attempt number is allocated by the same conditional update, so two
 * processes can never both win an attempt.</p>
 *
 * <p>Write order is change row first, history row second: the history state is the
 * commit point. The statements are not atomic with each other; the transaction
 * boundary is provided later (WI5), this class does not pretend otherwise.</p>
 */
public class MigrationLedgerStore {

    private final IJdbcTemplate jdbcTemplate;
    private final String querySpace;
    private final MigrationLedgerModel ledgerModel;

    public MigrationLedgerStore(IJdbcTemplate jdbcTemplate, String querySpace) {
        this(jdbcTemplate, querySpace, MigrationLedgerModel.load());
    }

    public MigrationLedgerStore(IJdbcTemplate jdbcTemplate, String querySpace, MigrationLedgerModel ledgerModel) {
        this.jdbcTemplate = jdbcTemplate;
        this.querySpace = querySpace != null ? querySpace : "default";
        this.ledgerModel = ledgerModel;
    }

    public MigrationLedgerModel getLedgerModel() {
        return ledgerModel;
    }

    public IJdbcTemplate getJdbcTemplate() {
        return jdbcTemplate;
    }

    public String getQuerySpace() {
        return querySpace;
    }

    public IDialect getDialect() {
        return jdbcTemplate.getDialectForQuerySpace(querySpace);
    }

    public String historyTable() {
        return getDialect().normalizeTableName(MigrationLedgerModel.HISTORY_TABLE_NAME);
    }

    public String changeTable() {
        return getDialect().normalizeTableName(MigrationLedgerModel.CHANGE_TABLE_NAME);
    }

    public String historyColumn(String prop) {
        return getDialect().normalizeColumnName(ledgerModel.historyColumn(prop));
    }

    public String changeColumn(String prop) {
        return getDialect().normalizeColumnName(ledgerModel.changeColumn(prop));
    }

    // ------------------------------------------------------------------
    // history rows
    // ------------------------------------------------------------------

    /**
     * Read-only load of one history row. Returns {@code null} when the table or the row
     * does not exist; never creates the table.
     */
    public NopDbMigrationHistory loadHistory(String version) {
        if (!jdbcTemplate.existsTable(querySpace, MigrationLedgerModel.HISTORY_TABLE_NAME)) {
            return null;
        }
        List<IColumnModel> columns = historyColumns();
        String sql = "SELECT " + selectList(columns) + " FROM " + historyTable()
                + " WHERE " + historyColumn("version") + " = ?";

        final NopDbMigrationHistory[] result = new NopDbMigrationHistory[1];
        try {
            jdbcTemplate.executeQuery(
                    SQL.begin().querySpace(querySpace).name("load-migration-history").sql(sql, version).end(),
                    dataSet -> {
                        for (IDataRow row : dataSet) {
                            NopDbMigrationHistory entity = ledgerModel.newHistoryEntity();
                            readInto(row, entity, columns);
                            result[0] = entity;
                            break;
                        }
                        return null;
                    });
        } catch (NopException e) {
            throw e;
        } catch (Exception e) {
            throw historyQueryFailed(e);
        }
        return result[0];
    }

    /**
     * Read-only load of every history row, ordered by the version key. A missing ledger table
     * yields an empty list; this method never creates a table and never writes to the ledger.
     * It is the read surface of the residual scan (the state tokens are validated by the
     * caller, not silently filtered here).
     */
    public List<NopDbMigrationHistory> loadAllHistory() {
        if (!jdbcTemplate.existsTable(querySpace, MigrationLedgerModel.HISTORY_TABLE_NAME)) {
            return new ArrayList<>();
        }
        List<IColumnModel> columns = historyColumns();
        String sql = "SELECT " + selectList(columns) + " FROM " + historyTable()
                + " ORDER BY " + historyColumn("version");

        List<NopDbMigrationHistory> result = new ArrayList<>();
        try {
            jdbcTemplate.executeQuery(
                    SQL.begin().querySpace(querySpace).name("load-all-migration-history").sql(sql).end(),
                    dataSet -> {
                        for (IDataRow row : dataSet) {
                            NopDbMigrationHistory entity = ledgerModel.newHistoryEntity();
                            readInto(row, entity, columns);
                            result.add(entity);
                        }
                        return null;
                    });
        } catch (NopException e) {
            throw e;
        } catch (Exception e) {
            throw historyQueryFailed(e);
        }
        return result;
    }

    /**
     * The number of history rows without reading any v2-only column: it is safe on a v1
     * ledger shape too (the {@code version} key exists in both). A missing table has zero
     * rows; nothing is created.
     */
    public long countHistory() {
        if (!jdbcTemplate.existsTable(querySpace, MigrationLedgerModel.HISTORY_TABLE_NAME)) {
            return 0L;
        }
        Long count = jdbcTemplate.findLong(SQL.begin().querySpace(querySpace)
                .name("count-migration-history")
                .sql("SELECT COUNT(*) FROM " + historyTable())
                .end(), 0L);
        return count == null ? 0L : count;
    }

    /**
     * Inserts the initial PENDING row only when the version has no row yet. A primary
     * key conflict is not retried: the loser re-reads the row and exits with a typed
     * {@code CONCURRENT_MODIFICATION}.
     */
    public void insertHistoryIfAbsent(NopDbMigrationHistory seed) {
        String version = seed.getVersion();
        List<IColumnModel> columns = historyColumns();
        String sql = "INSERT INTO " + historyTable() + " (" + selectList(columns) + ") VALUES ("
                + columns.stream().map(column -> "?").collect(Collectors.joining(", ")) + ")";
        Object[] values = columns.stream().map(column -> seed.orm_propValueByName(column.getName())).toArray();

        try {
            jdbcTemplate.executeUpdate(SQL.begin().querySpace(querySpace)
                    .name("insert-migration-history").sql(sql, values).end());
        } catch (Exception conflict) {
            NopDbMigrationHistory existing = loadHistory(version);
            if (existing != null) {
                throw concurrentModification(version, LedgerStates.PENDING, 0,
                        existing.getState(), existing.getAttempt());
            }
            throw conflict;
        }
    }

    /**
     * Allocates the next attempt from {@code expectedState} and moves the history row to
     * {@code RUNNING}. The attempt increment is part of the same conditional update, so
     * exactly one caller wins.
     *
     * @param repeatable whether {@code SUCCEEDED -> RUNNING} is a legal edge (repeatable
     *                   migrations only)
     * @param metadata   prop-name keyed values written in the same statement (checksum,
     *                   description, install audit...); may be empty
     * @return the allocated attempt number
     */
    public int beginApply(String version, String expectedState, int expectedAttempt,
                          boolean repeatable, Map<String, Object> metadata) {
        LedgerStateMachine.requireHistoryTransition(version, expectedState, LedgerStates.RUNNING, repeatable);
        return beginApplyAttempt(version, expectedState, expectedAttempt, metadata);
    }

    /**
     * Repair-surface variant of {@link #beginApply}: it accepts the repair-only history edges
     * ({@code FAILED|DIRTY -> RUNNING}, design 01 §6.2) that the normal command surface keeps
     * rejecting. The attempt is allocated by the same allocator as every other run.
     *
     * @param repeatable whether the migration is an {@code R__} repeatable migration
     */
    public int beginRepairApply(String version, String expectedState, int expectedAttempt,
                                boolean repeatable, Map<String, Object> metadata) {
        LedgerStateMachine.requireRepairHistoryTransition(version, expectedState,
                LedgerStates.RUNNING, repeatable);
        return beginApplyAttempt(version, expectedState, expectedAttempt, metadata);
    }

    /**
     * The single attempt allocator of the ledger (plan D6/B2): every new APPLY, ROLLBACK or
     * compensation attempt is {@code max(history.attempt, max change attempt of the version) + 1}.
     * A run's change rows may outlive the history attempt (a compensation attempt only lives in
     * the change rows), so a plain {@code history.attempt + 1} could collide with them.
     *
     * <p>The allocation stays inside the conditional update below: two callers can compute the
     * same number, but only one matches the expected state and attempt, and the loser gets the
     * typed concurrency conflict (never a retry).</p>
     */
    private int allocateAttempt(String version, int expectedHistoryAttempt) {
        int maxChangeAttempt = maxChangeAttempt(version);
        return Math.max(expectedHistoryAttempt, maxChangeAttempt) + 1;
    }

    private int maxChangeAttempt(String version) {
        if (!jdbcTemplate.existsTable(querySpace, MigrationLedgerModel.CHANGE_TABLE_NAME)) {
            return 0;
        }
        Long max = jdbcTemplate.findLong(SQL.begin().querySpace(querySpace)
                .name("max-migration-change-attempt")
                .sql("SELECT MAX(" + changeColumn("attempt") + ") FROM " + changeTable()
                        + " WHERE " + changeColumn("version") + " = ?", version)
                .end(), 0L);
        return max == null ? 0 : max.intValue();
    }

    private int beginApplyAttempt(String version, String expectedState, int expectedAttempt,
                                  Map<String, Object> metadata) {
        int newAttempt = allocateAttempt(version, expectedAttempt);
        List<Object> params = new ArrayList<>();
        StringBuilder set = new StringBuilder();
        set.append(historyColumn("state")).append(" = ?, ")
                .append(historyColumn("attempt")).append(" = ?, ")
                .append(historyColumn("applyAttempt")).append(" = ?, ")
                .append(historyColumn("attemptKind")).append(" = ?, ")
                .append(historyColumn("updateTime")).append(" = ?");
        params.add(LedgerStates.RUNNING);
        params.add(newAttempt);
        params.add(newAttempt);
        params.add(LedgerRunKind.APPLY.name());
        params.add(now());
        appendMetadata(set, params, metadata);

        String sql = "UPDATE " + historyTable() + " SET " + set
                + " WHERE " + historyColumn("version") + " = ?"
                + " AND " + historyColumn("state") + " = ?"
                + " AND " + historyColumn("attempt") + " = ?";
        params.add(version);
        params.add(expectedState);
        params.add(expectedAttempt);

        conditionalUpdate("begin-migration-attempt", sql, params, version, expectedState,
                expectedAttempt, LedgerStates.RUNNING);
        return newAttempt;
    }

    /**
     * Records the terminal state of an APPLY attempt ({@code SUCCEEDED}, {@code FAILED},
     * {@code DIRTY}) on a {@code RUNNING} history row.
     */
    public void finishApply(String version, int attempt, String terminalState, long executionTime,
                            String errorCode, String errorMessage) {
        LedgerStateMachine.requireHistoryTransition(version, LedgerStates.RUNNING, terminalState, false);
        finishRun(version, attempt, LedgerStates.RUNNING, terminalState, executionTime, errorCode, errorMessage);
    }

    /**
     * Writes the {@code PENDING -> MARKED_RAN} transition of a precondition {@code MARK_RAN}
     * action (design 01 §6.2, plan D4). The history row keeps its seed shape: no APPLY attempt
     * is allocated ({@code attempt} / {@code attempt_kind} / {@code apply_attempt} are not
     * touched), no change row is written and {@code fake} stays untouched. The current model's
     * checksum, checksum version and install audit are saved in the same conditional update.
     *
     * <p>The fencing predicate is version + expected state + expected attempt: zero updated
     * rows is a typed {@code CONCURRENT_MODIFICATION}, never a retry.</p>
     */
    public void markRan(String version, int expectedAttempt, Map<String, Object> metadata) {
        LedgerStateMachine.requireHistoryTransition(version, LedgerStates.PENDING,
                LedgerStates.MARKED_RAN, false);

        List<Object> params = new ArrayList<>();
        StringBuilder set = new StringBuilder();
        set.append(historyColumn("state")).append(" = ?, ")
                .append(historyColumn("updateTime")).append(" = ?");
        params.add(LedgerStates.MARKED_RAN);
        params.add(now());
        appendMetadata(set, params, metadata);

        String sql = "UPDATE " + historyTable() + " SET " + set
                + " WHERE " + historyColumn("version") + " = ?"
                + " AND " + historyColumn("state") + " = ?"
                + " AND " + historyColumn("attempt") + " = ?";
        params.add(version);
        params.add(LedgerStates.PENDING);
        params.add(expectedAttempt);

        conditionalUpdate("mark-migration-ran", sql, params, version, LedgerStates.PENDING,
                expectedAttempt, LedgerStates.MARKED_RAN);
    }

    /** The {@code type} token of an explicit baseline history row (plan D5). */
    public static final String HISTORY_TYPE_BASELINE = "BASELINE";

    /**
     * Writes an explicit baseline row (plan D5): the already supported
     * {@code PENDING -> MARKED_RAN} edge with {@code baseline=true} and {@code type=BASELINE}.
     * The seed shape is preserved on purpose: no APPLY attempt is allocated
     * ({@code attempt} / {@code attempt_kind} / {@code apply_attempt} are not touched), no
     * change row is written and {@code fake} is neither set nor cleared (a seed row keeps
     * its {@code null}).
     *
     * <p>The fencing predicate is version + {@code PENDING} + expected attempt: zero updated
     * rows is a typed {@code CONCURRENT_MODIFICATION}, never a retry.</p>
     */
    public void markBaseline(String version, int expectedAttempt, Map<String, Object> metadata) {
        LedgerStateMachine.requireHistoryTransition(version, LedgerStates.PENDING,
                LedgerStates.MARKED_RAN, false);
        List<Object> params = new ArrayList<>();
        StringBuilder set = new StringBuilder();
        set.append(historyColumn("state")).append(" = ?, ")
                .append(historyColumn("baseline")).append(" = ?, ")
                .append(historyColumn("type")).append(" = ?, ")
                .append(historyColumn("updateTime")).append(" = ?");
        params.add(LedgerStates.MARKED_RAN);
        params.add(Boolean.TRUE);
        params.add(HISTORY_TYPE_BASELINE);
        params.add(now());
        appendMetadata(set, params, metadata);

        String sql = "UPDATE " + historyTable() + " SET " + set
                + " WHERE " + historyColumn("version") + " = ?"
                + " AND " + historyColumn("state") + " = ?"
                + " AND " + historyColumn("attempt") + " = ?";
        params.add(version);
        params.add(LedgerStates.PENDING);
        params.add(expectedAttempt);

        conditionalUpdate("mark-migration-baseline", sql, params, version, LedgerStates.PENDING,
                expectedAttempt, LedgerStates.MARKED_RAN);
    }

    // ------------------------------------------------------------------
    // fake-only writes (plan Phase 5: migrate --fake / rollback --fake)
    // ------------------------------------------------------------------

    /**
     * {@code migrate --fake} (plan D9): the fake-only {@code PENDING -> SUCCEEDED} edge in
     * <b>one</b> conditional update. The APPLY attempt is allocated by the same update
     * ({@code attempt = apply_attempt = max(history.attempt, max change attempt) + 1}), the
     * row is marked {@code fake=true} and the current model metadata (checksum, checksum
     * version, type, install audit) is written with it. The row never passes through
     * {@code RUNNING}, so a crash can not leave a {@code RUNNING} residue, and no change row
     * is written here.
     *
     * <p>The fencing predicate is version + {@code PENDING} + expected attempt: zero updated
     * rows is a typed {@code CONCURRENT_MODIFICATION}, never a retry.</p>
     *
     * @return the allocated APPLY attempt
     */
    public int markFakeApplied(String version, int expectedAttempt, Map<String, Object> metadata) {
        LedgerStateMachine.requireFakeHistoryTransition(version, LedgerStates.PENDING,
                LedgerStates.SUCCEEDED);
        int newAttempt = allocateAttempt(version, expectedAttempt);
        List<Object> params = new ArrayList<>();
        StringBuilder set = new StringBuilder();
        set.append(historyColumn("state")).append(" = ?, ")
                .append(historyColumn("fake")).append(" = ?, ")
                .append(historyColumn("attempt")).append(" = ?, ")
                .append(historyColumn("applyAttempt")).append(" = ?, ")
                .append(historyColumn("attemptKind")).append(" = ?, ")
                .append(historyColumn("updateTime")).append(" = ?");
        params.add(LedgerStates.SUCCEEDED);
        params.add(Boolean.TRUE);
        params.add(newAttempt);
        params.add(newAttempt);
        params.add(LedgerRunKind.APPLY.name());
        params.add(now());
        appendMetadata(set, params, metadata);

        String sql = "UPDATE " + historyTable() + " SET " + set
                + " WHERE " + historyColumn("version") + " = ?"
                + " AND " + historyColumn("state") + " = ?"
                + " AND " + historyColumn("attempt") + " = ?";
        params.add(version);
        params.add(LedgerStates.PENDING);
        params.add(expectedAttempt);

        conditionalUpdate("fake-apply-migration", sql, params, version, LedgerStates.PENDING,
                expectedAttempt, LedgerStates.SUCCEEDED);
        return newAttempt;
    }

    /**
     * {@code rollback --fake} of a {@code SUCCEEDED+fake} row (plan D9): the fake-only
     * {@code SUCCEEDED -> PENDING} edge. Only the marker is changed: {@code fake} is cleared
     * (back to the seed {@code null}), the attempt / {@code apply_attempt} / checksum audit
     * values are the fencing predicate and stay unchanged, no ROLLBACK attempt is created
     * and no change row is written.
     */
    public void unmarkFakeApplied(String version, int expectedAttempt) {
        LedgerStateMachine.requireFakeHistoryTransition(version, LedgerStates.SUCCEEDED,
                LedgerStates.PENDING);
        String sql = "UPDATE " + historyTable() + " SET "
                + historyColumn("state") + " = ?, "
                + historyColumn("fake") + " = ?, "
                + historyColumn("updateTime") + " = ?"
                + " WHERE " + historyColumn("version") + " = ?"
                + " AND " + historyColumn("state") + " = ?"
                + " AND " + historyColumn("attempt") + " = ?"
                + " AND " + historyColumn("fake") + " = ?";
        List<Object> params = new ArrayList<>();
        params.add(LedgerStates.PENDING);
        params.add(null);
        params.add(now());
        params.add(version);
        params.add(LedgerStates.SUCCEEDED);
        params.add(expectedAttempt);
        params.add(Boolean.TRUE);

        conditionalUpdate("fake-unmark-migration", sql, params, version, LedgerStates.SUCCEEDED,
                expectedAttempt, LedgerStates.PENDING);
    }

    /**
     * {@code rollback --fake} of a non-baseline {@code MARKED_RAN} row (plan D9): the
     * fake-only {@code MARKED_RAN -> PENDING} edge. Only the state is changed; the attempt,
     * checksum and install audit stay as they are. The predicate also fences the row against
     * a baseline row and a fake flag, so a wrongly shaped row is a typed conflict instead of
     * a silent rewrite.
     */
    public void unmarkMarkedRan(String version, int expectedAttempt) {
        LedgerStateMachine.requireFakeHistoryTransition(version, LedgerStates.MARKED_RAN,
                LedgerStates.PENDING);
        String sql = "UPDATE " + historyTable() + " SET "
                + historyColumn("state") + " = ?, "
                + historyColumn("updateTime") + " = ?"
                + " WHERE " + historyColumn("version") + " = ?"
                + " AND " + historyColumn("state") + " = ?"
                + " AND " + historyColumn("attempt") + " = ?"
                + " AND (" + historyColumn("baseline") + " IS NULL OR "
                + historyColumn("baseline") + " = ?)"
                + " AND (" + historyColumn("fake") + " IS NULL OR "
                + historyColumn("fake") + " = ?)";
        List<Object> params = new ArrayList<>();
        params.add(LedgerStates.PENDING);
        params.add(now());
        params.add(version);
        params.add(LedgerStates.MARKED_RAN);
        params.add(expectedAttempt);
        params.add(Boolean.FALSE);
        params.add(Boolean.FALSE);

        conditionalUpdate("fake-unmark-marked-ran", sql, params, version, LedgerStates.MARKED_RAN,
                expectedAttempt, LedgerStates.PENDING);
    }

    /**
     * Starts a rollback run: {@code SUCCEEDED -> ROLLING_BACK} with a new attempt and
     * {@code attempt_kind=ROLLBACK}. The forward {@code apply_attempt} is preserved.
     *
     * @return the rollback attempt number
     */
    public int beginRollback(String version, int expectedAttempt, Map<String, Object> metadata) {
        LedgerStateMachine.requireHistoryTransition(version, LedgerStates.SUCCEEDED,
                LedgerStates.ROLLING_BACK, false);

        int newAttempt = allocateAttempt(version, expectedAttempt);
        List<Object> params = new ArrayList<>();
        StringBuilder set = new StringBuilder();
        set.append(historyColumn("state")).append(" = ?, ")
                .append(historyColumn("attempt")).append(" = ?, ")
                .append(historyColumn("attemptKind")).append(" = ?, ")
                .append(historyColumn("updateTime")).append(" = ?");
        params.add(LedgerStates.ROLLING_BACK);
        params.add(newAttempt);
        params.add(LedgerRunKind.ROLLBACK.name());
        params.add(now());
        appendMetadata(set, params, metadata);

        String sql = "UPDATE " + historyTable() + " SET " + set
                + " WHERE " + historyColumn("version") + " = ?"
                + " AND " + historyColumn("state") + " = ?"
                + " AND " + historyColumn("attempt") + " = ?";
        params.add(version);
        params.add(LedgerStates.SUCCEEDED);
        params.add(expectedAttempt);

        conditionalUpdate("begin-migration-rollback", sql, params, version, LedgerStates.SUCCEEDED,
                expectedAttempt, LedgerStates.ROLLING_BACK);
        return newAttempt;
    }

    /**
     * Records the terminal state of a ROLLBACK attempt ({@code ROLLED_BACK} or
     * {@code DIRTY}) on a {@code ROLLING_BACK} history row.
     */
    public void finishRollback(String version, int attempt, String terminalState, long executionTime,
                               String errorCode, String errorMessage) {
        LedgerStateMachine.requireHistoryTransition(version, LedgerStates.ROLLING_BACK, terminalState, false);
        finishRun(version, attempt, LedgerStates.ROLLING_BACK, terminalState, executionTime, errorCode, errorMessage);
    }

    /**
     * Records the terminal state of a malformed residual run whose attempt is missing or
     * non-positive (R1 of the recovery decision table). The expected state and the observed
     * attempt value (or its absence) are the fencing predicate: zero rows is a typed conflict,
     * never a retry.
     *
     * <p>The row is not repaired here: the attempt value is left as observed, only the state
     * and the error summary are written.</p>
     */
    public void finishMalformedRun(String version, Integer observedAttempt, String expectedState,
                                   String terminalState, long executionTime,
                                   String errorCode, String errorMessage) {
        LedgerStateMachine.requireHistoryTransition(version, expectedState, terminalState, false);
        StringBuilder sql = new StringBuilder("UPDATE ").append(historyTable()).append(" SET ")
                .append(historyColumn("state")).append(" = ?, ")
                .append(historyColumn("executionTime")).append(" = ?, ")
                .append(historyColumn("errorCode")).append(" = ?, ")
                .append(historyColumn("errorMessage")).append(" = ?, ")
                .append(historyColumn("updateTime")).append(" = ?")
                .append(" WHERE ").append(historyColumn("version")).append(" = ?")
                .append(" AND ").append(historyColumn("state")).append(" = ?");

        List<Object> params = new ArrayList<>();
        params.add(terminalState);
        params.add(executionTime);
        params.add(errorCode);
        params.add(errorMessage);
        params.add(now());
        params.add(version);
        params.add(expectedState);
        if (observedAttempt == null) {
            sql.append(" AND ").append(historyColumn("attempt")).append(" IS NULL");
        } else {
            sql.append(" AND ").append(historyColumn("attempt")).append(" = ?");
            params.add(observedAttempt);
        }

        long updated = jdbcTemplate.executeUpdate(SQL.begin().querySpace(querySpace)
                .name("finish-malformed-migration-attempt").sql(sql.toString(), params.toArray()).end());
        if (updated != 1) {
            NopDbMigrationHistory actual = loadHistory(version);
            throw concurrentModification(version, expectedState, observedAttempt,
                    actual == null ? null : actual.getState(),
                    actual == null ? null : actual.getAttempt());
        }
    }

    private void finishRun(String version, int attempt, String expectedState, String terminalState,
                           long executionTime, String errorCode, String errorMessage) {
        String sql = "UPDATE " + historyTable() + " SET "
                + historyColumn("state") + " = ?, "
                + historyColumn("executionTime") + " = ?, "
                + historyColumn("errorCode") + " = ?, "
                + historyColumn("errorMessage") + " = ?, "
                + historyColumn("updateTime") + " = ?"
                + " WHERE " + historyColumn("version") + " = ?"
                + " AND " + historyColumn("state") + " = ?"
                + " AND " + historyColumn("attempt") + " = ?";

        List<Object> params = new ArrayList<>();
        params.add(terminalState);
        params.add(executionTime);
        params.add(errorCode);
        params.add(errorMessage);
        params.add(now());
        params.add(version);
        params.add(expectedState);
        params.add(attempt);

        conditionalUpdate("finish-migration-attempt", sql, params, version, expectedState, attempt, terminalState);
    }

    /**
     * {@code ROLLED_BACK -> PENDING} so the next migrate can start a fresh apply attempt.
     */
    public void resetToPending(String version, int attempt) {
        LedgerStateMachine.requireHistoryTransition(version, LedgerStates.ROLLED_BACK, LedgerStates.PENDING, false);
        String sql = "UPDATE " + historyTable() + " SET "
                + historyColumn("state") + " = ?, "
                + historyColumn("updateTime") + " = ?"
                + " WHERE " + historyColumn("version") + " = ?"
                + " AND " + historyColumn("state") + " = ?"
                + " AND " + historyColumn("attempt") + " = ?";
        List<Object> params = new ArrayList<>();
        params.add(LedgerStates.PENDING);
        params.add(now());
        params.add(version);
        params.add(LedgerStates.ROLLED_BACK);
        params.add(attempt);
        conditionalUpdate("reset-migration-to-pending", sql, params, version, LedgerStates.ROLLED_BACK,
                attempt, LedgerStates.PENDING);
    }

    // ------------------------------------------------------------------
    // repair writes (plan Phase 2: --mark-applied / --align-checksum / --remove-failed)
    // ------------------------------------------------------------------

    /**
     * {@code repair --mark-applied}: the repair-only edge {@code DIRTY -> SUCCEEDED} with
     * {@code fake=true} and a cleared error summary. The change rows are kept: they are the
     * audit of what the attempt actually did.
     */
    public void markApplied(String version, int expectedAttempt) {
        LedgerStateMachine.requireRepairHistoryTransition(version, LedgerStates.DIRTY,
                LedgerStates.SUCCEEDED, false);
        String sql = "UPDATE " + historyTable() + " SET "
                + historyColumn("state") + " = ?, "
                + historyColumn("fake") + " = ?, "
                + historyColumn("errorCode") + " = ?, "
                + historyColumn("errorMessage") + " = ?, "
                + historyColumn("updateTime") + " = ?"
                + " WHERE " + historyColumn("version") + " = ?"
                + " AND " + historyColumn("state") + " = ?"
                + " AND " + historyColumn("attempt") + " = ?";

        List<Object> params = new ArrayList<>();
        params.add(LedgerStates.SUCCEEDED);
        params.add(Boolean.TRUE);
        params.add(null);
        params.add(null);
        params.add(now());
        params.add(version);
        params.add(LedgerStates.DIRTY);
        params.add(expectedAttempt);

        conditionalUpdate("repair-mark-applied", sql, params, version, LedgerStates.DIRTY,
                expectedAttempt, LedgerStates.SUCCEEDED);
    }

    /**
     * {@code repair --align-checksum} on the history row: only the checksum value is written,
     * the state, the attempt and the checksum version are the fencing predicate and stay
     * unchanged (plan D13).
     */
    public void alignHistoryChecksum(NopDbMigrationHistory history, String checksum) {
        String version = history.getVersion();
        Integer attempt = history.getAttempt();
        StringBuilder sql = new StringBuilder("UPDATE ").append(historyTable()).append(" SET ")
                .append(historyColumn("checksum")).append(" = ?, ")
                .append(historyColumn("updateTime")).append(" = ?")
                .append(" WHERE ").append(historyColumn("version")).append(" = ?")
                .append(" AND ").append(historyColumn("state")).append(" = ?");
        List<Object> params = new ArrayList<>();
        params.add(checksum);
        params.add(now());
        params.add(version);
        params.add(history.getState());
        if (attempt == null) {
            sql.append(" AND ").append(historyColumn("attempt")).append(" IS NULL");
        } else {
            sql.append(" AND ").append(historyColumn("attempt")).append(" = ?");
            params.add(attempt);
        }

        long updated = jdbcTemplate.executeUpdate(SQL.begin().querySpace(querySpace)
                .name("repair-align-history-checksum").sql(sql.toString(), params.toArray()).end());
        if (updated != 1) {
            NopDbMigrationHistory actual = loadHistory(version);
            throw concurrentModification(version, history.getState(), attempt,
                    actual == null ? null : actual.getState(),
                    actual == null ? null : actual.getAttempt());
        }
        history.setChecksum(checksum);
    }

    /**
     * {@code repair --align-checksum} on one change row: only the checksum value is written,
     * the row state is the fencing predicate (plan D13).
     */
    public void alignChangeChecksum(NopDbMigrationChange row, String checksum) {
        String fromState = row.getState();
        String sql = "UPDATE " + changeTable() + " SET "
                + changeColumn("checksum") + " = ?"
                + " WHERE " + changeColumn("version") + " = ?"
                + " AND " + changeColumn("attempt") + " = ?"
                + " AND " + changeColumn("changeId") + " = ?"
                + " AND " + changeColumn("state") + " = ?";

        List<Object> params = new ArrayList<>();
        params.add(checksum);
        params.add(row.getVersion());
        params.add(row.getAttempt());
        params.add(row.getChangeId());
        params.add(fromState);

        long updated = jdbcTemplate.executeUpdate(SQL.begin().querySpace(querySpace)
                .name("repair-align-change-checksum").sql(sql, params.toArray()).end());
        if (updated != 1) {
            NopDbMigrationChange actual = loadChange(row.getVersion(), row.getAttempt(), row.getChangeId());
            throw changeConcurrentModification(row, fromState, fromState, actual);
        }
        row.setChecksum(checksum);
    }

    /**
     * Deletes the APPLY change rows of one attempt that are in the given (already validated)
     * states. The state list is part of the predicate: a row that changed concurrently is not
     * deleted.
     */
    public int deleteApplyChanges(String version, int attempt, Collection<String> states) {
        if (states == null || states.isEmpty()) {
            return 0;
        }
        String placeholders = states.stream().map(state -> "?").collect(Collectors.joining(", "));
        String sql = "DELETE FROM " + changeTable()
                + " WHERE " + changeColumn("version") + " = ?"
                + " AND " + changeColumn("attempt") + " = ?"
                + " AND " + changeColumn("runKind") + " = ?"
                + " AND " + changeColumn("state") + " IN (" + placeholders + ")";
        List<Object> params = new ArrayList<>();
        params.add(version);
        params.add(attempt);
        params.add(LedgerRunKind.APPLY.name());
        params.addAll(states);
        return (int) jdbcTemplate.executeUpdate(SQL.begin().querySpace(querySpace)
                .name("repair-delete-apply-changes").sql(sql, params.toArray()).end());
    }

    /**
     * Deletes the successfully finished inverse-operation rows that compensated one APPLY
     * attempt ({@code run_kind=ROLLBACK}, {@code apply_attempt=forward attempt}).
     */
    public int deleteCompensationChanges(String version, int applyAttempt) {
        String sql = "DELETE FROM " + changeTable()
                + " WHERE " + changeColumn("version") + " = ?"
                + " AND " + changeColumn("runKind") + " = ?"
                + " AND " + changeColumn("applyAttempt") + " = ?"
                + " AND " + changeColumn("state") + " = ?";
        return (int) jdbcTemplate.executeUpdate(SQL.begin().querySpace(querySpace)
                .name("repair-delete-compensation-changes")
                .sql(sql, version, LedgerRunKind.ROLLBACK.name(), applyAttempt,
                        LedgerStates.SUCCEEDED).end());
    }

    /**
     * {@code repair --remove-failed}: the repair-only edge {@code FAILED|DIRTY -> PENDING}
     * after the failed attempt rows were removed. The version row and the attempt sequence are
     * kept; the error summary is cleared.
     */
    public void resetToPendingByRepair(String version, int expectedAttempt, String expectedState) {
        LedgerStateMachine.requireRepairHistoryTransition(version, expectedState,
                LedgerStates.PENDING, false);
        String sql = "UPDATE " + historyTable() + " SET "
                + historyColumn("state") + " = ?, "
                + historyColumn("errorCode") + " = ?, "
                + historyColumn("errorMessage") + " = ?, "
                + historyColumn("updateTime") + " = ?"
                + " WHERE " + historyColumn("version") + " = ?"
                + " AND " + historyColumn("state") + " = ?"
                + " AND " + historyColumn("attempt") + " = ?";

        List<Object> params = new ArrayList<>();
        params.add(LedgerStates.PENDING);
        params.add(null);
        params.add(null);
        params.add(now());
        params.add(version);
        params.add(expectedState);
        params.add(expectedAttempt);

        conditionalUpdate("repair-reset-to-pending", sql, params, version, expectedState,
                expectedAttempt, LedgerStates.PENDING);
    }

    private void conditionalUpdate(String name, String sql, List<Object> params, String version,
                                   String expectedState, int expectedAttempt, String newState) {
        long updated = jdbcTemplate.executeUpdate(SQL.begin().querySpace(querySpace)
                .name(name).sql(sql, params.toArray()).end());
        if (updated == 1) {
            return;
        }
        NopDbMigrationHistory actual = loadHistory(version);
        throw concurrentModification(version, expectedState, expectedAttempt,
                actual == null ? null : actual.getState(),
                actual == null ? null : actual.getAttempt());
    }

    /**
     * Allocates the next compensation attempt without moving the history row (plan D6/M4): a
     * compensation attempt only lives in the change rows, so the history keeps its forward
     * APPLY attempt and there is no history state edge to perform.
     *
     * <p>The allocation is the single allocator of the ledger
     * ({@code max(history.attempt, max change attempt) + 1}). The history state and attempt are
     * re-verified before allocating: the whole-command lock already excludes another writer,
     * this check is the second fencing line and zero rows is a typed conflict, never a retry.</p>
     */
    public int allocateCompensationAttempt(String version, int expectedHistoryAttempt,
                                           String expectedState) {
        NopDbMigrationHistory history = loadHistory(version);
        if (history == null || !expectedState.equals(history.getState())
                || !Integer.valueOf(expectedHistoryAttempt).equals(history.getAttempt())) {
            throw concurrentModification(version, expectedState, expectedHistoryAttempt,
                    history == null ? null : history.getState(),
                    history == null ? null : history.getAttempt());
        }
        return allocateAttempt(version, expectedHistoryAttempt);
    }

    /**
     * Allocates the next compensation attempt and immediately fences the history row with a
     * conditional touch: the row must still be in the expected state and attempt, otherwise the
     * allocation is rejected (typed conflict). It never changes the history state or attempt.
     */
    public int beginCompensation(String version, int expectedHistoryAttempt, String expectedState) {
        int attempt = allocateCompensationAttempt(version, expectedHistoryAttempt, expectedState);
        String sql = "UPDATE " + historyTable() + " SET "
                + historyColumn("updateTime") + " = ?"
                + " WHERE " + historyColumn("version") + " = ?"
                + " AND " + historyColumn("state") + " = ?"
                + " AND " + historyColumn("attempt") + " = ?";
        List<Object> params = new ArrayList<>();
        params.add(now());
        params.add(version);
        params.add(expectedState);
        params.add(expectedHistoryAttempt);
        conditionalUpdate("begin-migration-compensation", sql, params, version, expectedState,
                expectedHistoryAttempt, expectedState);
        return attempt;
    }

    /**
     * The successful terminal state of a repair compensation (plan D6): the design edge
     * {@code DIRTY -> PENDING} with the forward attempt as fencing predicate. The history
     * attempt is not changed: the compensation attempt exists only in the change rows.
     */
    public void finishCompensation(String version, int expectedAttempt, boolean repeatable) {
        LedgerStateMachine.requireRepairHistoryTransition(version, LedgerStates.DIRTY,
                LedgerStates.PENDING, repeatable);
        String sql = "UPDATE " + historyTable() + " SET "
                + historyColumn("state") + " = ?, "
                + historyColumn("errorCode") + " = ?, "
                + historyColumn("errorMessage") + " = ?, "
                + historyColumn("updateTime") + " = ?"
                + " WHERE " + historyColumn("version") + " = ?"
                + " AND " + historyColumn("state") + " = ?"
                + " AND " + historyColumn("attempt") + " = ?";
        List<Object> params = new ArrayList<>();
        params.add(LedgerStates.PENDING);
        params.add(null);
        params.add(null);
        params.add(now());
        params.add(version);
        params.add(LedgerStates.DIRTY);
        params.add(expectedAttempt);
        conditionalUpdate("finish-migration-compensation", sql, params, version,
                LedgerStates.DIRTY, expectedAttempt, LedgerStates.PENDING);
    }

    /**
     * Rewrites the error summary of a failed compensation without changing the state (plan D6:
     * a failed compensation keeps the history {@code DIRTY}). The state and attempt are the
     * fencing predicate.
     */
    public void updateErrorSummary(String version, int expectedAttempt, String expectedState,
                                   String errorCode, String errorMessage) {
        String sql = "UPDATE " + historyTable() + " SET "
                + historyColumn("errorCode") + " = ?, "
                + historyColumn("errorMessage") + " = ?, "
                + historyColumn("updateTime") + " = ?"
                + " WHERE " + historyColumn("version") + " = ?"
                + " AND " + historyColumn("state") + " = ?"
                + " AND " + historyColumn("attempt") + " = ?";
        List<Object> params = new ArrayList<>();
        params.add(errorCode);
        params.add(errorMessage);
        params.add(now());
        params.add(version);
        params.add(expectedState);
        params.add(expectedAttempt);
        conditionalUpdate("update-migration-error-summary", sql, params, version, expectedState,
                expectedAttempt, expectedState);
    }

    private NopException concurrentModification(String version, String expectedState, Integer expectedAttempt,
                                                String actualState, Integer actualAttempt) {
        return new NopException(ERR_DB_MIGRATION_CONCURRENT_MODIFICATION)
                .param(ARG_VERSION, version)
                .param(ARG_EXPECTED_STATE, expectedState)
                .param(ARG_EXPECTED_ATTEMPT, expectedAttempt)
                .param(ARG_ACTUAL_STATE, actualState)
                .param(ARG_ACTUAL_ATTEMPT, actualAttempt);
    }

    // ------------------------------------------------------------------
    // change rows
    // ------------------------------------------------------------------

    public void insertChange(NopDbMigrationChange row) {
        List<IColumnModel> columns = changeColumns();
        String sql = "INSERT INTO " + changeTable() + " (" + selectList(columns) + ") VALUES ("
                + columns.stream().map(column -> "?").collect(Collectors.joining(", ")) + ")";
        Object[] values = columns.stream().map(column -> row.orm_propValueByName(column.getName())).toArray();
        jdbcTemplate.executeUpdate(SQL.begin().querySpace(querySpace)
                .name("insert-migration-change").sql(sql, values).end());
    }

    // ------------------------------------------------------------------
    // before-image columns (plan D5)
    // ------------------------------------------------------------------

    /**
     * Reads only the small before-image header columns ({@code status} / {@code kind} /
     * {@code reason}) of one change row. The content CLOB is never selected. Returns
     * {@code null} when the row (or the table) does not exist.
     */
    public NopDbMigrationChange loadBeforeImageHeader(String version, int attempt, String changeId) {
        if (!jdbcTemplate.existsTable(querySpace, MigrationLedgerModel.CHANGE_TABLE_NAME)) {
            return null;
        }
        List<IColumnModel> columns = beforeImageHeaderColumns();
        String sql = "SELECT " + selectList(columns) + " FROM " + changeTable()
                + " WHERE " + changeColumn("version") + " = ?"
                + " AND " + changeColumn("attempt") + " = ?"
                + " AND " + changeColumn("changeId") + " = ?";

        final NopDbMigrationChange[] result = new NopDbMigrationChange[1];
        jdbcTemplate.executeQuery(
                SQL.begin().querySpace(querySpace).name("load-migration-before-image-header")
                        .sql(sql, version, attempt, changeId).end(),
                dataSet -> {
                    for (IDataRow row : dataSet) {
                        NopDbMigrationChange entity = ledgerModel.newChangeEntity();
                        readInto(row, entity, columns);
                        result[0] = entity;
                        break;
                    }
                    return null;
                });
        return result[0];
    }

    /**
     * Reads only the before-image content CLOB of one change row. It is the single content
     * entry of the ledger and is only called by the inverse generation, never by a standard
     * load or a log path. Returns {@code null} when the row (or the content) is absent.
     */
    public String loadBeforeImageContent(String version, int attempt, String changeId) {
        if (!jdbcTemplate.existsTable(querySpace, MigrationLedgerModel.CHANGE_TABLE_NAME)) {
            return null;
        }
        String sql = "SELECT " + changeColumn(MigrationLedgerModel.PROP_BEFORE_IMAGE) + " FROM " + changeTable()
                + " WHERE " + changeColumn("version") + " = ?"
                + " AND " + changeColumn("attempt") + " = ?"
                + " AND " + changeColumn("changeId") + " = ?";

        final String[] result = new String[1];
        jdbcTemplate.executeQuery(
                SQL.begin().querySpace(querySpace).name("load-migration-before-image-content")
                        .sql(sql, version, attempt, changeId).end(),
                dataSet -> {
                    for (IDataRow row : dataSet) {
                        result[0] = row.getString(0);
                        break;
                    }
                    return null;
                });
        return result[0];
    }

    /**
     * Writes the before-image header and content of a change row that is still
     * {@code RUNNING}. The state is a fencing predicate and is never changed by this write:
     * the capture is evidence attached to the intent row, not a change-level transition.
     * Zero updated rows is a typed conflict, never a retry.
     */
    public void updateBeforeImage(NopDbMigrationChange row, String status, String kind,
                                  String reason, String content) {
        String sql = "UPDATE " + changeTable() + " SET "
                + changeColumn(MigrationLedgerModel.PROP_BEFORE_IMAGE_STATUS) + " = ?, "
                + changeColumn(MigrationLedgerModel.PROP_BEFORE_IMAGE_KIND) + " = ?, "
                + changeColumn(MigrationLedgerModel.PROP_BEFORE_IMAGE_REASON) + " = ?, "
                + changeColumn(MigrationLedgerModel.PROP_BEFORE_IMAGE) + " = ?"
                + " WHERE " + changeColumn("version") + " = ?"
                + " AND " + changeColumn("attempt") + " = ?"
                + " AND " + changeColumn("changeId") + " = ?"
                + " AND " + changeColumn("state") + " = ?";

        long updated = jdbcTemplate.executeUpdate(SQL.begin().querySpace(querySpace)
                .name("update-migration-before-image").sql(sql, status, kind, reason, content,
                        row.getVersion(), row.getAttempt(), row.getChangeId(), LedgerStates.RUNNING).end());
        if (updated != 1) {
            NopDbMigrationChange actual = loadChange(row.getVersion(), row.getAttempt(), row.getChangeId());
            throw changeConcurrentModification(row, LedgerStates.RUNNING, "BEFORE_IMAGE", actual);
        }
        row.setBeforeImageStatus(status);
        row.setBeforeImageKind(kind);
        row.setBeforeImageReason(reason);
        row.setBeforeImage(content);
    }

    /**
     * Conditional update of a change row ({@code RUNNING -> SUCCEEDED/FAILED}). Zero rows
     * is a fencing failure: typed conflict, never a retry.
     */
    public void finishChange(NopDbMigrationChange row, String newState, Long executionTime,
                             String errorCode, String errorMessage) {
        String fromState = row.getState();
        LedgerStateMachine.requireChangeTransition(row.getVersion(), fromState, newState);

        String sql = "UPDATE " + changeTable() + " SET "
                + changeColumn("state") + " = ?, "
                + changeColumn("executionTime") + " = ?, "
                + changeColumn("errorCode") + " = ?, "
                + changeColumn("errorMessage") + " = ?"
                + " WHERE " + changeColumn("version") + " = ?"
                + " AND " + changeColumn("attempt") + " = ?"
                + " AND " + changeColumn("changeId") + " = ?"
                + " AND " + changeColumn("state") + " = ?";

        List<Object> params = new ArrayList<>();
        params.add(newState);
        params.add(executionTime);
        params.add(errorCode);
        params.add(errorMessage);
        params.add(row.getVersion());
        params.add(row.getAttempt());
        params.add(row.getChangeId());
        params.add(fromState);

        long updated = jdbcTemplate.executeUpdate(SQL.begin().querySpace(querySpace)
                .name("finish-migration-change").sql(sql, params.toArray()).end());
        if (updated != 1) {
            NopDbMigrationChange actual = loadChange(row.getVersion(), row.getAttempt(), row.getChangeId());
            throw changeConcurrentModification(row, fromState, newState, actual);
        }
        row.setState(newState);
        row.setExecutionTime(executionTime);
        row.setErrorCode(errorCode);
        row.setErrorMessage(errorMessage);
    }

    /**
     * Marks the forward change row compensated by a successful rollback run.
     */
    public void markCompensated(NopDbMigrationChange forward, int rollbackAttempt) {
        String fromState = forward.getState();
        LedgerStateMachine.requireChangeTransition(forward.getVersion(), fromState, LedgerStates.COMPENSATED);

        String sql = "UPDATE " + changeTable() + " SET "
                + changeColumn("state") + " = ?, "
                + changeColumn("compensatedByAttempt") + " = ?"
                + " WHERE " + changeColumn("version") + " = ?"
                + " AND " + changeColumn("attempt") + " = ?"
                + " AND " + changeColumn("changeId") + " = ?"
                + " AND " + changeColumn("state") + " = ?";

        List<Object> params = new ArrayList<>();
        params.add(LedgerStates.COMPENSATED);
        params.add(rollbackAttempt);
        params.add(forward.getVersion());
        params.add(forward.getAttempt());
        params.add(forward.getChangeId());
        params.add(fromState);

        long updated = jdbcTemplate.executeUpdate(SQL.begin().querySpace(querySpace)
                .name("compensate-migration-change").sql(sql, params.toArray()).end());
        if (updated != 1) {
            NopDbMigrationChange actual = loadChange(forward.getVersion(), forward.getAttempt(),
                    forward.getChangeId());
            throw changeConcurrentModification(forward, fromState, LedgerStates.COMPENSATED, actual);
        }
        forward.setState(LedgerStates.COMPENSATED);
        forward.setCompensatedByAttempt(rollbackAttempt);
    }

    /**
     * Marks the forward change row as failed compensation. The
     * {@code compensated_by_attempt} column is only written by a successful
     * compensation, never by a failure.
     *
     * @return {@code true} when the row changed to {@code COMPENSATION_FAILED};
     * {@code false} when it already was {@code COMPENSATION_FAILED} (a retry failed
     * again, the state is unchanged)
     */
    public boolean markCompensationFailed(NopDbMigrationChange forward) {
        String fromState = forward.getState();
        if (LedgerStates.COMPENSATION_FAILED.equals(fromState)) {
            return false;
        }
        LedgerStateMachine.requireChangeTransition(forward.getVersion(), fromState,
                LedgerStates.COMPENSATION_FAILED);

        String sql = "UPDATE " + changeTable() + " SET "
                + changeColumn("state") + " = ?"
                + " WHERE " + changeColumn("version") + " = ?"
                + " AND " + changeColumn("attempt") + " = ?"
                + " AND " + changeColumn("changeId") + " = ?"
                + " AND " + changeColumn("state") + " = ?";

        List<Object> params = new ArrayList<>();
        params.add(LedgerStates.COMPENSATION_FAILED);
        params.add(forward.getVersion());
        params.add(forward.getAttempt());
        params.add(forward.getChangeId());
        params.add(fromState);

        long updated = jdbcTemplate.executeUpdate(SQL.begin().querySpace(querySpace)
                .name("fail-migration-compensation").sql(sql, params.toArray()).end());
        if (updated != 1) {
            NopDbMigrationChange actual = loadChange(forward.getVersion(), forward.getAttempt(),
                    forward.getChangeId());
            throw changeConcurrentModification(forward, fromState, LedgerStates.COMPENSATION_FAILED, actual);
        }
        forward.setState(LedgerStates.COMPENSATION_FAILED);
        return true;
    }

    /**
     * Loads the change rows of one attempt, ordered by their changeset position.
     */
    public List<NopDbMigrationChange> loadChanges(String version, int attempt) {
        if (!jdbcTemplate.existsTable(querySpace, MigrationLedgerModel.CHANGE_TABLE_NAME)) {
            return new ArrayList<>();
        }
        List<IColumnModel> columns = changeColumns();
        String sql = "SELECT " + selectList(columns) + " FROM " + changeTable()
                + " WHERE " + changeColumn("version") + " = ?"
                + " AND " + changeColumn("attempt") + " = ?"
                + " ORDER BY " + changeColumn("changeOrder");

        List<NopDbMigrationChange> result = new ArrayList<>();
        try {
            jdbcTemplate.executeQuery(
                    SQL.begin().querySpace(querySpace).name("load-migration-changes")
                            .sql(sql, version, attempt).end(),
                    dataSet -> {
                        for (IDataRow row : dataSet) {
                            NopDbMigrationChange entity = ledgerModel.newChangeEntity();
                            readInto(row, entity, columns);
                            result.add(entity);
                        }
                        return null;
                    });
        } catch (NopException e) {
            throw e;
        } catch (Exception e) {
            throw historyQueryFailed(e);
        }
        return result;
    }

    /**
     * The number of change rows of one version over every attempt and run kind. The
     * baseline entry uses it to accept only a pristine seed row (plan D5); a missing change
     * table has zero rows and is never created here.
     */
    public int countChanges(String version) {
        if (!jdbcTemplate.existsTable(querySpace, MigrationLedgerModel.CHANGE_TABLE_NAME)) {
            return 0;
        }
        Long count = jdbcTemplate.findLong(SQL.begin().querySpace(querySpace)
                .name("count-migration-changes")
                .sql("SELECT COUNT(*) FROM " + changeTable()
                        + " WHERE " + changeColumn("version") + " = ?", version)
                .end(), 0L);
        return count == null ? 0 : count.intValue();
    }

    /**
     * Loads the change rows of every run that compensated one forward APPLY attempt
     * ({@code apply_attempt = ?}) filtered by run kind, ordered by attempt and changeset
     * position. The compensation re-entry reads its previous inverse rows with it.
     */
    public List<NopDbMigrationChange> loadChangesByApplyAttempt(String version, int applyAttempt,
                                                                String runKind) {
        if (!jdbcTemplate.existsTable(querySpace, MigrationLedgerModel.CHANGE_TABLE_NAME)) {
            return new ArrayList<>();
        }
        List<IColumnModel> columns = changeColumns();
        String sql = "SELECT " + selectList(columns) + " FROM " + changeTable()
                + " WHERE " + changeColumn("version") + " = ?"
                + " AND " + changeColumn("applyAttempt") + " = ?"
                + " AND " + changeColumn("runKind") + " = ?"
                + " ORDER BY " + changeColumn("attempt") + ", " + changeColumn("changeOrder");

        List<NopDbMigrationChange> result = new ArrayList<>();
        try {
            jdbcTemplate.executeQuery(
                    SQL.begin().querySpace(querySpace).name("load-migration-changes-by-apply-attempt")
                            .sql(sql, version, applyAttempt, runKind).end(),
                    dataSet -> {
                        for (IDataRow row : dataSet) {
                            NopDbMigrationChange entity = ledgerModel.newChangeEntity();
                            readInto(row, entity, columns);
                            result.add(entity);
                        }
                        return null;
                    });
        } catch (NopException e) {
            throw e;
        } catch (Exception e) {
            throw historyQueryFailed(e);
        }
        return result;
    }

    /**
     * Read-only load of every change row, ordered by version, attempt and changeset position.
     * A missing ledger table yields an empty list. The residual scan uses it to validate the
     * state tokens of all rows and to attach the rows of one attempt (and the RUNNING rows of
     * other attempts) to their history residue.
     */
    public List<NopDbMigrationChange> loadAllChanges() {
        if (!jdbcTemplate.existsTable(querySpace, MigrationLedgerModel.CHANGE_TABLE_NAME)) {
            return new ArrayList<>();
        }
        List<IColumnModel> columns = changeColumns();
        String sql = "SELECT " + selectList(columns) + " FROM " + changeTable()
                + " ORDER BY " + changeColumn("version") + ", " + changeColumn("attempt")
                + ", " + changeColumn("changeOrder");

        List<NopDbMigrationChange> result = new ArrayList<>();
        try {
            jdbcTemplate.executeQuery(
                    SQL.begin().querySpace(querySpace).name("load-all-migration-changes").sql(sql).end(),
                    dataSet -> {
                        for (IDataRow row : dataSet) {
                            NopDbMigrationChange entity = ledgerModel.newChangeEntity();
                            readInto(row, entity, columns);
                            result.add(entity);
                        }
                        return null;
                    });
        } catch (NopException e) {
            throw e;
        } catch (Exception e) {
            throw historyQueryFailed(e);
        }
        return result;
    }

    /**
     * Whether a change row with the given identity parts exists (used to detect an
     * inverse operation already succeeded in an earlier rollback attempt).
     */
    public boolean existsChange(String version, int applyAttempt, String changeId, String runKind, String state) {
        if (!jdbcTemplate.existsTable(querySpace, MigrationLedgerModel.CHANGE_TABLE_NAME)) {
            return false;
        }
        String sql = "SELECT 1 FROM " + changeTable()
                + " WHERE " + changeColumn("version") + " = ?"
                + " AND " + changeColumn("applyAttempt") + " = ?"
                + " AND " + changeColumn("changeId") + " = ?"
                + " AND " + changeColumn("runKind") + " = ?"
                + " AND " + changeColumn("state") + " = ?";
        return jdbcTemplate.exists(SQL.begin().querySpace(querySpace)
                .name("exists-migration-change").sql(sql, version, applyAttempt, changeId, runKind, state).end());
    }

    public NopDbMigrationChange loadChange(String version, int attempt, String changeId) {
        if (!jdbcTemplate.existsTable(querySpace, MigrationLedgerModel.CHANGE_TABLE_NAME)) {
            return null;
        }
        List<IColumnModel> columns = changeColumns();
        String sql = "SELECT " + selectList(columns) + " FROM " + changeTable()
                + " WHERE " + changeColumn("version") + " = ?"
                + " AND " + changeColumn("attempt") + " = ?"
                + " AND " + changeColumn("changeId") + " = ?";

        final NopDbMigrationChange[] result = new NopDbMigrationChange[1];
        jdbcTemplate.executeQuery(
                SQL.begin().querySpace(querySpace).name("load-migration-change")
                        .sql(sql, version, attempt, changeId).end(),
                dataSet -> {
                    for (IDataRow row : dataSet) {
                        NopDbMigrationChange entity = ledgerModel.newChangeEntity();
                        readInto(row, entity, columns);
                        result[0] = entity;
                        break;
                    }
                    return null;
                });
        return result[0];
    }

    private NopException changeConcurrentModification(NopDbMigrationChange row, String expectedState,
                                                      String newState, NopDbMigrationChange actual) {
        return new NopException(ERR_DB_MIGRATION_CHANGE_CONCURRENT_MODIFICATION)
                .param(ARG_CHANGE_ID, row.getChangeId())
                .param(ARG_VERSION, row.getVersion())
                .param(ARG_ATTEMPT, row.getAttempt())
                .param(ARG_EXPECTED_STATE, expectedState)
                .param(ARG_ACTUAL_STATE, actual == null ? null : actual.getState());
    }

    // ------------------------------------------------------------------
    // model-driven SQL helpers
    // ------------------------------------------------------------------

    private List<IColumnModel> historyColumns() {
        return new ArrayList<>(ledgerModel.getHistoryEntity().getColumns());
    }

    private List<IColumnModel> changeColumns() {
        // the before-image columns (especially the content CLOB) are excluded from every
        // standard projection: they are only reachable through the dedicated entries above
        List<IColumnModel> columns = new ArrayList<>();
        for (IColumnModel column : ledgerModel.getChangeEntity().getColumns()) {
            if (!isBeforeImageColumn(column.getName())) {
                columns.add(column);
            }
        }
        return columns;
    }

    private List<IColumnModel> beforeImageHeaderColumns() {
        // the identity columns make the returned carrier addressable; the content CLOB is
        // never part of this projection
        List<IColumnModel> columns = new ArrayList<>(ledgerModel.getChangeEntity().getPkColumns());
        for (String prop : MigrationLedgerModel.CHANGE_BEFORE_IMAGE_HEADER_PROPS) {
            columns.add(MigrationLedgerModel.requireColumn(ledgerModel.getChangeEntity(), prop));
        }
        return columns;
    }

    private static boolean isBeforeImageColumn(String propName) {
        for (String prop : MigrationLedgerModel.CHANGE_BEFORE_IMAGE_PROPS) {
            if (prop.equals(propName)) {
                return true;
            }
        }
        return false;
    }

    private String selectList(List<IColumnModel> columns) {
        return columns.stream().map(column -> getDialect().normalizeColumnName(column.getCode()))
                .collect(Collectors.joining(", "));
    }

    private static void readInto(IDataRow row, DynamicOrmEntity entity, List<IColumnModel> columns) {
        for (int i = 0; i < columns.size(); i++) {
            IColumnModel column = columns.get(i);
            entity.orm_propValueByName(column.getName(), readColumn(row, i, column));
        }
    }

    private static Object readColumn(IDataRow row, int index, IColumnModel column) {
        switch (column.getStdDataType()) {
            case INT:
                return row.getInt(index);
            case LONG:
                return row.getLong(index);
            case DATETIME:
                return row.getLocalDateTime(index);
            case TIMESTAMP:
                return row.getTimestamp(index);
            case BOOLEAN:
                return row.getBoolean(index);
            case STRING:
                return row.getString(index);
            default:
                return row.getObject(index);
        }
    }

    private void appendMetadata(StringBuilder set, List<Object> params, Map<String, Object> metadata) {
        if (metadata == null) {
            return;
        }
        for (Map.Entry<String, Object> entry : metadata.entrySet()) {
            set.append(", ").append(historyColumn(entry.getKey())).append(" = ?");
            params.add(entry.getValue());
        }
    }

    private static LocalDateTime now() {
        return CoreMetrics.currentDateTime();
    }

    private NopException historyQueryFailed(Exception e) {
        return new NopException(ERR_DB_MIGRATION_HISTORY_QUERY_FAILED, e)
                .param(ARG_TABLE_NAME, MigrationLedgerModel.HISTORY_TABLE_NAME)
                .param(ARG_QUERY_SPACE, querySpace);
    }
}
