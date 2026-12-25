package io.nop.artifactpatch.core.container;

import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.Limits;
import io.nop.artifactpatch.core.digest.LogicalDigester;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Read backend over the patch container's {@code ZipFile} random access
 * (design §7.11): {@code blobs/<aa>/<sha>} entries stream directly out of the
 * container. The container file is opened per blob access (random access, no
 * persistent handle): SHA-256 and size are verified lazily on first open of a
 * digest — one streaming verification pass, no byte retention — after which
 * the digest stays marked verified for the store's lifetime. Verification
 * errors surface as the same codes the eager reader used (§4 blob rules).
 */
public final class ZipBlobStore implements BlobStore {
    private final Path containerFile;
    private final Map<String, String> entryByDigest; // digest -> container entry name
    private final Map<String, Long> declaredSizes;   // digest -> manifest-declared bytes
    private final Set<String> verified = new java.util.HashSet<>();

    ZipBlobStore(Path containerFile, Map<String, String> entryByDigest,
            Map<String, Long> declaredSizes) {
        this.containerFile = containerFile;
        this.entryByDigest = entryByDigest;
        this.declaredSizes = declaredSizes;
    }

    @Override
    public boolean exists(String digest) {
        return entryByDigest.containsKey(digest);
    }

    @Override
    public long size(String digest) {
        Long declared = declaredSizes.get(digest);
        if (declared == null)
            throw missing(digest);
        return declared;
    }

    @Override
    public InputStream openStream(String digest) throws IOException {
        String name = entryByDigest.get(digest);
        if (name == null)
            throw missing(digest);
        ZipFile zip = openZip(containerFile);
        boolean success = false;
        try {
            ZipEntry ze = zip.getEntry(name);
            if (!verified.contains(digest)) {
                verifyStreaming(zip, ze, digest); // one pass, bytes discarded
                verified.add(digest);
            }
            InputStream in = zip.getInputStream(ze);
            success = true;
            final ZipFile held = zip;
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
                        held.close();
                    }
                }
            };
        } finally {
            if (!success)
                zip.close();
        }
    }

    @Override
    public Set<String> digests() {
        return entryByDigest.keySet();
    }

    @Override
    public boolean verifyOnOpen() {
        return true;
    }

    /** Streaming SHA-256 + size check; payload bytes are never retained. */
    private void verifyStreaming(ZipFile zip, ZipEntry ze, String digest) throws IOException {
        long declared = declaredSizes.get(digest);
        java.security.MessageDigest md = LogicalDigester.sha256();
        long total = 0;
        try (InputStream in = zip.getInputStream(ze)) {
            byte[] buf = new byte[1 << 16];
            int r;
            while ((r = in.read(buf)) != -1) {
                total += r;
                if (total > Limits.MAX_ENTRY_UNCOMPRESSED)
                    throw new ArtifactPatchException(ArtifactPatchErrors.LIMIT_ENTRY_SIZE,
                            "blob uncompressed size over budget").param("blob", digest);
                md.update(buf, 0, r);
            }
        }
        if (total != declared)
            throw new ArtifactPatchException(ArtifactPatchErrors.BLOB_SIZE_MISMATCH,
                    "blob size differs from manifest").param("blob", digest)
                    .param("declared", declared).param("actual", total);
        String actual = LogicalDigester.bytesToHex(md.digest());
        if (!actual.equals(digest))
            throw new ArtifactPatchException(ArtifactPatchErrors.BLOB_DIGEST_MISMATCH,
                    "blob digest mismatch").param("expected", digest).param("actual", actual);
    }

    private static ArtifactPatchException missing(String digest) {
        return new ArtifactPatchException(ArtifactPatchErrors.BLOB_MISSING,
                "blob not present in container").param("blob", digest);
    }

    static String blobEntryName(String digest) {
        return ArtifactPatchContainerReader.BLOB_PREFIX + digest.substring(0, 2) + "/" + digest;
    }

    static ZipFile openZip(Path file) throws IOException {
        return new ZipFile(file.toFile(), ZipFile.OPEN_READ, java.nio.charset.StandardCharsets.UTF_8);
    }
}
