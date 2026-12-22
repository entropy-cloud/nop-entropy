package io.nop.db.migration.ledger;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.util.StringHelper;
import io.nop.db.migration.core.MigrationCanonicalizer;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CHANGE_ID_REQUIRED;

/**
 * V2: SHA-256 over a domain-separated prefix plus the canonical projection of
 * the migration model (design 02 §6, D8/D9).
 *
 * <p>The prefix separates the migration-level and change-level value spaces, so
 * a change-level checksum can never collide with a migration-level one. The
 * projection (not the raw file text) is hashed: formatting and non-semantic
 * attributes do not change the value, semantic attributes do.</p>
 */
public class MigrationChecksumV2 implements MigrationChecksumAlgorithm {

    public static final String VERSION = LedgerChecksumVersions.V2;

    /**
     * Domain separation prefixes. The version token is part of the prefix so a
     * future V3 can never produce the same value for the same projection.
     */
    static final String MIGRATION_PREFIX = "nop-db-migration:" + VERSION + ":migration:";
    static final String CHANGE_PREFIX = "nop-db-migration:" + VERSION + ":change:";

    @Override
    public String getVersion() {
        return VERSION;
    }

    @Override
    public String checksum(DbMigrationModel migration) {
        return sha256(MIGRATION_PREFIX + MigrationCanonicalizer.canonicalize(migration));
    }

    @Override
    public String changeChecksum(DbChangeModel change) {
        String changeId = change.getId();
        if (StringHelper.isEmpty(changeId)) {
            // an unidentifiable change cannot be located in the change ledger, and
            // an empty id would make every id-less change share one checksum
            throw new NopException(ERR_DB_MIGRATION_CHANGE_ID_REQUIRED)
                    .param(ARG_CHANGE_ID, changeId);
        }
        // length-prefixed id: the id can contain any character, the projection is JSON
        return sha256(CHANGE_PREFIX + changeId.length() + ":" + changeId + ":"
                + MigrationCanonicalizer.canonicalizeChange(change));
    }

    private static String sha256(String text) {
        return StringHelper.sha256Hash(text, null);
    }
}
