package io.nop.jarpatch.core.container;

import io.nop.jarpatch.core.JarPatchErrors;
import io.nop.jarpatch.core.JarPatchException;
import io.nop.jarpatch.core.digest.LogicalDigester;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Deterministic patch container writer (design §4.1/§4.7): fixed entry time
 * (1980-02-01T00:00:00Z), fixed order (manifest, signature, blobs sorted by
 * path), manifest/signature STORED, blobs DEFLATED level 6, no extra fields,
 * no data descriptors. Same inputs produce byte-stable output.
 */
public final class PatchContainerWriter {
    /** 1980-02-01T00:00:00Z in epoch millis (zip timestamp floor + design choice). */
    static final long FIXED_TIME_MILLIS = 283996800L * 1000L;

    /**
     * @param manifestBytes  canonical manifest bytes
     * @param signatureBytes canonical signature envelope bytes, or null
     * @param blobs          digest → payload bytes (all keys must appear in the manifest)
     */
    public byte[] write(byte[] manifestBytes, byte[] signatureBytes, Map<String, byte[]> blobs) {
        // manifest blob references must be complete: fail fast before writing
        for (String sha : blobs.keySet()) {
            if (sha.length() != 64)
                throw new JarPatchException(JarPatchErrors.HEX_INVALID, "blob key length")
                        .param("key", sha);
            byte[] bytes = blobs.get(sha);
            String actual = LogicalDigester.bytesToHex(
                    LogicalDigester.sha256().digest(bytes));
            if (!actual.equals(sha))
                throw new JarPatchException(JarPatchErrors.BLOB_DIGEST_MISMATCH,
                        "blob bytes do not match addressed digest").param("expected", sha)
                        .param("actual", actual);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        // deflate level 6 is the ZipOutputStream default; explicit for clarity
        try (ZipOutputStream zos = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
            zos.setLevel(6);
            put(zos, JarPatchContainerReader.MANIFEST_ENTRY, manifestBytes, true);
            if (signatureBytes != null)
                put(zos, JarPatchContainerReader.SIGNATURE_ENTRY, signatureBytes, true);
            Map<String, byte[]> sorted = new TreeMap<>();
            for (var e : blobs.entrySet())
                sorted.put(JarPatchContainerReader.BLOB_PREFIX
                        + e.getKey().substring(0, 2) + "/" + e.getKey(), e.getValue());
            for (var e : sorted.entrySet())
                put(zos, e.getKey(), e.getValue(), false);
        } catch (IOException e) {
            throw new JarPatchException(JarPatchErrors.JSON_INVALID,
                    "failed to write patch container", e);
        }
        return out.toByteArray();
    }

    private static void put(ZipOutputStream zos, String name, byte[] bytes, boolean stored)
            throws IOException {
        ZipEntry e = new ZipEntry(name);
        e.setTime(FIXED_TIME_MILLIS);
        if (stored) {
            e.setMethod(ZipEntry.STORED);
            e.setSize(bytes.length);
            java.util.zip.CRC32 crc = new java.util.zip.CRC32();
            crc.update(bytes);
            e.setCrc(crc.getValue());
        }
        zos.putNextEntry(e);
        zos.write(bytes);
        zos.closeEntry();
    }
}
