package io.nop.db.migration;

/**
 * How a migration file is interpreted (design 02 §10).
 *
 * <p>STRICT is the default: v2 elements only; legacy v1 forms are rejected with a
 * typed error. LEGACY is enabled explicitly per location and accepts the v1 forms
 * listed in the design's compatibility table, recording a warning for each.
 */
public enum MigrationParseMode {
    STRICT,
    LEGACY
}
