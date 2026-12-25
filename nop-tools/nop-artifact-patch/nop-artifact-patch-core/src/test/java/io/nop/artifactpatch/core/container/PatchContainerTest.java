package io.nop.artifactpatch.core.container;

import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.digest.LogicalDigester;
import io.nop.artifactpatch.core.manifest.ManifestParserTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PatchContainerTest {
    @TempDir
    Path tmp;

    private byte[] blob() {
        return "payload-bytes-for-blob".getBytes(StandardCharsets.UTF_8);
    }

    /** Manifest (unchanged root) rewritten to carry the real payload blob via a replace op. */
    private Map<String, Object> manifestWithBlob(String blobHex, long size) {
        Map<String, Object> m = ManifestParserTest.validManifest();
        Map<String, Object> artifact = ((List<Map<String, Object>>) (List<?>) m.get("artifacts")).get(0);
        artifact.put("baseLayout", "plain");
        artifact.put("targetLayout", "unknown");
        artifact.put("base", ManifestParserTest.ref(hex('1'), hex('2')));
        // target.raw is the real blob digest; logical stays the declared content digest
        artifact.put("target", ManifestParserTest.ref(blobHex, hex('4')));
        Map<String, Object> op = new TreeMap<>();
        op.put("op", "replace");
        op.put("path", "a.txt");
        op.put("base", ManifestParserTest.ref(hex('1'), hex('2')));
        op.put("target", ManifestParserTest.ref(blobHex, hex('4')));
        List<Object> ops = new ArrayList<>();
        ops.add(op);
        artifact.put("ops", ops);
        m.put("baseSet", ManifestParserTest.set(1, ManifestParserTest.setDigestOf(List.of(
                new LogicalDigester.SetMember("root", "app.jar", "jar", "plain", hex('2'))))));
        m.put("targetSet", ManifestParserTest.set(1, ManifestParserTest.setDigestOf(List.of(
                new LogicalDigester.SetMember("root", "app.jar", "jar", "unknown", hex('4'))))));
        Map<String, Object> blobs = new TreeMap<>();
        blobs.put(blobHex, size);
        m.put("blobs", blobs);
        return m;
    }

    private String hex(char c) {
        return ManifestParserTest.hex(c);
    }

    @Test
    void writeThenReadRoundTripAndDeterminism() throws Exception {
        byte[] payload = blob();
        String blobHex = sha(payload);
        byte[] manifestBytes = ManifestParserTest.bytes(
                manifestWithBlob(blobHex, payload.length));
        PatchContainerWriter w = new PatchContainerWriter();
        byte[] njp1 = w.write(manifestBytes, null, Map.of(blobHex, payload));
        byte[] njp2 = w.write(manifestBytes, null, Map.of(blobHex, payload));
        assertArrayEquals(njp1, njp2); // deterministic output

        Path njpFile = tmp.resolve("ok.nap");
        Files.write(njpFile, njp1);
        ArtifactPatchContainerReader.PatchContainer c = new ArtifactPatchContainerReader().read(njpFile);
        assertArrayEquals(manifestBytes, c.manifestBytes());
        assertArrayEquals(payload, c.blobs().get(blobHex));
        assertEquals(1, c.manifest().blobs().size());
    }

    @Test
    void blobIntegrityEnforcedAtBothSides() throws Exception {
        byte[] payload = blob();
        String blobHex = sha(payload);
        byte[] manifestBytes = ManifestParserTest.bytes(
                manifestWithBlob(blobHex, payload.length));
        PatchContainerWriter w = new PatchContainerWriter();
        // writer refuses to address wrong bytes: digest mismatch at write time
        assertThrows(ArtifactPatchException.class,
                () -> w.write(manifestBytes, null, Map.of(blobHex, "tampered".getBytes())));
        // reader refuses a declared size that differs from actual bytes
        byte[] wrongSizeManifest = ManifestParserTest.bytes(
                manifestWithBlob(blobHex, payload.length + 1));
        Path p = tmp.resolve("bad-size.nap");
        Files.write(p, w.write(wrongSizeManifest, null, Map.of(blobHex, payload)));
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class,
                () -> new ArtifactPatchContainerReader().read(p));
        assertEquals(ArtifactPatchErrors.BLOB_SIZE_MISMATCH, e.getErrorCode());
    }

    private static String sha(byte[] data) {
        return LogicalDigester.bytesToHex(LogicalDigester.sha256().digest(data));
    }
}
