package io.nop.artifactpatch.core.manifest;

import java.util.Map;
import java.util.Set;

/**
 * One operation of an artifact (design §4.3). The raw canonical map is kept
 * verbatim: re-serialization must be byte-identical (manifest digest anchor).
 */
public record Op(String op, String path, EntryRef base, EntryRef target,
        String artifactId, boolean stored, Map<String, Object> rawMap) {
    public static final Set<String> KINDS =
            Set.of("add", "remove", "replace", "nested", "replace-all");

    public boolean carriesBlob() {
        return "add".equals(op) || "replace".equals(op) || "replace-all".equals(op);
    }
}
