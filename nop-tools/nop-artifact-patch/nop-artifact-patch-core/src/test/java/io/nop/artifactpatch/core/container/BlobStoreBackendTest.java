package io.nop.artifactpatch.core.container;

import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.digest.LogicalDigester;
import io.nop.artifactpatch.core.manifest.ManifestParserTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * BlobStore backend contract (design §7.11, plan 2669 Phase 6): the staging
 * write backend stores blobs as content-addressed files; the container read
 * backend streams blobs out of the patch {@code ZipFile} with lazy SHA-256
 * verification at first open; unreferenced metadata is still rejected per the
 * manifest rules.
 */
class BlobStoreBackendTest {
    @TempDir
    Path tmp;

    private static byte[] payload() {
        return "payload-bytes-for-blob-store-backend-test".getBytes(StandardCharsets.UTF_8);
    }

    private static String sha(byte[] data) {
        return LogicalDigester.bytesToHex(LogicalDigester.sha256().digest(data));
    }

    private static Map<String, Object> manifestWithBlob(String blobHex, long size) {
        Map<String, Object> m = ManifestParserTest.validManifest();
        Map<String, Object> artifact = ((List<Map<String, Object>>) (List<?>) m
                .get("artifacts")).get(0);
        artifact.put("baseLayout", "plain");
        artifact.put("targetLayout", "unknown");
        artifact.put("base", ManifestParserTest.ref(ManifestParserTest.hex('1'),
                ManifestParserTest.hex('2')));
        artifact.put("target", ManifestParserTest.ref(blobHex, ManifestParserTest.hex('4')));
        Map<String, Object> op = new TreeMap<>();
        op.put("op", "replace");
        op.put("path", "a.txt");
        op.put("base", ManifestParserTest.ref(ManifestParserTest.hex('1'),
                ManifestParserTest.hex('2')));
        op.put("target", ManifestParserTest.ref(blobHex, ManifestParserTest.hex('4')));
        List<Object> ops = new ArrayList<>();
        ops.add(op);
        artifact.put("ops", ops);
        m.put("baseSet", ManifestParserTest.set(1, ManifestParserTest.setDigestOf(List.of(
                new LogicalDigester.SetMember("root", "app.jar", "jar", "plain",
                        ManifestParserTest.hex('2'))))));
        m.put("targetSet", ManifestParserTest.set(1, ManifestParserTest.setDigestOf(List.of(
                new LogicalDigester.SetMember("root", "app.jar", "jar", "unknown",
                        ManifestParserTest.hex('4'))))));
        Map<String, Object> blobs = new TreeMap<>();
        blobs.put(blobHex, size);
        m.put("blobs", blobs);
        return m;
    }

    // ---- write backend: content-addressed staging directory ----

    @Test
    void stagingStorePutsStreamsAndAnswersByDigest() throws Exception {
        byte[] data = payload();
        String digest = sha(data);
        try (StagingBlobStore store = new StagingBlobStore(
                tmp.resolve("stage"))) {
            assertFalse(store.exists(digest));
            store.put(digest, new ByteArrayInputStream(data));
            assertTrue(store.exists(digest));
            assertEquals(data.length, store.size(digest));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            store.copyTo(digest, out);
            assertArrayEquals(data, out.toByteArray());
            try (var in = store.openStream(digest)) {
                assertArrayEquals(data, in.readAllBytes()); // test-side convenience
            }
            // digest mismatch is refused and nothing is registered
            assertThrows(ArtifactPatchException.class,
                    () -> store.put(sha("other".getBytes()),
                            new ByteArrayInputStream(data)));
            assertFalse(store.exists(sha("other".getBytes())));
            // staged blob lives as a file in the content-addressed layout
            assertTrue(Files.isRegularFile(
                    tmp.resolve("stage").resolve(digest.substring(0, 2)).resolve(digest)));
        }
    }

    @Test
    void stagingStoreMissingDigestFailsClosed() throws Exception {
        try (StagingBlobStore store = new StagingBlobStore(tmp.resolve("stage2"))) {
            String absent = sha("absent".getBytes());
            assertFalse(store.exists(absent));
            assertThrows(ArtifactPatchException.class, () -> store.size(absent));
            assertThrows(ArtifactPatchException.class, () -> store.openStream(absent));
        }
    }

    // ---- read backend: patch container ZipFile with lazy verification ----

    private Path writeContainer(String blobHex, byte[] blobBytes) throws Exception {
        byte[] manifestBytes = ManifestParserTest.bytes(
                manifestWithBlob(blobHex, blobBytes.length));
        Path njp = tmp.resolve(blobHex.substring(0, 6) + ".njp");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(njp),
                StandardCharsets.UTF_8)) {
            ZipEntry m = new ZipEntry(ArtifactPatchContainerReader.MANIFEST_ENTRY);
            m.setMethod(ZipEntry.STORED);
            m.setSize(manifestBytes.length);
            java.util.zip.CRC32 crc = new java.util.zip.CRC32();
            crc.update(manifestBytes);
            m.setCrc(crc.getValue());
            zos.putNextEntry(m);
            zos.write(manifestBytes);
            zos.closeEntry();
            ZipEntry b = new ZipEntry(ArtifactPatchContainerReader.BLOB_PREFIX
                    + blobHex.substring(0, 2) + "/" + blobHex);
            zos.putNextEntry(b);
            zos.write(blobBytes);
            zos.closeEntry();
        }
        return njp;
    }

    @Test
    void zipBackendStreamsBlobsAndVerifiesLazilyOnOpen() throws Exception {
        byte[] data = payload();
        String digest = sha(data);
        Path njp = writeContainer(digest, data);
        try (ArtifactPatchContainerReader.PatchContainer c =
                new ArtifactPatchContainerReader().read(njp)) {
            BlobStore store = c.blobStore();
            assertTrue(store.verifyOnOpen());
            assertTrue(store.exists(digest));
            assertEquals(data.length, store.size(digest));
            assertEquals(1, store.digests().size());
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            store.copyTo(digest, out);
            assertArrayEquals(data, out.toByteArray());
            // re-openable streams
            try (var in = store.openStream(digest)) {
                assertArrayEquals(data, in.readAllBytes());
            }
            // lazy view loads the same bytes one blob at a time
            assertArrayEquals(data, c.blobs().get(digest));
            assertTrue(c.blobs().containsKey(digest));
        }
    }

    @Test
    void corruptedBlobFailsAtFirstOpenWithDigestMismatch() throws Exception {
        byte[] data = payload();
        String digest = sha(data);
        byte[] tampered = "tampered-payload-not-matching-digest-at-all".getBytes(
                StandardCharsets.UTF_8);
        Path njp = writeContainer(digest, tampered);
        // read succeeds structurally; the corruption surfaces at first open
        ArtifactPatchContainerReader.PatchContainer c = new ArtifactPatchContainerReader().read(njp);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ArtifactPatchException e = assertThrows(ArtifactPatchException.class,
                    () -> c.blobStore().copyTo(digest, out));
            assertEquals(ArtifactPatchErrors.BLOB_DIGEST_MISMATCH, e.getErrorCode());
            // size-mismatch declared in the manifest still fails eagerly at read
            byte[] wrongSizeManifest = ManifestParserTest.bytes(
                    manifestWithBlob(digest, data.length + 1));
            Path bad = tmp.resolve("bad-size.njp");
            try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(bad),
                    StandardCharsets.UTF_8)) {
                ZipEntry m = new ZipEntry(ArtifactPatchContainerReader.MANIFEST_ENTRY);
                m.setMethod(ZipEntry.STORED);
                m.setSize(wrongSizeManifest.length);
                java.util.zip.CRC32 crc = new java.util.zip.CRC32();
                crc.update(wrongSizeManifest);
                m.setCrc(crc.getValue());
                zos.putNextEntry(m);
                zos.write(wrongSizeManifest);
                zos.closeEntry();
                ZipEntry b = new ZipEntry(ArtifactPatchContainerReader.BLOB_PREFIX
                        + digest.substring(0, 2) + "/" + digest);
                zos.putNextEntry(b);
                zos.write(data);
                zos.closeEntry();
            }
            ArtifactPatchException e2 = assertThrows(ArtifactPatchException.class,
                    () -> new ArtifactPatchContainerReader().read(bad));
            assertEquals(ArtifactPatchErrors.BLOB_SIZE_MISMATCH, e2.getErrorCode());
        } finally {
            c.close();
        }
    }

    @Test
    void unreferencedBlobEntryStillRejectedAtRead() throws Exception {
        byte[] data = payload();
        String digest = sha(data);
        byte[] manifestBytes = ManifestParserTest.bytes(
                manifestWithBlob(digest, data.length));
        // container carries an extra blob not declared in the manifest
        String orphan = sha("orphan".getBytes());
        Path njp = tmp.resolve("orphan.njp");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(njp),
                StandardCharsets.UTF_8)) {
            ZipEntry m = new ZipEntry(ArtifactPatchContainerReader.MANIFEST_ENTRY);
            m.setMethod(ZipEntry.STORED);
            m.setSize(manifestBytes.length);
            java.util.zip.CRC32 crc = new java.util.zip.CRC32();
            crc.update(manifestBytes);
            m.setCrc(crc.getValue());
            zos.putNextEntry(m);
            zos.write(manifestBytes);
            zos.closeEntry();
            for (String d : List.of(digest, orphan)) {
                ZipEntry b = new ZipEntry(ArtifactPatchContainerReader.BLOB_PREFIX
                        + d.substring(0, 2) + "/" + d);
                zos.putNextEntry(b);
                zos.write(d.equals(digest) ? data : "orphan".getBytes());
                zos.closeEntry();
            }
        }
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class,
                () -> new ArtifactPatchContainerReader().read(njp));
        assertEquals(ArtifactPatchErrors.BLOB_ORPHAN, e.getErrorCode());
    }

    @Test
    void missingManifestBlobStillRejectedAtRead() throws Exception {
        byte[] data = payload();
        String digest = sha(data);
        byte[] manifestBytes = ManifestParserTest.bytes(
                manifestWithBlob(digest, data.length));
        Path njp = tmp.resolve("missing.njp");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(njp),
                StandardCharsets.UTF_8)) {
            ZipEntry m = new ZipEntry(ArtifactPatchContainerReader.MANIFEST_ENTRY);
            m.setMethod(ZipEntry.STORED);
            m.setSize(manifestBytes.length);
            java.util.zip.CRC32 crc = new java.util.zip.CRC32();
            crc.update(manifestBytes);
            m.setCrc(crc.getValue());
            zos.putNextEntry(m);
            zos.write(manifestBytes);
            zos.closeEntry();
            // no blob entry written
        }
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class,
                () -> new ArtifactPatchContainerReader().read(njp));
        assertEquals(ArtifactPatchErrors.BLOB_MISSING, e.getErrorCode());
    }
}
