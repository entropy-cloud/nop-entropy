package io.nop.db.migration.ledger;

/**
 * Checksum algorithm version tokens stored next to the checksum value (D8).
 *
 * <p>{@link #LEGACY_UNKNOWN} marks rows whose checksum was produced by the old
 * MD5 algorithm (or is missing). Its input depends on the pre-v2 migration
 * model serialization and can not be reproduced, so such rows are never
 * compared automatically: they are warned about and skipped.</p>
 */
public interface LedgerChecksumVersions {
    String LEGACY_UNKNOWN = "LEGACY_UNKNOWN";

    /**
     * The only algorithm registered for automatic use in WI2: SHA-256 over a
     * domain-separated prefix and the canonical projection (D8).
     */
    String V2 = "V2";
}
