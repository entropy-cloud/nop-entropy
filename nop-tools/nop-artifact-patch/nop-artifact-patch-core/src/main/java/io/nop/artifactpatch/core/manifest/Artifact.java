package io.nop.artifactpatch.core.manifest;

import java.util.List;
import java.util.Map;

/**
 * One artifact node (design §4.3). Root artifact id is {@code root}
 * (parent/entryPath null); nested ids follow the {@code parent!/entryPath}
 * convention but are never parsed for semantics.
 */
public record Artifact(String id, String path, String kind, String baseLayout,
        String targetLayout, String parent, String entryPath, EntryRef base,
        EntryRef target, List<Op> ops, Map<String, Object> rawMap) {
    public boolean isRoot() {
        return parent == null;
    }
}
