package io.nop.artifactpatch.core.container;

import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.Limits;
import io.nop.artifactpatch.core.digest.LogicalDigester;
import io.nop.artifactpatch.core.manifest.ManifestParser;
import io.nop.artifactpatch.core.manifest.PatchManifest;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
/**
 * Reads a {@code .njp} patch container (design §4.1): only the manifest, the
 * optional signature envelope, and digest-addressed blobs are legal entries;
 * duplicates, directories, and anything else fail closed. Manifest digests
 * are re-verified against the actual blob bytes.
 */
public final class ArtifactPatchContainerReader {
    public static final String MANIFEST_ENTRY = "META-INF/patch-manifest.json";
    public static final String SIGNATURE_ENTRY = "META-INF/patch-signature.json";
    public static final String BLOB_PREFIX = "blobs/";

    /**
     * A read patch container. {@code blobs} is a lazily-loaded compatibility
     * view (one blob per {@code get}); {@code blobStore} is the streaming
     * accessor. The container owns the backing {@code ZipFile} — close it.
     */
    public record PatchContainer(PatchManifest manifest, byte[] manifestBytes,
            byte[] signatureBytes, Map<String, byte[]> blobs, BlobStore blobStore)
            implements AutoCloseable {
        @Override
        public void close() {
            try {
                blobStore.close();
            } catch (java.io.IOException e) {
                throw new ArtifactPatchException(ArtifactPatchErrors.IO_FAILED,
                        "cannot close patch container", e);
            }
        }
    }

    public PatchContainer read(Path file) {
        ZipFile zip;
        try {
            zip = ZipBlobStore.openZip(file);
        } catch (IOException e) {
            throw new ArtifactPatchException(ArtifactPatchErrors.JSON_INVALID,
                    "cannot read patch container: " + file, e);
        }
        try {
            return readZip(zip, file);
        } catch (IOException e) {
            closeQuietly(zip);
            throw new ArtifactPatchException(ArtifactPatchErrors.JSON_INVALID,
                    "cannot read patch container: " + file, e);
        } catch (RuntimeException e) {
            closeQuietly(zip);
            throw e;
        }
    }

    private static void closeQuietly(ZipFile zip) {
        try {
            zip.close();
        } catch (IOException ignored) {
            // the original failure is surfaced instead
        }
    }

    private PatchContainer readZip(ZipFile zip, Path zipPath) throws IOException {
        byte[] manifestBytes = null;
        byte[] signatureBytes = null;
        Map<String, String> entryByDigest = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();

        var entries = zip.entries();
        while (entries.hasMoreElements()) {
            ZipEntry ze = entries.nextElement();
            String name = ze.getName();
            if (!seen.add(name))
                throw new ArtifactPatchException(ArtifactPatchErrors.ENTRY_DUPLICATE,
                        "duplicate entry in patch container").param("path", name);
            if (ze.isDirectory())
                throw new ArtifactPatchException(ArtifactPatchErrors.ENTRY_PATH_UNSAFE,
                        "directory entries are not allowed in a patch container")
                        .param("path", name);
            switch (name) {
                case MANIFEST_ENTRY -> {
                    requireStored(ze, name);
                    manifestBytes = readBounded(zip, ze, Limits.MAX_MANIFEST_BYTES);
                }
                case SIGNATURE_ENTRY -> {
                    requireStored(ze, name);
                    signatureBytes = readBounded(zip, ze, 64 << 10);
                }
                default -> {
                    if (!name.startsWith(BLOB_PREFIX))
                        throw new ArtifactPatchException(ArtifactPatchErrors.ENTRY_PATH_UNSAFE,
                                "unknown entry in patch container").param("path", name);
                    registerBlobPath(zip, name, entryByDigest);
                }
            }
        }
        if (manifestBytes == null)
            throw new ArtifactPatchException(ArtifactPatchErrors.SCHEMA_INVALID,
                    "patch container without " + MANIFEST_ENTRY);
        PatchManifest manifest = ManifestParser.parse(manifestBytes);

        // every manifest blob must be present in the container (metadata rule)
        for (String sha : manifest.blobs().keySet())
            if (!entryByDigest.containsKey(sha))
                throw new ArtifactPatchException(ArtifactPatchErrors.BLOB_MISSING,
                        "manifest blob absent from container").param("blob", sha);
        for (String sha : entryByDigest.keySet())
            if (!manifest.blobs().containsKey(sha))
                throw new ArtifactPatchException(ArtifactPatchErrors.BLOB_ORPHAN,
                        "container blob not declared in manifest").param("blob", sha);

        // eager streaming size pre-check (§7.11: full streaming pass, no byte
        // retention); digest verification is lazy on first open
        long blobTotal = 0;
        for (var e : entryByDigest.entrySet()) {
            long declared = manifest.blobs().get(e.getKey());
            long actual = countStreaming(zip, e.getValue());
            if (actual != declared)
                throw new ArtifactPatchException(ArtifactPatchErrors.BLOB_SIZE_MISMATCH,
                        "blob size differs from manifest").param("blob", e.getKey())
                        .param("declared", declared).param("actual", actual);
            blobTotal += actual;
            if (blobTotal > Limits.MAX_TOTAL_UNCOMPRESSED)
                throw new ArtifactPatchException(ArtifactPatchErrors.LIMIT_TOTAL_SIZE,
                        "total blob bytes over budget");
        }

        ZipBlobStore store = new ZipBlobStore(zipPath, entryByDigest, manifest.blobs());
        PatchContainer container = new PatchContainer(manifest, manifestBytes,
                signatureBytes, BlobStore.lazyMapView(store), store);
        zip.close(); // structure scan done; blob streams re-open per access
        return container;
    }

    /** Digest-shape/fan-out validation; registers digest → entry name. */
    private void registerBlobPath(ZipFile zip, String name, Map<String, String> entryByDigest) {
        String rest = name.substring(BLOB_PREFIX.length());
        int slash = rest.indexOf('/');
        if (slash != 2 || rest.lastIndexOf('/') != slash)
            throw new ArtifactPatchException(ArtifactPatchErrors.HEX_INVALID,
                    "malformed blob path").param("path", name);
        String sha = rest.substring(slash + 1);
        String aa = rest.substring(0, slash);
        if (!aa.equals(sha.substring(0, 2)))
            throw new ArtifactPatchException(ArtifactPatchErrors.HEX_INVALID,
                    "blob path fan-out does not match digest prefix").param("path", name);
        if (entryByDigest.containsKey(sha))
            throw new ArtifactPatchException(ArtifactPatchErrors.ENTRY_DUPLICATE,
                    "duplicate blob in patch container").param("blob", sha);
        entryByDigest.put(sha, name);
    }

    /** Streaming size count; bytes are discarded, not retained. */
    private static long countStreaming(ZipFile zip, String name) throws IOException {
        try (InputStream in = zip.getInputStream(zip.getEntry(name))) {
            long total = 0;
            byte[] buf = new byte[1 << 16];
            int r;
            while ((r = in.read(buf)) != -1)
                total += r;
            return total;
        }
    }

    private static void requireStored(ZipEntry ze, String name) {
        if (ze.getMethod() != ZipEntry.STORED)
            throw new ArtifactPatchException(ArtifactPatchErrors.SCHEMA_INVALID,
                    "manifest/signature entries must be STORED").param("path", name);
    }

    /** Bounded byte-array read (manifest/signature/small metadata only). */
    public static byte[] readBounded(ZipFile zip, ZipEntry ze, long cap) throws IOException {
        try (InputStream in = zip.getInputStream(ze)) {
            return readBounded(in, cap, ze.getName());
        }
    }

    /** Bounded byte-array read from an open stream. */
    public static byte[] readBounded(InputStream in, long cap, String path) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[1 << 16];
        long total = 0;
        int r;
        while ((r = in.read(buf)) != -1) {
            total += r;
            if (total > cap)
                throw new ArtifactPatchException(ArtifactPatchErrors.LIMIT_MANIFEST,
                        "entry over budget").param("path", path).param("cap", cap);
            out.write(buf, 0, r);
        }
        return out.toByteArray();
    }
}
