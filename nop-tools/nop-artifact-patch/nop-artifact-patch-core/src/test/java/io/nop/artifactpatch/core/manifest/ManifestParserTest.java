package io.nop.artifactpatch.core.manifest;

import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.digest.LogicalDigester;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Builds a schema-valid minimal manifest (one unchanged root artifact) and
 * mutates it per invalid-fixture class; also verifies setDigest recomputation.
 */
public class ManifestParserTest {
    public static String hex(char fill) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 64; i++)
            sb.append(fill);
        return sb.toString();
    }

    /** Valid base manifest: unchanged root, plain layout both sides. */
    public static Map<String, Object> validManifest() {
        String logical = hex('a');
        String raw = hex('b');
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("format", PatchManifest.FORMAT);
        root.put("formatVersion", 1L);
        root.put("digestAlgorithm", PatchManifest.DIGEST_ALGORITHM);
        root.put("logicalModel", PatchManifest.LOGICAL_MODEL);
        root.put("writerProfile", "nop-jar-splice-v1");

        Map<String, Object> artifact = new TreeMap<>();
        artifact.put("id", "root");
        artifact.put("path", "app.jar");
        artifact.put("kind", "jar");
        artifact.put("baseLayout", "plain");
        artifact.put("targetLayout", "plain");
        artifact.put("parent", null);
        artifact.put("entryPath", null);
        artifact.put("base", ref(raw, logical));
        artifact.put("target", ref(raw, logical));
        artifact.put("ops", new ArrayList<>());

        List<Object> artifacts = new ArrayList<>();
        artifacts.add(artifact);
        root.put("artifacts", artifacts);
        root.put("blobs", new TreeMap<>());
        String setDigest = setDigestOf(List.of(member("root", "app.jar", logical)));
        root.put("baseSet", set(1, setDigest));
        root.put("targetSet", set(1, setDigest));
        return root;
    }

    private static LogicalDigester.SetMember member(String id, String path, String logical) {
        return new LogicalDigester.SetMember(id, path, "jar", "plain", logical);
    }

    public static String setDigestOf(List<LogicalDigester.SetMember> members) {
        return LogicalDigester.setDigest(members);
    }

    public static Map<String, Object> set(int count, String digest) {
        Map<String, Object> m = new TreeMap<>();
        m.put("count", (long) count);
        m.put("digest", digest);
        return m;
    }

    public static Map<String, Object> ref(String raw, String logical) {
        Map<String, Object> m = new TreeMap<>();
        m.put("raw", raw);
        m.put("logical", logical);
        return m;
    }

    public static byte[] bytes(Map<String, Object> manifest) {
        return io.nop.artifactpatch.core.json.CanonicalJson.write(manifest);
    }

    @Test
    void validUnchangedManifestAccepted() {
        assertDoesNotThrow(() -> ManifestParser.parse(bytes(validManifest())));
    }

    @Test
    void unknownTopLevelFieldRejected() {
        Map<String, Object> m = validManifest();
        m.put("suspicious", 1);
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class, () -> ManifestParser.parse(bytes(m)));
        assertEquals(ArtifactPatchErrors.SCHEMA_UNKNOWN_FIELD, e.getErrorCode());
    }

    @Test
    void rootExtensionFieldAccepted() {
        Map<String, Object> m = validManifest();
        m.put("x-vendor-note", "ok");
        assertDoesNotThrow(() -> ManifestParser.parse(bytes(m)));
    }

    @Test
    void badHexRejected() {
        Map<String, Object> m = validManifest();
        Map<String, Object> target = (Map<String, Object>) ((List<?>) m.get("artifacts")).get(0);
        ((Map<String, Object>) target.get("target")).put("raw", "ABC123");
        assertThrows(ArtifactPatchException.class, () -> ManifestParser.parse(bytes(m)));
    }

    @Test
    void emptyOpsWithChangedTargetRejected() {
        Map<String, Object> m = validManifest();
        Map<String, Object> artifact = ((List<Map<String, Object>>) (List<?>) m.get("artifacts")).get(0);
        Map<String, Object> target = new TreeMap<>((Map<String, Object>) artifact.get("target"));
        target.put("logical", hex('c'));
        artifact.put("target", target);
        // targetSet must still match or it fails first; recompute for the changed logical
        m.put("targetSet", set(1, setDigestOf(List.of(member("root", "app.jar", hex('c'))))));
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class, () -> ManifestParser.parse(bytes(m)));
        assertEquals(ArtifactPatchErrors.MANIFEST_INVARIANT, e.getErrorCode());
    }

    @Test
    void setDigestMismatchRejected() {
        Map<String, Object> m = validManifest();
        Map<String, Object> targetSet = new TreeMap<>((Map<String, Object>) m.get("targetSet"));
        targetSet.put("digest", hex('9'));
        m.put("targetSet", targetSet);
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class, () -> ManifestParser.parse(bytes(m)));
        assertEquals(ArtifactPatchErrors.MANIFEST_INVARIANT, e.getErrorCode());
    }

    @Test
    void blobOrphanAndMissingRejected() {
        Map<String, Object> m = validManifest();
        Map<String, Object> artifact = ((List<Map<String, Object>>) (List<?>) m.get("artifacts")).get(0);
        // give the root a replace op: needs base/target/layout change to satisfy invariant 7
        artifact.put("baseLayout", "plain");
        artifact.put("targetLayout", "unknown");
        artifact.put("base", ref(hex('1'), hex('2')));
        artifact.put("target", ref(hex('3'), hex('4')));
        Map<String, Object> op = new TreeMap<>();
        op.put("op", "replace");
        op.put("path", "a.txt");
        op.put("base", ref(hex('1'), hex('2')));
        op.put("target", ref(hex('3'), hex('4')));
        List<Object> ops = new ArrayList<>();
        ops.add(op);
        artifact.put("ops", ops);
        m.put("baseSet", set(1, setDigestOf(List.of(
                new LogicalDigester.SetMember("root", "app.jar", "jar", "plain", hex('2'))))));
        m.put("targetSet", set(1, setDigestOf(List.of(
                new LogicalDigester.SetMember("root", "app.jar", "jar", "unknown", hex('4'))))));
        // no blobs declared yet: carrier op target.raw must be present
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class, () -> ManifestParser.parse(bytes(m)));
        assertEquals(ArtifactPatchErrors.BLOB_MISSING, e.getErrorCode());
        // declare the referenced blob: manifest becomes valid
        Map<String, Object> blobs = new TreeMap<>();
        blobs.put(hex('3'), 5L);
        m.put("blobs", blobs);
        assertDoesNotThrow(() -> ManifestParser.parse(bytes(m)));
        // an extra unreferenced blob is an orphan
        blobs.put(hex('8'), 12L);
        e = assertThrows(ArtifactPatchException.class, () -> ManifestParser.parse(bytes(m)));
        assertEquals(ArtifactPatchErrors.BLOB_ORPHAN, e.getErrorCode());
    }

    @Test
    void replaceAllMustBeExclusive() {
        Map<String, Object> m = validManifest();
        Map<String, Object> artifact = ((List<Map<String, Object>>) (List<?>) m.get("artifacts")).get(0);
        artifact.put("targetLayout", "unknown");
        artifact.put("base", ref(hex('1'), hex('2')));
        artifact.put("target", ref(hex('3'), hex('4')));
        Map<String, Object> ra = new TreeMap<>();
        ra.put("op", "replace-all");
        ra.put("target", ref(hex('3'), hex('4')));
        Map<String, Object> extra = new TreeMap<>();
        extra.put("op", "add");
        extra.put("path", "z.txt");
        extra.put("target", ref(hex('5'), hex('5')));
        List<Object> ops = new ArrayList<>();
        ops.add(ra);
        ops.add(extra);
        artifact.put("ops", ops);
        m.put("baseSet", set(1, setDigestOf(List.of(
                new LogicalDigester.SetMember("root", "app.jar", "jar", "plain", hex('2'))))));
        m.put("targetSet", set(1, setDigestOf(List.of(
                new LogicalDigester.SetMember("root", "app.jar", "jar", "unknown", hex('4'))))));
        Map<String, Object> blobs = new TreeMap<>();
        blobs.put(hex('3'), 1L);
        blobs.put(hex('5'), 1L);
        m.put("blobs", blobs);
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class, () -> ManifestParser.parse(bytes(m)));
        assertEquals(ArtifactPatchErrors.MANIFEST_INVARIANT, e.getErrorCode());
    }

    @Test
    void pathCollisionAndReservedRejected() {
        Map<String, Object> m = validManifest();
        Map<String, Object> artifact = ((List<Map<String, Object>>) (List<?>) m.get("artifacts")).get(0);
        artifact.put("path", ".nop-artifact-patch/evil.jar");
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class, () -> ManifestParser.parse(bytes(m)));
        assertEquals(ArtifactPatchErrors.PATH_RESERVED, e.getErrorCode());
    }

    @Test
    void supportedVersionOnly() {
        Map<String, Object> m = validManifest();
        // formatVersion 2 is now READ-supported (plan 2669 Phase 1); the
        // unsupported-version rejection moves to version 3
        m.put("formatVersion", 3L);
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class, () -> ManifestParser.parse(bytes(m)));
        assertEquals(ArtifactPatchErrors.SCHEMA_INVALID, e.getErrorCode());
    }
}
