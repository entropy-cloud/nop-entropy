package io.nop.jarpatch.core.manifest;

import java.util.List;
import java.util.Map;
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

    public static final String FORMAT = "nop-jar-patch";
    public static final String DIGEST_ALGORITHM = "sha256";
    public static final String LOGICAL_MODEL = "nop-jar-logical-v1";
    public static final int CURRENT_VERSION = 1;
}
