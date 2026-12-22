package io.nop.db.migration.ledger;

import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.time.CoreMetrics;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dataset.IDataRow;
import io.nop.db.migration.entity.NopDbMigrationLedgerUpgrade;
import io.nop.orm.ddl.DdlSqlCreator;
import io.nop.orm.model.IColumnModel;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import static io.nop.db.migration.DbMigrationErrors.ARG_ACTUAL_ATTEMPT;
import static io.nop.db.migration.DbMigrationErrors.ARG_ACTUAL_STATE;
import static io.nop.db.migration.DbMigrationErrors.ARG_EXPECTED_ATTEMPT;
import static io.nop.db.migration.DbMigrationErrors.ARG_EXPECTED_STATE;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CONCURRENT_MODIFICATION;

/**
 * Persistence of the single-row upgrade marker (D6). The marker table is
 * bootstrapped independently of the ledger tables: it must be writable while
 * the v1 history table is still incompatible, because the {@code DETECTED}
 * stage is recorded before any ledger DDL runs.
 *
 * <p>All column names and the marker DDL come from the marker entity of the
 * ledger ORM model; there is no hand-written column list.</p>
 */
public class LedgerUpgradeMarkerStore {
    public static final String MARKER_ID = "upgrade";

    private final IJdbcTemplate jdbcTemplate;
    private final String querySpace;
    private final MigrationLedgerModel ledgerModel;

    public LedgerUpgradeMarkerStore(IJdbcTemplate jdbcTemplate, String querySpace,
                                    MigrationLedgerModel ledgerModel) {
        this.jdbcTemplate = jdbcTemplate;
        this.querySpace = querySpace;
        this.ledgerModel = ledgerModel;
    }

    public MigrationLedgerModel getLedgerModel() {
        return ledgerModel;
    }

    private IDialect dialect() {
        return jdbcTemplate.getDialectForQuerySpace(querySpace);
    }

    private String tableName() {
        return dialect().normalizeTableName(MigrationLedgerModel.MARKER_TABLE_NAME);
    }

    private String column(String prop) {
        IColumnModel column = MigrationLedgerModel.requireColumn(ledgerModel.getMarkerEntity(), prop);
        return dialect().normalizeColumnName(column.getCode());
    }

    private List<IColumnModel> columns() {
        return new ArrayList<>(ledgerModel.getMarkerEntity().getColumns());
    }

    public boolean tableExists() {
        return jdbcTemplate.existsTable(querySpace, MigrationLedgerModel.MARKER_TABLE_NAME);
    }

    /**
     * Creates the marker table when it is missing. Creation races are bounded:
     * a concurrent creator makes the second attempt fail, and the table is then
     * re-checked instead of retrying the DDL.
     */
    public void ensureTable(IDialect ddlDialect) {
        if (tableExists()) {
            return;
        }
        String sql = DdlSqlCreator.forDialect(ddlDialect)
                .createTable(ledgerModel.getMarkerEntity(), false);
        try {
            jdbcTemplate.executeUpdate(SQL.begin().querySpace(querySpace)
                    .name("create-ledger-upgrade-marker").sql(sql).end());
        } catch (Exception e) {
            if (!tableExists()) {
                throw e;
            }
        }
    }

    /**
     * Read-only load of the marker row; {@code null} when the table or the row
     * does not exist.
     */
    public NopDbMigrationLedgerUpgrade load() {
        if (!tableExists()) {
            return null;
        }
        List<IColumnModel> columns = columns();
        String sql = "SELECT " + selectList(columns) + " FROM " + tableName()
                + " WHERE " + column("id") + " = ?";
        final NopDbMigrationLedgerUpgrade[] result = new NopDbMigrationLedgerUpgrade[1];
        jdbcTemplate.executeQuery(
                SQL.begin().querySpace(querySpace).name("load-ledger-upgrade-marker")
                        .sql(sql, MARKER_ID).end(),
                dataSet -> {
                    for (IDataRow row : dataSet) {
                        NopDbMigrationLedgerUpgrade marker = ledgerModel.newMarkerEntity();
                        readInto(row, marker, columns);
                        result[0] = marker;
                        break;
                    }
                    return null;
                });
        return result[0];
    }

    /**
     * Inserts the initial {@code DETECTED} marker. A concurrent insert is not an
     * error: the existing marker is returned and the caller resumes from it.
     */
    public NopDbMigrationLedgerUpgrade insert(String sourceShape, String sourceTableName) {
        LocalDateTime now = now();
        NopDbMigrationLedgerUpgrade marker = ledgerModel.newMarkerEntity();
        marker.setId(MARKER_ID);
        marker.setStage(LedgerUpgradeStage.DETECTED.name());
        marker.setSourceTableName(sourceTableName);
        marker.setSourceShape(sourceShape);
        marker.setStartedOn(now);
        marker.setUpdatedOn(now);

        List<IColumnModel> columns = columns();
        String sql = "INSERT INTO " + tableName() + " (" + selectList(columns) + ") VALUES ("
                + columns.stream().map(column -> "?").collect(Collectors.joining(", ")) + ")";
        Object[] values = columns.stream()
                .map(column -> marker.orm_propValueByName(column.getName())).toArray();
        try {
            jdbcTemplate.executeUpdate(SQL.begin().querySpace(querySpace)
                    .name("insert-ledger-upgrade-marker").sql(sql, values).end());
            return marker;
        } catch (Exception conflict) {
            NopDbMigrationLedgerUpgrade existing = load();
            if (existing != null) {
                return existing;
            }
            throw conflict;
        }
    }

    /**
     * Conditional stage update: exactly one process can move a marker from the
     * expected stage to the next one. Zero rows is a typed conflict with the
     * actual stage, never a retry.
     */
    public void updateStage(LedgerUpgradeStage expected, LedgerUpgradeStage next,
                            Integer sourceRowCount, Integer mappedRowCount, String detail) {
        String sql = "UPDATE " + tableName() + " SET "
                + column("stage") + " = ?, "
                + column("updatedOn") + " = ?, "
                + column("sourceRowCount") + " = ?, "
                + column("mappedRowCount") + " = ?, "
                + column("detail") + " = ?"
                + " WHERE " + column("id") + " = ?"
                + " AND " + column("stage") + " = ?";

        List<Object> params = new ArrayList<>();
        params.add(next.name());
        params.add(now());
        params.add(sourceRowCount);
        params.add(mappedRowCount);
        params.add(detail);
        params.add(MARKER_ID);
        params.add(expected.name());

        long updated = jdbcTemplate.executeUpdate(SQL.begin().querySpace(querySpace)
                .name("update-ledger-upgrade-marker").sql(sql, params.toArray()).end());
        if (updated == 1) {
            return;
        }
        NopDbMigrationLedgerUpgrade actual = load();
        throw new NopException(ERR_DB_MIGRATION_CONCURRENT_MODIFICATION)
                .param(ARG_VERSION, MARKER_ID)
                .param(ARG_EXPECTED_STATE, expected.name())
                .param(ARG_EXPECTED_ATTEMPT, null)
                .param(ARG_ACTUAL_STATE, actual == null ? null : actual.getStage())
                .param(ARG_ACTUAL_ATTEMPT, null);
    }

    /**
     * Removes the marker row (explicit cleanup after {@code DONE} only).
     */
    public void delete() {
        if (!tableExists()) {
            return;
        }
        String sql = "DELETE FROM " + tableName() + " WHERE " + column("id") + " = ?";
        jdbcTemplate.executeUpdate(SQL.begin().querySpace(querySpace)
                .name("delete-ledger-upgrade-marker").sql(sql, MARKER_ID).end());
    }

    private String selectList(List<IColumnModel> columns) {
        return columns.stream().map(column -> dialect().normalizeColumnName(column.getCode()))
                .collect(Collectors.joining(", "));
    }

    private static void readInto(IDataRow row, NopDbMigrationLedgerUpgrade entity, List<IColumnModel> columns) {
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

    private static LocalDateTime now() {
        return CoreMetrics.currentDateTime();
    }
}
