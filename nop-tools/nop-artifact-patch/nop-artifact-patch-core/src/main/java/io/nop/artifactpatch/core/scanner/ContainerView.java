package io.nop.artifactpatch.core.scanner;

import io.nop.artifactpatch.core.container.ArtifactPatchContainerReader;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipFile;
import java.util.zip.ZipEntry;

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
    private final Path sourceFile; // null for child (nested) views

    public ContainerView(List<EntryRecord> entries, String fileRawSha256, long uncompressedTotal) {
        this(entries, fileRawSha256, uncompressedTotal, null);
    }

    public ContainerView(List<EntryRecord> entries, String fileRawSha256,
            long uncompressedTotal, Path sourceFile) {
        this.entries = List.copyOf(entries);
        this.byName = new TreeMap<>(ContainerView::compareUtf8);
        for (EntryRecord e : entries)
            this.byName.put(e.path(), e);
        this.fileRawSha256 = fileRawSha256;
        this.uncompressedTotal = uncompressedTotal;
        this.sourceFile = sourceFile;
    }

    /** Bounded uncompressed bytes of one entry (small metadata only, §7.11). */
    public byte[] entryBytes(String path) {
        if (sourceFile == null)
            throw new IllegalStateException(
                    "entry bytes unavailable on nested views; use the root view");
        try (InputStream in = openEntry(path)) {
            return ArtifactPatchContainerReader.readBounded(in, io.nop.artifactpatch.core.Limits.MAX_MANIFEST_BYTES, path);
        } catch (IOException e) {
            throw new IllegalStateException("cannot read entry: " + path, e);
        }
    }

    /**
     * Streaming opener of one entry (design §7.11): opens its own ZipFile per
     * call; closing the stream closes the ZipFile. Payload consumers use this
     * instead of {@link #entryBytes} so bytes are never held in heap.
     */
    public InputStream openEntry(String path) throws IOException {
        if (sourceFile == null)
            throw new IllegalStateException(
                    "entry streams unavailable on nested views; use the root view");
        ZipFile zf = new ZipFile(sourceFile.toFile(), java.nio.charset.StandardCharsets.UTF_8);
        boolean success = false;
        try {
            ZipEntry ze = zf.getEntry(path);
            if (ze == null)
                throw new IllegalArgumentException("no such entry: " + path);
            InputStream in = zf.getInputStream(ze);
            success = true;
            return new InputStream() {
                @Override
                public int read() throws IOException {
                    return in.read();
                }

                @Override
                public int read(byte[] b, int off, int len) throws IOException {
                    return in.read(b, off, len);
                }

                @Override
                public void close() throws IOException {
                    try {
                        in.close();
                    } finally {
                        zf.close();
                    }
                }
            };
        } finally {
            if (!success)
                zf.close();
        }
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

    /** Source archive path (null for nested child views). */
    public Path sourceFile() {
        return sourceFile;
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
