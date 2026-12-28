package io.nop.db.migration.api;

import io.nop.core.lang.json.JsonTool;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Content fingerprint of an external migration source file (v3 WI1/WI2/WI3).
 *
 * <p>The fingerprint is stored as a structured sub-key of the existing ledger JSON
 * evidence column family ({@code beforeImage}); the ledger schema is not extended.</p>
 */
public final class MigrationFileFingerprint {
    public static final String ALGORITHM_SHA256 = "SHA-256";

    private final String algorithm;
    private final String checksum;
    private final long rowCount;
    private final long byteCount;

    public MigrationFileFingerprint(String algorithm, String checksum, long rowCount, long byteCount) {
        this.algorithm = algorithm;
        this.checksum = checksum;
        this.rowCount = rowCount;
        this.byteCount = byteCount;
    }

    public String getAlgorithm() {
        return algorithm;
    }

    public String getChecksum() {
        return checksum;
    }

    public long getRowCount() {
        return rowCount;
    }

    public long getByteCount() {
        return byteCount;
    }

    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("algorithm", algorithm);
        map.put("checksum", checksum);
        map.put("rowCount", rowCount);
        map.put("byteCount", byteCount);
        return map;
    }

    public String toJson() {
        return JsonTool.stringify(toMap());
    }

    @SuppressWarnings("unchecked")
    public static MigrationFileFingerprint fromMap(Map<String, Object> map) {
        if (map == null) {
            return null;
        }
        Object checksum = map.get("checksum");
        if (!(checksum instanceof String) || ((String) checksum).isEmpty()) {
            return null;
        }
        Object algorithm = map.get("algorithm");
        return new MigrationFileFingerprint(algorithm instanceof String ? (String) algorithm : ALGORITHM_SHA256,
                (String) checksum, asLong(map.get("rowCount")), asLong(map.get("byteCount")));
    }

    private static long asLong(Object value) {
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        if (value instanceof String) {
            try {
                return Long.parseLong((String) value);
            } catch (NumberFormatException e) {
                return -1;
            }
        }
        return -1;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof MigrationFileFingerprint)) {
            return false;
        }
        MigrationFileFingerprint that = (MigrationFileFingerprint) o;
        return rowCount == that.rowCount && byteCount == that.byteCount
                && Objects.equals(algorithm, that.algorithm)
                && Objects.equals(checksum, that.checksum);
    }

    @Override
    public int hashCode() {
        return Objects.hash(algorithm, checksum, rowCount, byteCount);
    }

    @Override
    public String toString() {
        return "MigrationFileFingerprint{algorithm=" + algorithm + ", checksum=" + checksum
                + ", rowCount=" + rowCount + ", byteCount=" + byteCount + "}";
    }
}
