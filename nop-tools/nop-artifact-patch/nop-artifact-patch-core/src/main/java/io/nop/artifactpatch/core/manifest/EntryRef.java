package io.nop.artifactpatch.core.manifest;

import java.util.Map;

/**
 * EntryRef (design §4.3): declared expected digests. {@code raw} is the
 * entry's uncompressed-byte SHA-256; {@code logical} equals raw for FILE
 * entries and the child container's logical digest for NESTED entries.
 */
public record EntryRef(String raw, String logical) {
    public static EntryRef of(Map<String, Object> m) {
        return new EntryRef((String) m.get("raw"), (String) m.get("logical"));
    }
}
