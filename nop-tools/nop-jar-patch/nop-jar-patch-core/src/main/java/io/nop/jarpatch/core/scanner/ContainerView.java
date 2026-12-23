package io.nop.jarpatch.core.scanner;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Read-only content view of one zip/jar container (design §3.2): the logical
 * model's physical carrier. Entries are indexed by normalized name; duplicate
 * names never reach a view (rejected at scan time).
 */
public final class ContainerView {
    private final List<EntryRecord> entries; // central-directory order
    private final Map<String, EntryRecord> byName; // sorted by UTF-8 name
    private final String fileRawSha256; // whole-file SHA-256 (hex64)
    private final long uncompressedTotal;

    public ContainerView(List<EntryRecord> entries, String fileRawSha256, long uncompressedTotal) {
        this.entries = List.copyOf(entries);
        this.byName = new TreeMap<>(ContainerView::compareUtf8);
        for (EntryRecord e : entries)
            this.byName.put(e.path(), e);
        this.fileRawSha256 = fileRawSha256;
        this.uncompressedTotal = uncompressedTotal;
    }

    public List<EntryRecord> entries() {
        return entries;
    }

    public EntryRecord entry(String path) {
        return byName.get(path);
    }

    public Map<String, EntryRecord> byName() {
        return byName;
    }

    public String fileRawSha256() {
        return fileRawSha256;
    }

    public long uncompressedTotal() {
        return uncompressedTotal;
    }

    /** UTF-8 byte-order comparison (design: names compare by raw UTF-8 bytes). */
    public static int compareUtf8(String a, String b) {
        byte[] ba = a.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] bb = b.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        int n = Math.min(ba.length, bb.length);
        for (int i = 0; i < n; i++) {
            int d = (ba[i] & 0xff) - (bb[i] & 0xff);
            if (d != 0)
                return d;
        }
        return ba.length - bb.length;
    }
}
