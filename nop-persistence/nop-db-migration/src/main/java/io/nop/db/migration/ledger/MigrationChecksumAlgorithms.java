package io.nop.db.migration.ledger;

import io.nop.api.core.exceptions.NopException;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHECKSUM_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_UNSUPPORTED_CHECKSUM_VERSION;

/**
 * Checksum algorithm registry, looked up by the stored version token (D8,
 * design 02 §6).
 *
 * <p>WI2 registers exactly one algorithm: {@code V2}. There is deliberately no
 * "latest" fallback: an unknown token (including the old {@code "1"} token and
 * the {@link LedgerChecksumVersions#LEGACY_UNKNOWN} marker) fails with a typed
 * error instead of being silently recomputed with another algorithm.</p>
 */
public final class MigrationChecksumAlgorithms {

    private static final Map<String, MigrationChecksumAlgorithm> ALGORITHMS;

    static {
        Map<String, MigrationChecksumAlgorithm> map = new LinkedHashMap<>();
        register(map, new MigrationChecksumV2());
        ALGORITHMS = Collections.unmodifiableMap(map);
    }

    private MigrationChecksumAlgorithms() {
    }

    private static void register(Map<String, MigrationChecksumAlgorithm> map, MigrationChecksumAlgorithm algorithm) {
        String version = algorithm.getVersion();
        if (version == null || version.isEmpty()) {
            throw new IllegalArgumentException("checksum algorithm version must not be empty");
        }
        if (map.put(version, algorithm) != null) {
            throw new IllegalArgumentException("duplicate checksum algorithm version: " + version);
        }
    }

    /**
     * The algorithm used for newly written ledger rows.
     */
    public static String currentVersion() {
        return MigrationChecksumV2.VERSION;
    }

    public static Set<String> registeredVersions() {
        return ALGORITHMS.keySet();
    }

    public static boolean isRegistered(String checksumVersion) {
        return checksumVersion != null && ALGORITHMS.containsKey(checksumVersion);
    }

    /**
     * A row whose checksum version is missing (rows written before the version
     * column existed) or {@link LedgerChecksumVersions#LEGACY_UNKNOWN} carries an
     * unreproducible legacy checksum. It is warned about and never compared.
     */
    public static boolean isLegacy(String checksumVersion) {
        return checksumVersion == null || LedgerChecksumVersions.LEGACY_UNKNOWN.equals(checksumVersion);
    }

    public static MigrationChecksumAlgorithm require(String checksumVersion) {
        MigrationChecksumAlgorithm algorithm = checksumVersion == null ? null : ALGORITHMS.get(checksumVersion);
        if (algorithm == null) {
            throw new NopException(ERR_DB_MIGRATION_UNSUPPORTED_CHECKSUM_VERSION)
                    .param(ARG_CHECKSUM_VERSION, checksumVersion);
        }
        return algorithm;
    }

    public static String checksum(String checksumVersion, DbMigrationModel migration) {
        return require(checksumVersion).checksum(migration);
    }

    public static String changeChecksum(String checksumVersion, DbChangeModel change) {
        return require(checksumVersion).changeChecksum(change);
    }
}
