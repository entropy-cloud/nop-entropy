/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.convert.ConvertHelper;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.time.CoreMetrics;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dataset.IDataRow;
import io.nop.db.migration.ledger.LedgerChecksumVersions;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationLedgerBootstrap;
import io.nop.db.migration.ledger.MigrationLedgerModel;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.ledger.MigrationLedgerUpgrade;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.orm.model.IColumnModel;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static io.nop.db.migration.DbMigrationErrors.ARG_EXPECTED_STATE;
import static io.nop.db.migration.DbMigrationErrors.ARG_QUERY_SPACE;
import static io.nop.db.migration.DbMigrationErrors.ARG_STATE;
import static io.nop.db.migration.DbMigrationErrors.ARG_TABLE_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_HISTORY_QUERY_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_INVALID_STATE_TRANSITION;

/**
 * Access to the migration history ledger. The schema is owned by
 * {@link MigrationLedgerModel}: bootstrap/self-heal renders all DDL from the
 * ORM entity models, and every column reference below comes from the same
 * model (no hand-written column list). Read-only entries never execute DDL.
 */
public class MigrationHistoryManager {

    public static final String TABLE_NAME = MigrationLedgerModel.HISTORY_TABLE_NAME;

    /**
     * DDL guard resource suffix (D1): the full name is
     * {@code db-migration/<querySpace>:ledger-ddl}.
     */
    public static final String GUARD_LOCK_DDL = "ledger-ddl";
    /**
     * Per-version write guard resource prefix (D1): the full name is
     * {@code db-migration/<querySpace>:record/<version>}.
     */
    public static final String GUARD_LOCK_VERSION_PREFIX = "record/";

    /** 裁定⑧：守卫锁获取超时（缺省常量，零新配置键）。 */
    private static final long GUARD_LOCK_TIMEOUT_MS = 30_000L;

    /**
     * History columns read back into a {@link MigrationRecord}, in select order.
     * The row is read by position because JDBC drivers return the column labels
     * with the case used when the table was created.
     */
    private static final String[] RECORD_PROPS = {
            "version", "description", "type", "scriptLocation", "checksum", "checksumVersion", "installedOn",
            "executionTime", "state", "installedBy", "attempt", "attemptKind", "applyAttempt",
            "errorCode", "errorMessage"
    };

    /** Columns written on insert. */
    private static final String[] INSERT_PROPS = {
            "version", "description", "type", "scriptLocation", "checksum", "checksumVersion", "installedOn",
            "executionTime", "state", "installedBy", "attempt", "attemptKind", "applyAttempt",
            "errorCode", "errorMessage", "createTime"
    };

    /** Columns written on update (the version key and the creation time are immutable). */
    private static final String[] UPDATE_PROPS = {
            "description", "type", "scriptLocation", "checksum", "checksumVersion", "installedOn",
            "executionTime", "state", "installedBy", "attempt", "attemptKind", "applyAttempt",
            "errorCode", "errorMessage", "updateTime"
    };

    private final IJdbcTemplate jdbcTemplate;
    private final String querySpace;
    private final MigrationLedgerModel ledgerModel;
    private final MigrationLedgerStore ledgerStore;
    private volatile IMigrationLockGuard guard;
    private volatile MigrationLeaseRegistry leaseRegistry = new MigrationLeaseRegistry();

    public MigrationHistoryManager(IJdbcTemplate jdbcTemplate, String querySpace) {
        this(jdbcTemplate, querySpace, MigrationLedgerModel.load());
    }

    public MigrationHistoryManager(IJdbcTemplate jdbcTemplate, String querySpace,
                                   MigrationLedgerModel ledgerModel) {
        this.jdbcTemplate = jdbcTemplate;
        this.querySpace = querySpace != null ? querySpace : "default";
        this.ledgerModel = ledgerModel;
        this.ledgerStore = new MigrationLedgerStore(jdbcTemplate, this.querySpace, ledgerModel);
    }

    public MigrationLedgerModel getLedgerModel() {
        return ledgerModel;
    }

    /**
     * Row access with conditional state transitions (D10). The engine writes all
     * ledger state through this store; the legacy upsert entry below is kept only
     * for compatibility.
     */
    public MigrationLedgerStore getLedgerStore() {
        return ledgerStore;
    }

    /**
     * Mutual-exclusion guard injection (test seam). The default is the lease-backed guard
     * table of the command-lock family.
     */
    public void setLockGuard(IMigrationLockGuard guard) {
        this.guard = guard;
    }

    /**
     * The renewal set the inner guards register their leases in. The command lock may share
     * its registry so the renewal phase renews the whole-command and inner leases together
     * (D6).
     */
    public void setLeaseRegistry(MigrationLeaseRegistry leaseRegistry) {
        if (leaseRegistry != null) {
            this.leaseRegistry = leaseRegistry;
        }
    }

    public MigrationLeaseRegistry getLeaseRegistry() {
        return leaseRegistry;
    }

    /**
     * Cross-process mutual-exclusion guard of the ledger: the lease-backed guard table of
     * the command-lock family (no dialect selection in Java, D1/D3/D12).
     */
    private IMigrationLockGuard guard() {
        IMigrationLockGuard g = guard;
        if (g == null) {
            synchronized (this) {
                if (guard == null)
                    guard = new GuardTableLockGuard(jdbcTemplate, querySpace,
                            GUARD_LOCK_TIMEOUT_MS, MigrationLockConfig.DEFAULT_LEASE_TIME_MILLIS,
                            GuardTableLockGuard.DEFAULT_RETRY_INTERVAL_MILLIS, leaseRegistry);
                g = guard;
            }
        }
        return g;
    }

    private String guardLockName(String suffix) {
        return IMigrationLock.resourceId(querySpace) + ":" + suffix;
    }

    private IDialect dialect() {
        return jdbcTemplate.getDialectForQuerySpace(querySpace);
    }

    private String tableName() {
        return dialect().normalizeTableName(TABLE_NAME);
    }

    private String col(String prop) {
        return dialect().normalizeColumnName(ledgerModel.historyColumn(prop));
    }

    /**
     * Read-only entry: returns the applied versions (SUCCEEDED / MARKED_RAN).
     * A missing ledger table yields an empty set; this method never creates a
     * table and never writes to the ledger.
     */
    public Set<String> getExecutedVersions() {
        Set<String> versions = new HashSet<>();

        if (!tableExists()) {
            return versions;
        }

        String sql = "SELECT " + col("version") + " FROM " + tableName()
                + " WHERE " + col("state") + " IN (?, ?) ORDER BY " + col("installedOn");

        try {
            jdbcTemplate.executeQuery(
                SQL.begin().querySpace(querySpace).sql(sql,
                        LedgerStates.SUCCEEDED, LedgerStates.MARKED_RAN).end(),
                dataSet -> {
                    for (IDataRow row : dataSet) {
                        versions.add(row.getString(0));
                    }
                    return null;
                }
            );
        } catch (Exception e) {
            throw historyQueryFailed(e);
        }

        return versions;
    }

    /**
     * Ensures the ledger schema is present and compatible: creates missing
     * tables, heals missing columns/indexes and rejects incompatible (v1)
     * ledgers. Serialized across processes by the DDL guard lock.
     */
    public void ensureHistoryTableExists(IDialect dialect) {
        // 裁定⑧：DDL 守卫段跨进程互斥串行化——check-then-act 在锁内重查，多节点并发启动
        // DDL 重复执行面闭合（持锁失败类型化异常，启动重试面承接，非静默继续）
        // D6/design 04 §7.7：升级 marker 未完成时 migrate/rollback 一律拒绝，只有
        // upgrade-ledger 可以继续；该检查必须先于任何账本 DDL。
        MigrationLedgerUpgrade.checkNoIncompleteUpgrade(jdbcTemplate, querySpace, ledgerModel);
        guard().withLock(guardLockName(GUARD_LOCK_DDL), () -> {
            IDialect ddlDialect = dialect != null ? dialect : dialect();
            new MigrationLedgerBootstrap(jdbcTemplate, querySpace, ledgerModel).bootstrap(ddlDialect);
        });
    }

    /**
     * LEGACY / COMPATIBILITY entry, not a second authoritative write path.
     *
     * <p>The migration engine no longer calls this method: it drives the ledger
     * through the conditional state transitions of
     * {@link MigrationLedgerStore} and {@link io.nop.db.migration.ledger.LedgerStateMachine}.
     * The upsert below is kept for existing callers (tests, external tools) that
     * record an already-decided row. New code must use the state machine.</p>
     */
    public void recordMigration(MigrationRecord record) {
        if (record.getState() == null) {
            // a row without a state would be silently invisible to the state
            // predicate; reject it instead of writing a half-filled row
            throw new NopException(ERR_DB_MIGRATION_INVALID_STATE_TRANSITION)
                    .param(ARG_VERSION, record.getVersion())
                    .param(ARG_STATE, null)
                    .param(ARG_EXPECTED_STATE, LedgerStates.SUCCEEDED);
        }

        // 裁定⑧：按版本键域的互斥写段——同版本并发执行被互斥拒绝，仅单节点执行并落账
        guard().withLock(guardLockName(GUARD_LOCK_VERSION_PREFIX + record.getVersion()), () -> {
            // A version may already have a history row (e.g. a previous failed
            // attempt, or a repeatable migration being re-executed). Replace the
            // existing row with a single UPDATE, and only INSERT when no row
            // exists. The previous DELETE+INSERT pair was not atomic: if the
            // process died (or the INSERT failed, e.g. a description longer than
            // VARCHAR(500)) between the two statements, the version's history row
            // was already gone and the migration would silently re-execute.
            long now = CoreMetrics.currentTimeMillis();
            String updateSql = "UPDATE " + tableName() + " SET "
                    + Arrays.stream(UPDATE_PROPS).map(prop -> col(prop) + " = ?")
                    .collect(Collectors.joining(", "))
                    + " WHERE " + col("version") + " = ?";

            List<Object> updateValues = new ArrayList<>();
            for (String prop : UPDATE_PROPS) {
                updateValues.add(value(prop, record, now));
            }
            updateValues.add(record.getVersion());

            long updated = jdbcTemplate.executeUpdate(
                SQL.begin()
                    .querySpace(querySpace)
                    .name("update-migration-record")
                    .sql(updateSql, updateValues.toArray())
                    .end()
            );

            if (updated > 0) {
                return;
            }

            String insertSql = "INSERT INTO " + tableName() + " ("
                    + Arrays.stream(INSERT_PROPS).map(this::col).collect(Collectors.joining(", "))
                    + ") VALUES ("
                    + Arrays.stream(INSERT_PROPS).map(prop -> "?").collect(Collectors.joining(", "))
                    + ")";

            List<Object> insertValues = new ArrayList<>();
            for (String prop : INSERT_PROPS) {
                insertValues.add(value(prop, record, now));
            }

            try {
                jdbcTemplate.executeUpdate(
                    SQL.begin()
                        .querySpace(querySpace)
                        .name("record-migration")
                        .sql(insertSql, insertValues.toArray())
                        .end()
                );
            } catch (Exception insertConflict) {
                // 裁定⑧：条件 INSERT 捕获唯一约束冲突回落 UPDATE 一次（有界）——多节点并发
                // UPDATE 双 0 行时恰一 INSERT 成功、败者回落 UPDATE 覆盖，终态单行。
                // upsert 覆盖语义完整保留（RP-1：禁「冲突即拒绝/insert-only」方向）。
                long fallback = jdbcTemplate.executeUpdate(
                    SQL.begin()
                        .querySpace(querySpace)
                        .name("record-migration-conflict-fallback")
                        .sql(updateSql, updateValues.toArray())
                        .end()
                );
                if (fallback != 1)
                    throw insertConflict;
            }
        });
    }

    private Object value(String prop, MigrationRecord record, long now) {
        switch (prop) {
            case "version":
                return record.getVersion();
            case "description":
                return record.getDescription();
            case "type":
                return record.getType();
            case "scriptLocation":
                return record.getScriptLocation();
            case "checksum":
                return record.getChecksum();
            case "checksumVersion":
                // checksum and checksum_version are written as a pair. A row that
                // carries a checksum but no version can only be a pre-versioning
                // row, and LEGACY_UNKNOWN keeps it out of automatic comparison (D8)
                return record.getChecksumVersion() != null
                        ? record.getChecksumVersion() : LedgerChecksumVersions.LEGACY_UNKNOWN;
            case "state":
                return record.getState();
            case "installedBy":
                return record.getInstalledBy();
            case "installedOn":
                // boundary conversion: the record keeps java.util.Date, the ledger column is
                // a java.time.LocalDateTime (ORM datetime domain)
                return record.getInstalledOn() != null
                        ? ConvertHelper.toLocalDateTime(record.getInstalledOn())
                        : ConvertHelper.millisToLocalDateTime(now);
            case "executionTime":
                return record.getExecutionTime();
            case "attempt":
                // attempt allocation is owned by the Phase 3 state machine; until
                // then a recorded row is always the first APPLY attempt
                return record.getAttempt() != null ? record.getAttempt() : 1;
            case "attemptKind":
                return record.getAttemptKind() != null
                        ? record.getAttemptKind() : LedgerRunKind.APPLY.name();
            case "applyAttempt":
                return record.getApplyAttempt() != null ? record.getApplyAttempt() : 1;
            case "errorCode":
                return record.getErrorCode();
            case "errorMessage":
                return record.getErrorMessage();
            case "createTime":
            case "updateTime":
                return ConvertHelper.millisToLocalDateTime(now);
            default:
                throw new IllegalArgumentException("unknown ledger column prop: " + prop);
        }
    }

    /**
     * Read-only entry: returns the history row of one version, or {@code null}
     * when the table or the row does not exist. Never creates the table.
     */
    public MigrationRecord getMigrationByVersion(String version) {
        if (!tableExists()) {
            return null;
        }

        String sql = "SELECT "
                + Arrays.stream(RECORD_PROPS).map(this::col).collect(Collectors.joining(", "))
                + " FROM " + tableName() + " WHERE " + col("version") + " = ?";

        final MigrationRecord[] result = new MigrationRecord[1];

        try {
            jdbcTemplate.executeQuery(
                SQL.begin()
                    .querySpace(querySpace)
                    .name("get-migration-by-version")
                    .sql(sql, version)
                    .end(),
                dataSet -> {
                    for (IDataRow row : dataSet) {
                        result[0] = toRecord(row);
                        break;
                    }
                    return null;
                }
            );
        } catch (Exception e) {
            throw historyQueryFailed(e);
        }

        return result[0];
    }

    private MigrationRecord toRecord(IDataRow row) {
        // the generated entity is a transient typed row carrier: it is attached
        // to the loaded entity model but never managed by an ORM session
        NopDbMigrationHistory entity = ledgerModel.newHistoryEntity();
        for (int i = 0; i < RECORD_PROPS.length; i++) {
            String prop = RECORD_PROPS[i];
            IColumnModel column = MigrationLedgerModel.requireColumn(ledgerModel.getHistoryEntity(), prop);
            entity.orm_propValueByName(prop, readColumn(row, i, column));
        }
        return toRecord(entity);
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

    private MigrationRecord toRecord(NopDbMigrationHistory entity) {
        MigrationRecord record = new MigrationRecord();
        record.setVersion(entity.getVersion());
        record.setDescription(entity.getDescription());
        record.setType(entity.getType());
        record.setScriptLocation(entity.getScriptLocation());
        record.setChecksum(entity.getChecksum());
        record.setChecksumVersion(entity.getChecksumVersion());
        // boundary conversion: the ORM column is a LocalDateTime, the record keeps Date
        record.setInstalledOn(entity.getInstalledOn() == null ? null
                : new Date(ConvertHelper.localDateTimeToMillis(entity.getInstalledOn())));
        record.setExecutionTime(entity.getExecutionTime() == null ? 0L : entity.getExecutionTime());
        record.setState(entity.getState());
        record.setInstalledBy(entity.getInstalledBy());
        record.setAttempt(entity.getAttempt());
        record.setAttemptKind(entity.getAttemptKind());
        record.setApplyAttempt(entity.getApplyAttempt());
        record.setErrorCode(entity.getErrorCode());
        record.setErrorMessage(entity.getErrorMessage());
        return record;
    }

    protected boolean tableExists() {
        try {
            return jdbcTemplate.existsTable(querySpace, TABLE_NAME);
        } catch (NopException e) {
            throw e;
        } catch (Exception e) {
            // a metadata failure must not be swallowed into "table does not
            // exist": that would make every executed migration run again
            throw historyQueryFailed(e);
        }
    }

    /**
     * LEGACY / COMPATIBILITY entry. Rollback no longer deletes history rows: it
     * records a rollback attempt and leaves the row in {@code ROLLED_BACK} for
     * audit (design 04 §6.3). Kept only for callers outside the engine.
     */
    public void removeMigrationRecord(String version) {
        if (!tableExists()) {
            return;
        }

        String sql = "DELETE FROM " + tableName() + " WHERE " + col("version") + " = ?";

        jdbcTemplate.executeUpdate(
            SQL.begin()
                .querySpace(querySpace)
                .name("remove-migration-record")
                .sql(sql, version)
                .end()
        );
    }

    private NopException historyQueryFailed(Exception e) {
        return new NopException(ERR_DB_MIGRATION_HISTORY_QUERY_FAILED, e)
            .param(ARG_TABLE_NAME, TABLE_NAME)
            .param(ARG_QUERY_SPACE, querySpace);
    }
}
