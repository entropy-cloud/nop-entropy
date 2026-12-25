package io.nop.artifactpatch.core.fixtures;

import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.manifest.ManifestParser;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * formatVersion 2 read-side fixtures (design §4.6; plan 2669 Phase 1):
 * legal v2 manifests parse, legal v1 manifests keep parsing, and illegal v2
 * shapes fail closed with NAP-SCHEMA-INVALID. Since plan 2670 Phase 2 the
 * writer emits formatVersion 2 under the new format name.
 */
public class ManifestV2ReadTest {
    private static byte[] res(String path) throws Exception {
        try (InputStream in = ManifestV2ReadTest.class
                .getResourceAsStream("/fixtures/" + path)) {
            if (in == null)
                throw new IllegalStateException("missing fixture: " + path);
            return in.readAllBytes();
        }
    }

    @Test
    void v1EmptyDiffStillParses() throws Exception {
        assertDoesNotThrow(() -> ManifestParser.parse(res("ok/empty-diff/manifest.json")));
    }

    @Test
    void v2EmptyDiffParses() throws Exception {
        assertDoesNotThrow(
                () -> ManifestParser.parse(res("ok/v2-empty-diff/manifest.json")));
    }

    @Test
    void v2DirAddParses() throws Exception {
        assertDoesNotThrow(() -> ManifestParser.parse(res("ok/v2-dir-add/manifest.json")));
    }

    @Test
    void v2UnknownLogicalModelRejected() throws Exception {
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class,
                () -> ManifestParser.parse(res("bad/NAP-SCHEMA-INVALID__v2-unknown-logical-model.json")));
        assertEquals(ArtifactPatchErrors.SCHEMA_INVALID, e.getErrorCode());
    }

    @Test
    void v2DirIdAsLogicalModelRejected() throws Exception {
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class,
                () -> ManifestParser.parse(res("bad/NAP-SCHEMA-INVALID__v2-dir-id-as-logical-model.json")));
        assertEquals(ArtifactPatchErrors.SCHEMA_INVALID, e.getErrorCode());
    }

    @Test
    void v1KindDirParses() {
        // plan 2669 Phase 2 sequencing adjudication: writer output stays
        // formatVersion 1, so kind dir must parse under v1 (the former
        // v1-kind-dir bad fixture is re-adjudicated as legal read input).
        String hex = "a".repeat(64);
        Map<String, Object> ref = new java.util.TreeMap<>(Map.of("raw", hex, "logical", hex));
        Map<String, Object> artifact = new java.util.TreeMap<>();
        artifact.put("id", "root");
        artifact.put("path", "app-dir");
        artifact.put("kind", "dir");
        artifact.put("baseLayout", "unknown");
        artifact.put("targetLayout", "unknown");
        artifact.put("parent", null);
        artifact.put("entryPath", null);
        artifact.put("base", ref);
        artifact.put("target", ref);
        artifact.put("ops", List.of());
        String setDigest = io.nop.artifactpatch.core.digest.LogicalDigester.setDigest(List.of(
                new io.nop.artifactpatch.core.digest.LogicalDigester.SetMember(
                        "root", "app-dir", "dir", "unknown", hex)));
        Map<String, Object> manifest = new java.util.TreeMap<>();
        manifest.put("format", "nop-jar-patch");
        manifest.put("formatVersion", 1L);
        manifest.put("digestAlgorithm", "sha256");
        manifest.put("logicalModel", "nop-jar-logical-v1");
        manifest.put("writerProfile", "nop-jar-splice-v1");
        manifest.put("artifacts", List.of(artifact));
        manifest.put("blobs", Map.of());
        manifest.put("baseSet", Map.of("count", 1L, "digest", setDigest));
        manifest.put("targetSet", Map.of("count", 1L, "digest", setDigest));
        assertDoesNotThrow(() -> io.nop.artifactpatch.core.manifest.ManifestParser.parse(manifest));
    }

    @Test
    void v2OpMissingMethodRejected() throws Exception {
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class,
                () -> ManifestParser.parse(res("bad/NAP-SCHEMA-INVALID__v2-op-missing-method.json")));
        assertEquals(ArtifactPatchErrors.SCHEMA_INVALID, e.getErrorCode());
    }

    @Test
    void unsupportedVersionRejected() throws Exception {
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class,
                () -> ManifestParser.parse(res("bad/NAP-SCHEMA-INVALID__bad-version.json")));
        assertEquals(ArtifactPatchErrors.SCHEMA_INVALID, e.getErrorCode());
    }
}
