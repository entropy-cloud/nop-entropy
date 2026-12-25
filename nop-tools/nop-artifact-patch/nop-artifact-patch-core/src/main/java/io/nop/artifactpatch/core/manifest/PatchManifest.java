package io.nop.artifactpatch.core.manifest;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Parsed patch manifest (design §4.3). {@code rawMap} retains the canonical
 * object tree; blobs are keyed by hex digest with declared sizes, sorted by
 * UTF-8 key.
 */
public record PatchManifest(int formatVersion, String writerProfile,
        SetDigest baseSet, SetDigest targetSet, List<Artifact> artifacts,
        Map<String, Long> blobs, Map<String, Object> rawMap) {
    public record SetDigest(int count, String digest) {
    }

    public PatchManifest {
        blobs = new TreeMap<>(blobs);
    }

    /** Current line-format identity; writers emit only this name (§4.6). */
    public static final String FORMAT = "nop-artifact-patch";
    /** Legacy line-format name, accepted read-only; never written (§4.6). */
    public static final String FORMAT_LEGACY = "nop-jar-patch";
    /** Format names accepted by the reader, fail-closed for anything else. */
    public static final Set<String> READ_FORMATS = Set.of(FORMAT, FORMAT_LEGACY);
    public static final String DIGEST_ALGORITHM = "sha256";
    public static final String LOGICAL_MODEL = "nop-jar-logical-v1";
    public static final int CURRENT_VERSION = 2;

    // --- read-side v2 support (design §3.7/§4.6; plan 2669 Phase 1) ---
    /** Writer output is v2 (formatVersion 2 + op method); v1 stays readable. */
    public static final String LOGICAL_MODEL_V2 = "nop-jar-logical-v2";
    /** Logical models accepted by the reader, fail-closed for anything else. */
    public static final Set<String> LOGICAL_MODELS =
            Set.of(LOGICAL_MODEL, LOGICAL_MODEL_V2);
    /** Reader accepts formatVersion 1 and 2; anything else is rejected. */
    public static final int MIN_READ_VERSION = 1;
    public static final int MAX_READ_VERSION = 2;
    /**
     * Reserved control-plane dir names (§7.3). New runs write
     * {@code .nop-artifact-patch}; the legacy name stays reserved so old
     * manifests fail closed on the same invariant.
     */
    public static final Set<String> RESERVED_CONTROL_DIRS =
            Set.of(".nop-artifact-patch", ".nop-jar-patch");
    /** Directory Merkle identity domain ids (design §3.7 formulas). */
    public static final String DIR_LOGICAL_ID = "nop-jar-dir-v1";
    public static final String DIR_RAW_ID = "nop-jar-dir-raw-v1";
}
