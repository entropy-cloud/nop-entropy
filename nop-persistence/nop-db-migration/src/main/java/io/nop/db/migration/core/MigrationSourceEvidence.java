package io.nop.db.migration.core;

import io.nop.core.lang.json.JsonTool;
import io.nop.db.migration.api.MigrationFileFingerprint;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Structured JSON evidence stored in the existing {@code beforeImage} CLOB of a ledger change
 * row (F17). Only the evidence document lives here; the header columns stay
 * {@code beforeImageStatus=NOT_CAPTURED} with a fixed reason and kind so the existing
 * before-image lookup semantics are unchanged.
 */
public final class MigrationSourceEvidence {
    public static final String STATUS = "NOT_CAPTURED";
    public static final String KIND = "FINGERPRINT";
    public static final String REASON = "source-file-fingerprint-evidence";
    public static final String PROP_SOURCE_FINGERPRINT = "sourceFingerprint";
    public static final String PROP_RESOURCE_PATH = "resourcePath";

    private MigrationSourceEvidence() {
    }

    public static String buildJson(MigrationFileFingerprint fingerprint, String resourcePath) {
        Map<String, Object> root = new LinkedHashMap<>();
        Map<String, Object> fp = new LinkedHashMap<>(fingerprint.toMap());
        fp.put(PROP_RESOURCE_PATH, resourcePath);
        root.put(PROP_SOURCE_FINGERPRINT, fp);
        return JsonTool.stringify(root);
    }

    @SuppressWarnings("unchecked")
    public static MigrationFileFingerprint fingerprintOf(String json) {
        Map<String, Object> root = parse(json);
        if (root == null) {
            return null;
        }
        Object value = root.get(PROP_SOURCE_FINGERPRINT);
        if (!(value instanceof Map)) {
            return null;
        }
        return MigrationFileFingerprint.fromMap((Map<String, Object>) value);
    }

    public static String resourcePathOf(String json) {
        Map<String, Object> root = parse(json);
        if (root == null) {
            return null;
        }
        Object value = root.get(PROP_SOURCE_FINGERPRINT);
        if (value instanceof Map) {
            Object path = ((Map<?, ?>) value).get(PROP_RESOURCE_PATH);
            return path == null ? null : String.valueOf(path);
        }
        return null;
    }

    public static Map<String, Object> parse(String json) {
        if (json == null || json.isEmpty()) {
            return null;
        }
        try {
            return JsonTool.parseMap(json);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
