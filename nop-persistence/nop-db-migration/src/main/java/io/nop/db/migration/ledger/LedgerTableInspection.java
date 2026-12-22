package io.nop.db.migration.ledger;

import io.nop.orm.model.IColumnModel;
import io.nop.orm.model.OrmEntityModel;
import io.nop.orm.model.OrmIndexModel;

import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Result of comparing one ledger table with its ORM entity model. The expected
 * side is the {@link IEntityModel}; the actual side is the database metadata
 * obtained through {@code IJdbcTemplate} (table existence, column names/types
 * from {@code IDataSetMeta}, index existence).
 */
public class LedgerTableInspection {
    /** Legacy shape of the history table written by the pre-ORM hand-written DDL. */
    public static final String LEGACY_SHAPE_V1_A = "V1_A";
    /** Legacy shape of the history table created from the old 13-column ORM entity. */
    public static final String LEGACY_SHAPE_V1_B = "V1_B";
    /** A history table that looks like a v1 table but matches neither known shape. */
    public static final String LEGACY_SHAPE_V1_UNKNOWN = "V1_UNKNOWN";

    private final String tableName;
    private final LedgerTableState state;
    private final List<IColumnModel> missingColumns;
    private final List<OrmIndexModel> missingIndexes;
    private final List<String> extraColumns;
    private final List<String> typeMismatches;
    private final String legacyShape;

    public LedgerTableInspection(String tableName, LedgerTableState state,
                                 List<IColumnModel> missingColumns, List<OrmIndexModel> missingIndexes,
                                 List<String> extraColumns, List<String> typeMismatches,
                                 String legacyShape) {
        this.tableName = tableName;
        this.state = state;
        this.missingColumns = Collections.unmodifiableList(missingColumns);
        this.missingIndexes = Collections.unmodifiableList(missingIndexes);
        this.extraColumns = Collections.unmodifiableList(extraColumns);
        this.typeMismatches = Collections.unmodifiableList(typeMismatches);
        this.legacyShape = legacyShape;
    }

    public String getTableName() {
        return tableName;
    }

    public LedgerTableState getState() {
        return state;
    }

    public List<IColumnModel> getMissingColumns() {
        return missingColumns;
    }

    public List<OrmIndexModel> getMissingIndexes() {
        return missingIndexes;
    }

    public List<String> getExtraColumns() {
        return extraColumns;
    }

    public List<String> getTypeMismatches() {
        return typeMismatches;
    }

    /**
     * @return {@code V1_A}, {@code V1_B}, {@code V1_UNKNOWN} when the table looks
     * like a legacy ledger, or {@code null}.
     */
    public String getLegacyShape() {
        return legacyShape;
    }

    public boolean isAbsent() {
        return state == LedgerTableState.ABSENT;
    }

    public boolean isCompatible() {
        return state == LedgerTableState.COMPATIBLE;
    }

    public boolean isHealable() {
        return state == LedgerTableState.HEALABLE;
    }

    public boolean isMismatch() {
        return state == LedgerTableState.MISMATCH;
    }

    public String getExpectedSummary(OrmEntityModel entityModel) {
        StringBuilder sb = new StringBuilder();
        sb.append(entityModel.getTableName()).append(" columns=[")
            .append(entityModel.getColumns().stream().map(IColumnModel::getCode)
                .collect(Collectors.joining(",")))
            .append("] indexes=[")
            .append(entityModel.getIndexes().stream().map(OrmIndexModel::getName)
                .collect(Collectors.joining(",")))
            .append(']');
        return sb.toString();
    }

    public String getActualSummary() {
        StringBuilder sb = new StringBuilder();
        sb.append(tableName).append(" state=").append(state);
        if (legacyShape != null) {
            sb.append(" legacyShape=").append(legacyShape);
        }
        if (!extraColumns.isEmpty()) {
            sb.append(" extraColumns=").append(extraColumns);
        }
        if (!missingColumns.isEmpty()) {
            sb.append(" missingColumns=")
                .append(missingColumns.stream().map(IColumnModel::getCode).collect(Collectors.toList()));
        }
        if (!missingIndexes.isEmpty()) {
            sb.append(" missingIndexes=")
                .append(missingIndexes.stream().map(OrmIndexModel::getName).collect(Collectors.toList()));
        }
        if (!typeMismatches.isEmpty()) {
            sb.append(" typeMismatches=").append(typeMismatches);
        }
        return sb.toString();
    }
}
