package io.nop.db.migration.ledger;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.util.StringHelper;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.DaoErrors;
import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dao.jdbc.datasource.ReadWriteHint;
import io.nop.dataset.IDataFieldMeta;
import io.nop.dataset.IDataRow;
import io.nop.dataset.IDataSetMeta;
import io.nop.db.migration.core.IMigrationLock;
import io.nop.db.migration.core.IMigrationLockFactory;
import io.nop.db.migration.core.MigrationLockFactory;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.entity.NopDbMigrationLedgerUpgrade;
import io.nop.orm.ddl.DdlSqlCreator;
import io.nop.orm.model.OrmEntityModel;
import io.nop.orm.model.OrmIndexModel;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static io.nop.db.migration.DbMigrationErrors.ARG_ACTUAL;
import static io.nop.db.migration.DbMigrationErrors.ARG_BACKUP_TABLE_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_CAPABILITY;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_DIALECT_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_EXPECTED;
import static io.nop.db.migration.DbMigrationErrors.ARG_INDEX_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_MAPPED_ROW_COUNT;
import static io.nop.db.migration.DbMigrationErrors.ARG_ROW_INDEX;
import static io.nop.db.migration.DbMigrationErrors.ARG_SOURCE_ROW_COUNT;
import static io.nop.db.migration.DbMigrationErrors.ARG_STAGE;
import static io.nop.db.migration.DbMigrationErrors.ARG_TABLE_NAME;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CONCURRENT_MODIFICATION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_DIALECT_UNSUPPORTED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LEDGER_BACKUP_INDEX_CONFLICT;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LEDGER_SCHEMA_MISMATCH;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LEDGER_UPGRADE_IMPORT_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LEDGER_UPGRADE_INCOMPLETE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_FAILED;

/**
 * Staged, re-entrant upgrade of a v1 migration ledger into the v2 ledger (D6,
 * D7, D12; design 04 §7.7).
 *
 * <p>Protocol: {@code DETECTED -> RENAMED -> CREATED -> IMPORTED -> VERIFIED -> DONE}.
 * The source history table is renamed to {@code <table>_v1}, the v2 ledger is
 * created, every v1 row is imported idempotently (the target key must not exist
 * before the insert), the source and mapped row counts are compared, and only
 * then the marker reaches {@code DONE}. The {@code *_v1} backup is deleted only
 * by an explicit cleanup after {@code DONE}.</p>
 *
 * <p>The marker is bootstrapped independently: it is created and written before
 * any ledger DDL, so a v1 ledger that the normal bootstrap rejects can still be
 * upgraded. Every stage action re-checks the physical facts, so a crash at any
 * point is resumed from the marker without duplicating rows.</p>
 */
public class MigrationLedgerUpgrade {
    private static final String SOURCE_SHAPE_V1_A = LedgerTableInspection.LEGACY_SHAPE_V1_A;
    private static final String SOURCE_SHAPE_V1_B = LedgerTableInspection.LEGACY_SHAPE_V1_B;

    private static final String BACKUP_SUFFIX = "_v1";

    private final IJdbcTemplate jdbcTemplate;
    private final String querySpace;
    private final MigrationLedgerModel ledgerModel;
    private final LedgerUpgradeMarkerStore markerStore;
    private final MigrationLedgerStore ledgerStore;
    private final IMigrationLockFactory lockFactory;

    public MigrationLedgerUpgrade(IJdbcTemplate jdbcTemplate, String querySpace) {
        this(jdbcTemplate, querySpace, MigrationLedgerModel.load());
    }

    public MigrationLedgerUpgrade(IJdbcTemplate jdbcTemplate, String querySpace,
                                  MigrationLedgerModel ledgerModel) {
        this(jdbcTemplate, querySpace, ledgerModel, MigrationLockFactory.forGuardTable(jdbcTemplate));
    }

    /**
     * @param lockFactory the shared command-lock factory; the upgrade never reads a global
     *                    singleton or selects a carrier itself (D8/D17)
     */
    public MigrationLedgerUpgrade(IJdbcTemplate jdbcTemplate, String querySpace,
                                  MigrationLedgerModel ledgerModel, IMigrationLockFactory lockFactory) {
        if (lockFactory == null) {
            throw new NopException(ERR_DB_MIGRATION_LOCK_FAILED)
                    .param(ARG_DETAIL, "the upgrade command requires an explicit migration lock factory");
        }
        this.jdbcTemplate = jdbcTemplate;
        this.querySpace = querySpace != null ? querySpace : "default";
        this.ledgerModel = ledgerModel;
        this.markerStore = new LedgerUpgradeMarkerStore(jdbcTemplate, this.querySpace, ledgerModel);
        this.ledgerStore = new MigrationLedgerStore(jdbcTemplate, this.querySpace, ledgerModel);
        this.lockFactory = lockFactory;
    }

    public MigrationLedgerModel getLedgerModel() {
        return ledgerModel;
    }

    public LedgerUpgradeMarkerStore getMarkerStore() {
        return markerStore;
    }

    /**
     * Rejection gate used by {@code migrate} / {@code rollback}: an upgrade marker
     * in any stage other than {@code DONE} blocks every command that writes the
     * ledger. Only {@code upgrade-ledger} may continue.
     */
    public static void checkNoIncompleteUpgrade(IJdbcTemplate jdbcTemplate, String querySpace) {
        checkNoIncompleteUpgrade(jdbcTemplate, querySpace, MigrationLedgerModel.load());
    }

    public static void checkNoIncompleteUpgrade(IJdbcTemplate jdbcTemplate, String querySpace,
                                                MigrationLedgerModel model) {
        if (!jdbcTemplate.existsTable(querySpace, MigrationLedgerModel.MARKER_TABLE_NAME)) {
            return;
        }
        LedgerUpgradeMarkerStore store = new LedgerUpgradeMarkerStore(jdbcTemplate, querySpace, model);
        NopDbMigrationLedgerUpgrade marker = store.load();
        if (marker == null) {
            return;
        }
        LedgerUpgradeStage stage = LedgerUpgradeStage.parse(marker.getStage());
        if (!stage.isDone()) {
            throw incomplete(stage.name());
        }
    }

    private static NopException incomplete(String stage) {
        return new NopException(ERR_DB_MIGRATION_LEDGER_UPGRADE_INCOMPLETE)
                .param(ARG_STAGE, stage);
    }

    // ------------------------------------------------------------------
    // entry
    // ------------------------------------------------------------------

    public LedgerUpgradeResult upgrade(IDialect dialect, LedgerUpgradeOptions options) {
        IMigrationLock lock = lockFactory.newCommandLock();
        return ReadWriteHint.runWithPrimary(() -> {
            return lock.withLock(querySpace, () -> doUpgrade(dialect, withCommandBoundaryCheck(options)));
        });
    }

    /**
     * Wires the stage-boundary check of the command lock when the caller did not provide
     * one: the check is passed as a plain {@link Runnable}, so the core package's
     * package-private lock session stays private. A caller-supplied check (tests,
     * embedders) is kept as is.
     */
    private LedgerUpgradeOptions withCommandBoundaryCheck(LedgerUpgradeOptions options) {
        LedgerUpgradeOptions opts = options == null ? LedgerUpgradeOptions.defaults() : options;
        if (opts.getBoundaryCheck() != LedgerUpgradeOptions.NOOP_BOUNDARY_CHECK) {
            return opts;
        }
        if (lockFactory instanceof MigrationLockFactory) {
            return opts.withBoundaryCheck(((MigrationLockFactory) lockFactory).boundaryCheck());
        }
        return opts;
    }

    private LedgerUpgradeResult doUpgrade(IDialect dialect, LedgerUpgradeOptions options) {
        LedgerUpgradeOptions opts = options == null ? LedgerUpgradeOptions.defaults() : options;
        if (opts.isCleanup()) {
            return cleanup(dialect, opts);
        }

        LedgerUpgradeResult result = new LedgerUpgradeResult();
        result.setDryRun(opts.isDryRun());

        NopDbMigrationLedgerUpgrade marker = markerStore.load();
        if (marker == null) {
            String shape = detectSourceShape();
            if (shape == null) {
                result.setAlreadyV2(true);
                result.setStage(LedgerUpgradeStage.DONE.name());
                return result;
            }
            result.setSourceShape(shape);
            result.setSourceTableName(MigrationLedgerModel.HISTORY_TABLE_NAME);

            if (opts.isDryRun()) {
                // capability check happens before any marker write (risk: a stuck marker)
                checkRenameCapability(dialect);
                ImportCounts counts = countSourceAndMapped();
                fillCounts(result, LedgerUpgradeStage.DETECTED, counts);
                return result;
            }

            markerStore.ensureTable(dialect);
            marker = markerStore.insert(shape, MigrationLedgerModel.HISTORY_TABLE_NAME);
        } else {
            result.setSourceShape(marker.getSourceShape());
            result.setSourceTableName(marker.getSourceTableName());
            LedgerUpgradeStage stage = LedgerUpgradeStage.parse(marker.getStage());

            if (opts.isDryRun()) {
                if (stage == LedgerUpgradeStage.DETECTED) {
                    checkRenameCapability(dialect);
                }
                ImportCounts counts = stage.ordinal() >= LedgerUpgradeStage.IMPORTED.ordinal()
                        ? countsFromMarker(marker) : countSourceAndMapped();
                fillCounts(result, stage, counts);
                return result;
            }
        }

        runStages(dialect, marker, result, opts.getBoundaryCheck());

        NopDbMigrationLedgerUpgrade done = markerStore.load();
        if (done != null) {
            result.setStage(done.getStage());
            result.setSourceShape(done.getSourceShape());
            result.setSourceTableName(done.getSourceTableName());
            result.setSourceRowCount(done.getSourceRowCount() == null ? 0 : done.getSourceRowCount());
            result.setMappedRowCount(done.getMappedRowCount() == null ? 0 : done.getMappedRowCount());
        }
        return result;
    }

    private static ImportCounts countsFromMarker(NopDbMigrationLedgerUpgrade marker) {
        ImportCounts counts = new ImportCounts();
        counts.source = marker.getSourceRowCount() == null ? 0 : marker.getSourceRowCount();
        counts.mapped = marker.getMappedRowCount() == null ? 0 : marker.getMappedRowCount();
        return counts;
    }

    private static void fillCounts(LedgerUpgradeResult result, LedgerUpgradeStage stage,
                                   ImportCounts counts) {
        result.setStage(stage.name());
        result.setSourceRowCount(counts.source);
        result.setMappedRowCount(counts.mapped);
    }

    // ------------------------------------------------------------------
    // shapes
    // ------------------------------------------------------------------

    /**
     * Classifies the live history table.
     *
     * @return {@code V1_A} / {@code V1_B} when an upgrade is needed, {@code null}
     * when the ledger is already v2 (or absent)
     * @throws NopException for an unrecognized legacy shape or an orphan backup
     */
    private String detectSourceShape() {
        MigrationLedgerBootstrap bootstrap = new MigrationLedgerBootstrap(jdbcTemplate, querySpace, ledgerModel);
        LedgerTableInspection inspection = bootstrap.inspect(ledgerModel.getHistoryEntity());

        if (inspection.isAbsent()) {
            String backup = backupTableName(MigrationLedgerModel.HISTORY_TABLE_NAME);
            if (existsTable(backup)) {
                throw new NopException(ERR_DB_MIGRATION_LEDGER_SCHEMA_MISMATCH)
                        .param(ARG_TABLE_NAME, MigrationLedgerModel.HISTORY_TABLE_NAME)
                        .param(ARG_EXPECTED, "the v2 history table or a v1 history table to upgrade")
                        .param(ARG_ACTUAL, "history table is absent but the backup table " + backup
                                + " exists and no upgrade marker records why; refusing to guess");
            }
            return null;
        }
        if (inspection.isCompatible() || inspection.isHealable()) {
            return null;
        }

        String legacyShape = inspection.getLegacyShape();
        if (SOURCE_SHAPE_V1_A.equals(legacyShape) || SOURCE_SHAPE_V1_B.equals(legacyShape)) {
            return legacyShape;
        }
        throw schemaMismatch(inspection);
    }

    private NopException schemaMismatch(LedgerTableInspection inspection) {
        OrmEntityModel entity = ledgerModel.getHistoryEntity();
        return new NopException(ERR_DB_MIGRATION_LEDGER_SCHEMA_MISMATCH)
                .param(ARG_TABLE_NAME, inspection.getTableName())
                .param(ARG_EXPECTED, inspection.getExpectedSummary(entity))
                .param(ARG_ACTUAL, inspection.getActualSummary());
    }

    // ------------------------------------------------------------------
    // stages
    // ------------------------------------------------------------------

    private void runStages(IDialect dialect, NopDbMigrationLedgerUpgrade marker,
                           LedgerUpgradeResult result, Runnable boundaryCheck) {
        LedgerUpgradeStage stage = LedgerUpgradeStage.parse(marker.getStage());
        while (!stage.isDone()) {
            // D6: a lease lost between two stages aborts here, before the next stage writes
            // anything (marker, DDL or imported rows)
            boundaryCheck.run();
            switch (stage) {
                case DETECTED: {
                    renameSource(dialect, marker);
                    markerStore.updateStage(LedgerUpgradeStage.DETECTED, LedgerUpgradeStage.RENAMED,
                            marker.getSourceRowCount(), marker.getMappedRowCount(), marker.getDetail());
                    stage = LedgerUpgradeStage.RENAMED;
                    break;
                }
                case RENAMED: {
                    createLedger(dialect, marker);
                    markerStore.updateStage(LedgerUpgradeStage.RENAMED, LedgerUpgradeStage.CREATED,
                            marker.getSourceRowCount(), marker.getMappedRowCount(), marker.getDetail());
                    stage = LedgerUpgradeStage.CREATED;
                    break;
                }
                case CREATED: {
                    ImportCounts counts = importRows(marker, result);
                    markerStore.updateStage(LedgerUpgradeStage.CREATED, LedgerUpgradeStage.IMPORTED,
                            counts.source, counts.mapped, counts.failureDetail);
                    stage = LedgerUpgradeStage.IMPORTED;
                    break;
                }
                case IMPORTED: {
                    // re-run the idempotent import: a rerun after a fixed source row
                    // must be able to complete, and a rerun of an already imported
                    // ledger inserts 0 rows and still verifies.
                    ImportCounts counts = importRows(marker, result);
                    if (!counts.isComplete()) {
                        // keep the marker at IMPORTED (never DONE) with the latest counts
                        markerStore.updateStage(LedgerUpgradeStage.IMPORTED, LedgerUpgradeStage.IMPORTED,
                                counts.source, counts.mapped, counts.failureDetail);
                        throw importFailed(counts);
                    }
                    markerStore.updateStage(LedgerUpgradeStage.IMPORTED, LedgerUpgradeStage.VERIFIED,
                            counts.source, counts.mapped, null);
                    stage = LedgerUpgradeStage.VERIFIED;
                    break;
                }
                case VERIFIED: {
                    NopDbMigrationLedgerUpgrade current = markerStore.load();
                    markerStore.updateStage(LedgerUpgradeStage.VERIFIED, LedgerUpgradeStage.DONE,
                            current == null ? null : current.getSourceRowCount(),
                            current == null ? null : current.getMappedRowCount(),
                            current == null ? null : current.getDetail());
                    stage = LedgerUpgradeStage.DONE;
                    break;
                }
                default:
                    throw new IllegalStateException("unreachable upgrade stage: " + stage);
            }
        }
    }

    private void renameSource(IDialect dialect, NopDbMigrationLedgerUpgrade marker) {
        String source = marker.getSourceTableName();
        String backup = backupTableName(source);
        boolean sourceExists = existsTable(source);
        boolean backupExists = existsTable(backup);

        if (backupExists && !sourceExists) {
            return;
        }
        if (sourceExists && backupExists) {
            throw new NopException(ERR_DB_MIGRATION_LEDGER_SCHEMA_MISMATCH)
                    .param(ARG_TABLE_NAME, source)
                    .param(ARG_EXPECTED, "exactly one of " + source + " / " + backup + " exists")
                    .param(ARG_ACTUAL, "both tables exist; refusing to rename over an existing backup");
        }
        if (!sourceExists) {
            throw new NopException(ERR_DB_MIGRATION_LEDGER_SCHEMA_MISMATCH)
                    .param(ARG_TABLE_NAME, source)
                    .param(ARG_EXPECTED, "the v1 history table " + source + " (or the backup " + backup + ")")
                    .param(ARG_ACTUAL, "neither table exists");
        }

        String sql = renderRename(dialect, source, backup);
        try {
            jdbcTemplate.executeUpdate(SQL.begin().querySpace(querySpace)
                    .name("upgrade-rename-ledger-source").append(sql).end());
        } catch (Exception e) {
            // bounded conflict handling: the rename is atomic, so re-checking the
            // physical facts disambiguates "someone else renamed it" from a real error
            if (existsTable(backup) && !existsTable(source)) {
                return;
            }
            throw e;
        }
    }

    private void createLedger(IDialect dialect, NopDbMigrationLedgerUpgrade marker) {
        requireNoBackupIndexConflict(backupTableName(marker.getSourceTableName()));
        new MigrationLedgerBootstrap(jdbcTemplate, querySpace, ledgerModel).bootstrap(dialect);
    }

    /**
     * Index names are schema-global on H2/PostgreSQL. The v1 backup table keeps
     * the old table's indexes after the rename; the v2 index names are
     * table-qualified so they do not collide with the v1 names. If a future
     * index still collides, this fails typed: the upgrade never drops an object
     * of the backup (D4: the upgrade only adds).
     */
    private void requireNoBackupIndexConflict(String backup) {
        if (!existsTable(backup)) {
            return;
        }
        OrmEntityModel history = ledgerModel.getHistoryEntity();
        for (OrmIndexModel index : history.getIndexes()) {
            if (jdbcTemplate.existsIndex(querySpace, null, backup, index.getName())) {
                throw new NopException(ERR_DB_MIGRATION_LEDGER_BACKUP_INDEX_CONFLICT)
                        .param(ARG_INDEX_NAME, index.getName())
                        .param(ARG_TABLE_NAME, MigrationLedgerModel.HISTORY_TABLE_NAME)
                        .param(ARG_BACKUP_TABLE_NAME, backup);
            }
        }
    }

    // ------------------------------------------------------------------
    // import (D12 mapping)
    // ------------------------------------------------------------------

    private ImportCounts importRows(NopDbMigrationLedgerUpgrade marker, LedgerUpgradeResult result) {
        String backup = backupTableName(marker.getSourceTableName());
        List<Map<String, Object>> rows = readSourceRows(backup);

        ImportCounts counts = new ImportCounts();
        counts.source = rows.size();

        Set<String> seenVersions = new HashSet<>();
        int index = 0;
        for (Map<String, Object> row : rows) {
            index++;
            String version = stringValue(row.get("VERSION"));
            if (version == null) {
                counts.recordFailure(index, "the source row has a null version");
                continue;
            }
            if (!seenVersions.add(version)) {
                counts.recordFailure(index, "duplicate source version " + version);
                continue;
            }

            NopDbMigrationHistory existing = ledgerStore.loadHistory(version);
            if (existing != null) {
                counts.mapped++;
                continue;
            }

            NopDbMigrationHistory target = mapRow(row, version);
            try {
                ledgerStore.insertHistoryIfAbsent(target);
                counts.mapped++;
                result.addInsertedRowCount(1);
            } catch (NopException e) {
                if (ERR_DB_MIGRATION_CONCURRENT_MODIFICATION.getErrorCode().equals(e.getErrorCode())) {
                    // another writer created the same version key: the row is mapped
                    counts.mapped++;
                } else {
                    counts.recordFailure(index, "insert of version " + version + " failed: " + e);
                }
            } catch (Exception e) {
                counts.recordFailure(index, "insert of version " + version + " failed: " + e);
            }
        }
        return counts;
    }

    /**
     * D12 column mapping of one v1 history row into the v2 history shape.
     */
    private NopDbMigrationHistory mapRow(Map<String, Object> row, String version) {
        NopDbMigrationHistory target = ledgerModel.newHistoryEntity();
        target.setVersion(version);
        target.setDescription(stringValue(row.get("DESCRIPTION")));
        target.setType(resolveType(stringValue(row.get("TYPE")), version));
        // the old MD5 input can not be reproduced after the v2 model convergence:
        // keep the original value for audit only, never compare it (D8/D12)
        target.setChecksum(stringValue(row.get("CHECKSUM")));
        target.setChecksumVersion(LedgerChecksumVersions.LEGACY_UNKNOWN);
        target.setInstalledOn(timestampValue(row.get("INSTALLED_ON")));
        target.setExecutionTime(longValue(row.get("EXECUTION_TIME")));
        target.setInstalledBy(stringValue(row.get("INSTALLED_BY")));
        target.setContext(stringValue(row.get("CONTEXT")));
        target.setLabels(stringValue(row.get("LABELS")));
        target.setErrorMessage(stringValue(row.get("ERROR_MESSAGE")));
        target.setCreateTime(timestampValue(row.get("CREATE_TIME")));
        target.setState(mapState(row.get("SUCCESS")));
        target.setAttempt(1);
        target.setAttemptKind(LedgerRunKind.APPLY.name());
        target.setApplyAttempt(1);
        return target;
    }

    private static String resolveType(String type, String version) {
        if (type != null && !type.isEmpty()) {
            return type;
        }
        return version != null && version.startsWith("R__") ? "REPEATABLE" : "VERSIONED";
    }

    private static String mapState(Object success) {
        Boolean value = booleanValue(success);
        if (value == null) {
            // an unknown outcome is neither a success nor a failure
            return LedgerStates.DIRTY;
        }
        return value ? LedgerStates.SUCCEEDED : LedgerStates.FAILED;
    }

    private List<Map<String, Object>> readSourceRows(String tableName) {
        if (!existsTable(tableName)) {
            throw new NopException(ERR_DB_MIGRATION_LEDGER_SCHEMA_MISMATCH)
                    .param(ARG_TABLE_NAME, tableName)
                    .param(ARG_EXPECTED, "the renamed v1 ledger table")
                    .param(ARG_ACTUAL, "table does not exist");
        }
        IDialect dialect = jdbcTemplate.getDialectForQuerySpace(querySpace);
        IDataSetMeta meta = jdbcTemplate.getTableMeta(querySpace, tableName);
        List<IDataFieldMeta> fields = new ArrayList<>(meta.getFieldMetas());

        String columns = fields.stream()
                .map(field -> dialect.normalizeColumnName(field.getFieldName()))
                .collect(Collectors.joining(", "));
        String sql = "SELECT " + columns + " FROM " + dialect.normalizeTableName(tableName);

        List<Map<String, Object>> rows = new ArrayList<>();
        jdbcTemplate.executeQuery(
                SQL.begin().querySpace(querySpace).name("upgrade-read-source-ledger").sql(sql).end(),
                dataSet -> {
                    for (IDataRow dataRow : dataSet) {
                        Map<String, Object> values = new LinkedHashMap<>();
                        for (int i = 0; i < fields.size(); i++) {
                            IDataFieldMeta field = fields.get(i);
                            values.put(field.getFieldName().toUpperCase(Locale.ROOT),
                                    readColumn(dataRow, i, field));
                        }
                        rows.add(values);
                    }
                    return null;
                });
        return rows;
    }

    private static Object readColumn(IDataRow row, int index, IDataFieldMeta field) {
        switch (field.getStdDataType()) {
            case INT:
                return row.getInt(index);
            case LONG:
                return row.getLong(index);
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

    private static String stringValue(Object value) {
        return value == null ? null : value.toString();
    }

    private static Long longValue(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        if (value instanceof Date) {
            return ((Date) value).getTime();
        }
        return Long.valueOf(value.toString());
    }

    private static Boolean booleanValue(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Boolean) {
            return (Boolean) value;
        }
        if (value instanceof Number) {
            return ((Number) value).intValue() != 0;
        }
        return Boolean.valueOf(value.toString());
    }

    private static Timestamp timestampValue(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Timestamp) {
            return (Timestamp) value;
        }
        if (value instanceof Date) {
            return new Timestamp(((Date) value).getTime());
        }
        if (value instanceof LocalDateTime) {
            return Timestamp.valueOf((LocalDateTime) value);
        }
        return Timestamp.valueOf(value.toString());
    }

    // ------------------------------------------------------------------
    // counts, dry-run
    // ------------------------------------------------------------------

    /**
     * Read-only count of the source rows and of the rows that already exist in the
     * v2 ledger. It never writes and tolerates a half-upgraded physical state.
     */
    private ImportCounts countSourceAndMapped() {
        ImportCounts counts = new ImportCounts();
        String source = sourceTableForCounting();
        if (source == null) {
            return counts;
        }
        List<Map<String, Object>> rows = readSourceRows(source);
        counts.source = rows.size();
        if (!isTargetLedgerReadable()) {
            return counts;
        }
        Set<String> seen = new HashSet<>();
        for (Map<String, Object> row : rows) {
            String version = stringValue(row.get("VERSION"));
            if (version == null || !seen.add(version)) {
                continue;
            }
            if (ledgerStore.loadHistory(version) != null) {
                counts.mapped++;
            }
        }
        return counts;
    }

    /**
     * Whether the v2 history table can be selected: a v1 table (mismatch) or a
     * table missing declared columns must not be queried with v2 column names.
     * Index-only differences do not affect a select.
     */
    private boolean isTargetLedgerReadable() {
        MigrationLedgerBootstrap bootstrap = new MigrationLedgerBootstrap(jdbcTemplate, querySpace, ledgerModel);
        LedgerTableInspection inspection = bootstrap.inspect(ledgerModel.getHistoryEntity());
        return !inspection.isAbsent() && !inspection.isMismatch() && inspection.getMissingColumns().isEmpty();
    }

    private String sourceTableForCounting() {
        String history = MigrationLedgerModel.HISTORY_TABLE_NAME;
        String backup = backupTableName(history);
        if (existsTable(backup)) {
            return backup;
        }
        if (existsTable(history)) {
            return history;
        }
        return null;
    }

    // ------------------------------------------------------------------
    // cleanup
    // ------------------------------------------------------------------

    private LedgerUpgradeResult cleanup(IDialect dialect, LedgerUpgradeOptions options) {
        LedgerUpgradeResult result = new LedgerUpgradeResult();
        result.setDryRun(options.isDryRun());

        NopDbMigrationLedgerUpgrade marker = markerStore.load();
        if (marker == null) {
            String backup = backupTableName(MigrationLedgerModel.HISTORY_TABLE_NAME);
            if (existsTable(backup)) {
                throw new NopException(ERR_DB_MIGRATION_LEDGER_UPGRADE_INCOMPLETE)
                        .param(ARG_STAGE, "none (no upgrade marker; backup table " + backup
                                + " exists and is not dropped without a marker)");
            }
            result.setStage(LedgerUpgradeStage.DONE.name());
            return result;
        }

        LedgerUpgradeStage stage = LedgerUpgradeStage.parse(marker.getStage());
        if (!stage.isDone()) {
            throw incomplete(stage.name());
        }
        result.setStage(stage.name());
        result.setSourceShape(marker.getSourceShape());
        result.setSourceTableName(marker.getSourceTableName());

        if (options.isDryRun()) {
            return result;
        }

        String backup = backupTableName(marker.getSourceTableName());
        if (existsTable(backup)) {
            String sql = dialect.getDropTableSql(backup, true);
            jdbcTemplate.executeUpdate(SQL.begin().querySpace(querySpace)
                    .name("cleanup-ledger-backup").append(sql).end());
        }
        markerStore.delete();
        result.setCleanedUp(true);
        return result;
    }

    // ------------------------------------------------------------------
    // rename capability
    // ------------------------------------------------------------------

    private void checkRenameCapability(IDialect dialect) {
        renderRename(dialect, MigrationLedgerModel.HISTORY_TABLE_NAME,
                backupTableName(MigrationLedgerModel.HISTORY_TABLE_NAME));
    }

    protected String renderRename(IDialect dialect, String tableName, String newTableName) {
        try {
            String sql = DdlSqlCreator.forDialect(dialect).renameTable(tableName, newTableName);
            if (StringHelper.isBlank(sql)) {
                throw dialectUnsupported(dialect, "renameTable", null);
            }
            return sql;
        } catch (NopException e) {
            if (DaoErrors.ERR_SQL_FEATURE_NOT_SUPPORTED.getErrorCode().equals(e.getErrorCode())) {
                throw dialectUnsupported(dialect, "renameTable", e);
            }
            throw e;
        }
    }

    private static NopException dialectUnsupported(IDialect dialect, String capability, Exception cause) {
        NopException error = cause == null
                ? new NopException(ERR_DB_MIGRATION_DIALECT_UNSUPPORTED)
                : new NopException(ERR_DB_MIGRATION_DIALECT_UNSUPPORTED, cause);
        return error.param(ARG_DIALECT_NAME, dialect.getName())
                .param(ARG_CAPABILITY, capability);
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private boolean existsTable(String tableName) {
        return jdbcTemplate.existsTable(querySpace, tableName);
    }

    static String backupTableName(String sourceTableName) {
        return sourceTableName + BACKUP_SUFFIX;
    }

    private static NopException importFailed(ImportCounts counts) {
        return new NopException(ERR_DB_MIGRATION_LEDGER_UPGRADE_IMPORT_FAILED)
                .param(ARG_SOURCE_ROW_COUNT, counts.source)
                .param(ARG_MAPPED_ROW_COUNT, counts.mapped)
                .param(ARG_ROW_INDEX, counts.failureIndex)
                .param(ARG_DETAIL, counts.failureDetail);
    }

    /**
     * Counts of one import pass. {@code mapped} is the D6 {@code VERIFIED}
     * definition: source rows that exist in the target ledger (pre-existing or
     * inserted by this pass), not the number inserted.
     */
    private static final class ImportCounts {
        int source;
        int mapped;
        int failureIndex;
        String failureDetail;

        void recordFailure(int index, String detail) {
            if (failureDetail == null) {
                failureIndex = index;
                failureDetail = detail;
            }
        }

        boolean isComplete() {
            return failureDetail == null && mapped == source;
        }
    }
}
