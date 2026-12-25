package io.nop.db.migration.api;

import java.util.Collections;
import java.util.Set;

/**
 * Canonical aspect names accepted by {@link SchemaDiffOptions#getAspects()}. An empty
 * options aspect set means "compare all aspects"; any name outside
 * {@link #KNOWN_ASPECTS} is a typed input failure, never silently ignored.
 *
 * <p>The recoverable-aspect subset ({@code tables}, {@code columns},
 * {@code columnTypes}, {@code nullability}, {@code indexes}) is what the drift check
 * (plan 2681 D7) compares against a database projection recovered from
 * {@code information_schema}. Non-recoverable aspects — {@code defaults} (column
 * default values), {@code uniqueKeys} columns' constraint names, comments,
 * PK membership flags — are never part of the drift comparison and are listed here
 * only so the filter vocabulary is complete.</p>
 */
public final class SchemaDiffAspects {
    /**
     * Table-level existence: createTable / dropTable detection (and, with it, the
     * table-rename evidence check).
     */
    public static final String TABLES = "tables";
    /**
     * Column-level existence within a surviving table: addColumn / dropColumn /
     * renameColumn and the alterColumn trigger itself.
     */
    public static final String COLUMNS = "columns";
    /**
     * Column stdSqlType / precision / scale differences (the type part of
     * alterColumn).
     */
    public static final String COLUMN_TYPES = "columnTypes";
    /**
     * Column mandatory/nullable differences (the nullability part of alterColumn).
     */
    public static final String NULLABILITY = "nullability";
    /**
     * Column default-value differences (the default part of alterColumn).
     */
    public static final String DEFAULTS = "defaults";
    /**
     * Index sets: createIndex / dropIndex (an in-place index change is projected as
     * drop + create).
     */
    public static final String INDEXES = "indexes";
    /**
     * Unique-key sets. Unique keys on a surviving table have no migration-model
     * change element, so differences surface through the unsupported-change policy
     * (plan 2681 D3), never as silent skips. Inline unique keys of a newly created
     * table are embedded in the createTable change itself.
     */
    public static final String UNIQUE_KEYS = "uniqueKeys";

    /**
     * All aspect names this provider understands.
     */
    public static final Set<String> KNOWN_ASPECTS = Collections.unmodifiableSet(Set.of(
        TABLES, COLUMNS, COLUMN_TYPES, NULLABILITY, DEFAULTS, INDEXES, UNIQUE_KEYS));

    private SchemaDiffAspects() {
    }
}
