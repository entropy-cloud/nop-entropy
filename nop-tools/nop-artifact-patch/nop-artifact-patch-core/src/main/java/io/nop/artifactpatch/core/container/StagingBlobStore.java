package io.nop.artifactpatch.core.container;

import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.digest.LogicalDigester;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * Write backend (create/merge, design §7.11): blobs live as files in an
 * on-disk content-addressed staging directory ({@code <aa>/<digest>}); the
 * store never holds payload bytes in heap. {@code put} streams the source
 * into the staging file while recomputing the SHA-256, refusing to register
 * a blob whose bytes do not match the addressed digest (content-address
 * dedup invariant).
 */
public final class StagingBlobStore implements BlobStore {
    private final Path dir;
    private final Map<String, Long> sizes = new LinkedHashMap<>();

    public StagingBlobStore(Path dir) throws IOException {
        this.dir = dir;
        Files.createDirectories(dir);
    }

    /** Registers one blob by streaming {@code in} (consumed and closed). */
    public void put(String digest, InputStream in) throws IOException {
        try (in) {
            Path file = file(digest);
            Files.createDirectories(file.getParent());
            Path tmp = Files.createTempFile(dir, "njp-blob-", ".tmp");
            MessageDigest md = LogicalDigester.sha256();
            long total = 0;
            try (OutputStream out = Files.newOutputStream(tmp)) {
                byte[] buf = new byte[1 << 16];
                int r;
                while ((r = in.read(buf)) != -1) {
                    total += r;
                    md.update(buf, 0, r);
                    out.write(buf, 0, r);
                }
            }
            String actual = LogicalDigester.bytesToHex(md.digest());
            if (!actual.equals(digest)) {
                Files.deleteIfExists(tmp);
                throw new ArtifactPatchException(ArtifactPatchErrors.BLOB_DIGEST_MISMATCH,
                        "blob bytes do not match addressed digest").param("expected", digest)
                        .param("actual", actual);
            }
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            sizes.put(digest, total);
        }
    }

    /** Registers one blob from a file/stream source without buffering it. */
    public void putFrom(String digest, InputStream in) throws IOException {
        put(digest, in);
    }

    public void remove(String digest) throws IOException {
        if (sizes.remove(digest) != null)
            Files.deleteIfExists(file(digest));
    }

    /** Drops every registered blob (replace-all exclusivity). */
    public void clear() throws IOException {
        for (String digest : sizes.keySet())
            Files.deleteIfExists(file(digest));
        sizes.clear();
    }

    @Override
    public boolean exists(String digest) {
        return sizes.containsKey(digest);
    }

    @Override
    public long size(String digest) throws IOException {
        Long s = sizes.get(digest);
        if (s == null)
            throw new ArtifactPatchException(ArtifactPatchErrors.BLOB_MISSING,
                    "blob not staged").param("blob", digest);
        return s;
    }

    @Override
    public InputStream openStream(String digest) throws IOException {
        if (!sizes.containsKey(digest))
            throw new ArtifactPatchException(ArtifactPatchErrors.BLOB_MISSING,
                    "blob not staged").param("blob", digest);
        return Files.newInputStream(file(digest));
    }

    @Override
    public Set<String> digests() {
        return sizes.keySet();
    }

    @Override
    public boolean verifyOnOpen() {
        return false; // verified at put time by construction
    }

    /** Digests sorted by their container entry name (writer order). */
    public Set<String> digestsInWriterOrder() {
        Map<String, String> byEntry = new TreeMap<>();
        for (String digest : sizes.keySet())
            byEntry.put(ZipBlobStore.blobEntryName(digest), digest);
        return new java.util.LinkedHashSet<>(byEntry.values());
    }

    private Path file(String digest) {
        return dir.resolve(digest.substring(0, 2)).resolve(digest);
    }

    @Override
    public void close() throws IOException {
        if (!Files.exists(dir))
            return;
        try (Stream<Path> s = Files.walk(dir)) {
            for (Iterator<Path> it = s.sorted(java.util.Comparator.reverseOrder()).iterator(); it
                    .hasNext();)
                Files.deleteIfExists(it.next());
        }
    }
}
