package io.nop.jarpatch.core.container;

import io.nop.jarpatch.core.JarPatchErrors;
import io.nop.jarpatch.core.JarPatchException;
import io.nop.jarpatch.core.Limits;
import io.nop.jarpatch.core.digest.LogicalDigester;
import io.nop.jarpatch.core.manifest.ManifestParser;
import io.nop.jarpatch.core.manifest.PatchManifest;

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
public final class JarPatchContainerReader {
    public static final String MANIFEST_ENTRY = "META-INF/patch-manifest.json";
    public static final String SIGNATURE_ENTRY = "META-INF/patch-signature.json";
    public static final String BLOB_PREFIX = "blobs/";

    public record PatchContainer(PatchManifest manifest, byte[] manifestBytes,
            byte[] signatureBytes, Map<String, byte[]> blobs) {
    }

    public PatchContainer read(Path file) {
        try (ZipFile zip = new ZipFile(file.toFile(), ZipFile.OPEN_READ, StandardCharsets.UTF_8)) {
            return readZip(zip);
        } catch (IOException e) {
            throw new JarPatchException(JarPatchErrors.JSON_INVALID,
                    "cannot read patch container: " + file, e);
        }
    }

    private PatchContainer readZip(ZipFile zip) throws IOException {
        byte[] manifestBytes = null;
        byte[] signatureBytes = null;
        Map<String, byte[]> blobs = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        long blobTotal = 0;

        var entries = zip.entries();
        while (entries.hasMoreElements()) {
            ZipEntry ze = entries.nextElement();
            String name = ze.getName();
            if (!seen.add(name))
                throw new JarPatchException(JarPatchErrors.ENTRY_DUPLICATE,
                        "duplicate entry in patch container").param("path", name);
            if (ze.isDirectory())
                throw new JarPatchException(JarPatchErrors.ENTRY_PATH_UNSAFE,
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
                        throw new JarPatchException(JarPatchErrors.ENTRY_PATH_UNSAFE,
                                "unknown entry in patch container").param("path", name);
                    blobs.put(name, null); // digest key registered first; bytes verified below
                }
            }
        }
        if (manifestBytes == null)
            throw new JarPatchException(JarPatchErrors.SCHEMA_INVALID,
                    "patch container without " + MANIFEST_ENTRY);
        PatchManifest manifest = ManifestParser.parse(manifestBytes);

        // blob paths are digest-derived and must be consistent + verified
        Map<String, byte[]> verified = new HashMap<>();
        for (String name : blobs.keySet()) {
            String rest = name.substring(BLOB_PREFIX.length());
            int slash = rest.indexOf('/');
            if (slash != 2 || rest.lastIndexOf('/') != slash)
                throw new JarPatchException(JarPatchErrors.HEX_INVALID,
                        "malformed blob path").param("path", name);
            String sha = rest.substring(slash + 1);
            String aa = rest.substring(0, slash);
            if (!aa.equals(sha.substring(0, 2)))
                throw new JarPatchException(JarPatchErrors.HEX_INVALID,
                        "blob path fan-out does not match digest prefix").param("path", name);
            Long declared = manifest.blobs().get(sha);
            if (declared == null)
                throw new JarPatchException(JarPatchErrors.BLOB_ORPHAN,
                        "container blob not declared in manifest").param("blob", sha);
            ZipEntry ze = zip.getEntry(name);
            byte[] bytes = readBounded(zip, ze, Limits.MAX_ENTRY_UNCOMPRESSED);
            if (bytes.length != declared)
                throw new JarPatchException(JarPatchErrors.BLOB_SIZE_MISMATCH,
                        "blob size differs from manifest").param("blob", sha)
                        .param("declared", declared).param("actual", bytes.length);
            MessageDigestCheck.check(bytes, sha);
            blobTotal += bytes.length;
            if (blobTotal > Limits.MAX_TOTAL_UNCOMPRESSED)
                throw new JarPatchException(JarPatchErrors.LIMIT_TOTAL_SIZE,
                        "total blob bytes over budget");
            verified.put(sha, bytes);
        }
        for (String sha : manifest.blobs().keySet())
            if (!verified.containsKey(sha))
                throw new JarPatchException(JarPatchErrors.BLOB_MISSING,
                        "manifest blob absent from container").param("blob", sha);
        return new PatchContainer(manifest, manifestBytes, signatureBytes,
                java.util.Collections.unmodifiableMap(verified));
    }

    private static void requireStored(ZipEntry ze, String name) {
        if (ze.getMethod() != ZipEntry.STORED)
            throw new JarPatchException(JarPatchErrors.SCHEMA_INVALID,
                    "manifest/signature entries must be STORED").param("path", name);
    }

    private static byte[] readBounded(ZipFile zip, ZipEntry ze, long cap) throws IOException {
        try (InputStream in = zip.getInputStream(ze)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[1 << 16];
            long total = 0;
            int r;
            while ((r = in.read(buf)) != -1) {
                total += r;
                if (total > cap)
                    throw new JarPatchException(JarPatchErrors.LIMIT_MANIFEST,
                            "entry over budget").param("path", ze.getName()).param("cap", cap);
                out.write(buf, 0, r);
            }
            return out.toByteArray();
        }
    }

    /** Static helper holder to keep the digest check near the reader. */
    private static final class MessageDigestCheck {
        static void check(byte[] bytes, String expectedHex) {
            MessageDigest md = LogicalDigester.sha256();
            md.update(bytes);
            String actual = LogicalDigester.bytesToHex(md.digest());
            if (!actual.equals(expectedHex))
                throw new JarPatchException(JarPatchErrors.BLOB_DIGEST_MISMATCH,
                        "blob digest mismatch").param("expected", expectedHex)
                        .param("actual", actual);
        }
    }
}
