package io.nop.artifactpatch.core.container;

import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.digest.LogicalDigester;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Deterministic patch container writer (design §4.1/§4.7): fixed entry time
 * (1980-02-01T00:00:00Z), fixed order (manifest, signature, blobs sorted by
 * path), manifest/signature STORED, blobs DEFLATED level 6, no extra fields,
 * no data descriptors. Same inputs produce byte-stable output. The streaming
 * path ({@link #writeTo(byte[], byte[], BlobStore, Path, boolean)}) never
 * buffers the container or a blob in heap (design §7.11).
 */
public final class PatchContainerWriter {
    /** 1980-02-01T00:00:00Z in epoch millis (zip timestamp floor + design choice). */
    static final long FIXED_TIME_MILLIS = 283996800L * 1000L;

    /**
     * Writes the container to {@code out} via temp file + atomic move,
     * streaming every blob from {@code blobs} (design §7.11). Blob digests
     * are re-verified while streaming (content-address dedup invariant); a
     * mismatch fails before the atomic move. An existing target without
     * {@code force} is rejected (§6.1).
     */
    public void writeTo(byte[] manifestBytes, byte[] signatureBytes, BlobStore blobs,
            Path out, boolean force) throws IOException {
        if (Files.exists(out) && !force)
            throw new ArtifactPatchException(ArtifactPatchErrors.OUTPUT_EXISTS,
                    "output already exists").param("path", out.toString());
        Path tmp = Files.createTempFile(out.getParent(), "nop-artifact-patch-out-", ".tmp");
        try {
            try (OutputStream os = Files.newOutputStream(tmp)) {
                writeStream(manifestBytes, signatureBytes, blobs, os);
            }
            try {
                Files.move(tmp, out, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                Files.move(tmp, out, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /**
     * Legacy byte[]-map overload of {@link #writeTo}: retained for test and
     * small-container compat callers; production hot paths use the streaming
     * {@code BlobStore} form.
     */
    public void writeTo(byte[] manifestBytes, byte[] signatureBytes,
            Map<String, byte[]> blobs, Path out, boolean force) throws IOException {
        writeTo(manifestBytes, signatureBytes, BlobStore.of(blobs), out, force);
    }

    /**
     * Legacy in-memory API: builds the container into a byte[] (compat for
     * tests/legacy callers; the whole container is materialized by design of
     * this return type). Not on production hot paths.
     */
    public byte[] write(byte[] manifestBytes, byte[] signatureBytes,
            Map<String, byte[]> blobs) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        try {
            writeStream(manifestBytes, signatureBytes, BlobStore.of(blobs), out);
        } catch (IOException e) {
            throw new ArtifactPatchException(ArtifactPatchErrors.IO_FAILED,
                    "failed to write patch container", e);
        }
        return out.toByteArray();
    }

    /** Streaming core: manifest/signature STORED, blobs streamed + digest-verified. */
    private static void writeStream(byte[] manifestBytes, byte[] signatureBytes,
            BlobStore blobs, OutputStream os) throws IOException {
        // blobs must be digest-addressable: fail fast on malformed keys
        for (String sha : blobs.digests()) {
            if (sha.length() != 64)
                throw new ArtifactPatchException(ArtifactPatchErrors.HEX_INVALID, "blob key length")
                        .param("key", sha);
        }
        ZipOutputStream zos = new ZipOutputStream(os, StandardCharsets.UTF_8);
        try {
            // deflate level 6 is the ZipOutputStream default; explicit for clarity
            zos.setLevel(6);
            putStored(zos, ArtifactPatchContainerReader.MANIFEST_ENTRY, manifestBytes);
            if (signatureBytes != null)
                putStored(zos, ArtifactPatchContainerReader.SIGNATURE_ENTRY, signatureBytes);
            Map<String, String> sorted = new TreeMap<>();
            for (String digest : blobs.digests())
                sorted.put(ZipBlobStore.blobEntryName(digest), digest);
            for (var e : sorted.entrySet()) {
                ZipEntry entry = new ZipEntry(e.getKey());
                entry.setTime(FIXED_TIME_MILLIS); // DEFLATED level 6 (§4.1)
                zos.putNextEntry(entry);
                java.security.MessageDigest md = LogicalDigester.sha256();
                try (InputStream in = blobs.openStream(e.getValue())) {
                    byte[] buf = new byte[1 << 16];
                    int r;
                    while ((r = in.read(buf)) != -1) {
                        md.update(buf, 0, r);
                        zos.write(buf, 0, r);
                    }
                }
                zos.closeEntry();
                String actual = LogicalDigester.bytesToHex(md.digest());
                if (!actual.equals(e.getValue()))
                    throw new ArtifactPatchException(ArtifactPatchErrors.BLOB_DIGEST_MISMATCH,
                            "blob bytes do not match addressed digest")
                            .param("expected", e.getValue()).param("actual", actual);
            }
            zos.finish();
        } finally {
            zos.close();
        }
    }

    private static void putStored(ZipOutputStream zos, String name, byte[] bytes)
            throws IOException {
        ZipEntry e = new ZipEntry(name);
        e.setTime(FIXED_TIME_MILLIS);
        e.setMethod(ZipEntry.STORED);
        e.setSize(bytes.length);
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(bytes);
        e.setCrc(crc.getValue());
        zos.putNextEntry(e);
        zos.write(bytes);
        zos.closeEntry();
    }
}
