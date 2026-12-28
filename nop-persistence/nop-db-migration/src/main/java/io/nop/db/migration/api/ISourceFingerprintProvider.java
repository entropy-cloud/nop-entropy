package io.nop.db.migration.api;

import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.model.DbChangeModel;

/**
 * A change handler whose effective content lives in an external source file.
 * The engine records the fingerprint into the ledger after a successful apply and
 * the validator compares it against the current file (v3 WI1/WI2/WI3).
 */
public interface ISourceFingerprintProvider {
    /** The resolved VFS path of the source file (for evidence and diagnostics). */
    String currentResourcePath(DbChangeModel change, MigrationContext context);

    /** Computes the current fingerprint; throws a typed error if the file is missing. */
    MigrationFileFingerprint currentFingerprint(DbChangeModel change, MigrationContext context);
}
