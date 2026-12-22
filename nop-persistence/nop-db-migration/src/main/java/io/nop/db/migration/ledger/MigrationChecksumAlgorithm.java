package io.nop.db.migration.ledger;

import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;

/**
 * One versioned semantic checksum algorithm (design 02 §6, D8).
 *
 * <p>An algorithm is identified by a stable version token that is stored next to
 * the checksum value in the ledger ({@code checksum_version}). Validation always
 * recomputes with the stored version, never with the latest one, so an algorithm
 * upgrade does not force a whole-database repair.</p>
 */
public interface MigrationChecksumAlgorithm {

    /**
     * Stable version token, e.g. {@code V2}. It is persisted and later used for
     * lookup; renaming it silently invalidates every stored checksum.
     */
    String getVersion();

    /**
     * Migration-level semantic checksum over the canonical projection.
     */
    String checksum(DbMigrationModel migration);

    /**
     * Change-level semantic checksum over the single-change projection. It is
     * keyed by the change identity so that the same change content in another
     * change slot produces a different value.
     */
    String changeChecksum(DbChangeModel change);
}
