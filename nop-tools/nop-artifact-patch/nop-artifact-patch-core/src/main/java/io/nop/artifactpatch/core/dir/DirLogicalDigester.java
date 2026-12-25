package io.nop.artifactpatch.core.dir;

import io.nop.artifactpatch.core.digest.LogicalDigester;
import io.nop.artifactpatch.core.manifest.PatchManifest;
import io.nop.artifactpatch.core.scanner.ContainerView;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Comparator;
import java.util.List;

/**
 * Directory container identity (design §3.7): {@code dirLogical} over
 * {@code nop-jar-dir-v1} and {@code dirRaw} over {@code nop-jar-dir-raw-v1}.
 * Entries are the directly or indirectly contained files and nested archives
 * (relative '/'-separated paths); the directory itself, empty directories,
 * timestamps, permission bits and owners are excluded from identity.
 */
public final class DirLogicalDigester {
    private static final byte FILE_KIND = 0x01;
    private static final byte NESTED_KIND = 0x02;

    private DirLogicalDigester() {
    }

    /** One identity entry of a directory tree (sorted by UTF-8 path upstream). */
    public record DirIdEntry(String relativePath, boolean nested, String raw, String logical) {
    }

    public static final Comparator<DirIdEntry> UTF8_ORDER =
            (a, b) -> ContainerView.compareUtf8(a.relativePath(), b.relativePath());

    /**
     * dirLogical = SHA256("nop-jar-dir-v1" || 0x00 || for each entry sorted by
     * UTF-8(path): u32be(len(UTF8(path))) || UTF8(path) || kindByte || logical(32)).
     */
    public static String dirLogical(List<DirIdEntry> entries) {
        MessageDigest h = LogicalDigester.sha256();
        h.update(PatchManifest.DIR_LOGICAL_ID.getBytes(StandardCharsets.UTF_8));
        h.update((byte) 0x00);
        for (DirIdEntry e : sorted(entries)) {
            byte[] path = e.relativePath().getBytes(StandardCharsets.UTF_8);
            u32be(h, path.length);
            h.update(path);
            h.update(e.nested() ? NESTED_KIND : FILE_KIND);
            byte[] logical = LogicalDigester.hexToBytes(e.logical());
            if (logical.length != 32)
                throw new IllegalStateException(
                        "dir entry logical must be 32 bytes: " + e.relativePath());
            h.update(logical);
        }
        return LogicalDigester.bytesToHex(h.digest());
    }

    /**
     * dirRaw = SHA256("nop-jar-dir-raw-v1" || 0x00 || for each entry sorted by
     * UTF-8(path): u32be(len(UTF8(path))) || UTF8(path) || entryRaw(32)).
     */
    public static String dirRaw(List<DirIdEntry> entries) {
        MessageDigest h = LogicalDigester.sha256();
        h.update(PatchManifest.DIR_RAW_ID.getBytes(StandardCharsets.UTF_8));
        h.update((byte) 0x00);
        for (DirIdEntry e : sorted(entries)) {
            byte[] path = e.relativePath().getBytes(StandardCharsets.UTF_8);
            u32be(h, path.length);
            h.update(path);
            byte[] raw = LogicalDigester.hexToBytes(e.raw());
            if (raw.length != 32)
                throw new IllegalStateException(
                        "dir entry raw must be 32 bytes: " + e.relativePath());
            h.update(raw);
        }
        return LogicalDigester.bytesToHex(h.digest());
    }

    private static List<DirIdEntry> sorted(List<DirIdEntry> entries) {
        return entries.stream().sorted(UTF8_ORDER).toList();
    }

    private static void u32be(MessageDigest h, int v) {
        h.update((byte) (v >>> 24));
        h.update((byte) (v >>> 16));
        h.update((byte) (v >>> 8));
        h.update((byte) v);
    }
}
