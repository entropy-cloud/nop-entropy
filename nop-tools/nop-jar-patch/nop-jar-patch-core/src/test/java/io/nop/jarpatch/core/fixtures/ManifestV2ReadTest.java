package io.nop.jarpatch.core.fixtures;

import io.nop.jarpatch.core.JarPatchErrors;
import io.nop.jarpatch.core.JarPatchException;
import io.nop.jarpatch.core.manifest.ManifestParser;
import org.junit.jupiter.api.Test;

import java.io.InputStream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * formatVersion 2 read-side fixtures (design §4.6; plan 2669 Phase 1):
 * legal v2 manifests parse, legal v1 manifests keep parsing, and illegal v2
 * shapes fail closed with NJP-SCHEMA-INVALID. The writer stays v1.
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
        JarPatchException e = assertThrows(JarPatchException.class,
                () -> ManifestParser.parse(res("bad/NJP-SCHEMA-INVALID__v2-unknown-logical-model.json")));
        assertEquals(JarPatchErrors.SCHEMA_INVALID, e.getErrorCode());
    }

    @Test
    void v2DirIdAsLogicalModelRejected() throws Exception {
        JarPatchException e = assertThrows(JarPatchException.class,
                () -> ManifestParser.parse(res("bad/NJP-SCHEMA-INVALID__v2-dir-id-as-logical-model.json")));
        assertEquals(JarPatchErrors.SCHEMA_INVALID, e.getErrorCode());
    }

    @Test
    void v1KindDirRejected() throws Exception {
        JarPatchException e = assertThrows(JarPatchException.class,
                () -> ManifestParser.parse(res("bad/NJP-SCHEMA-INVALID__v1-kind-dir.json")));
        assertEquals(JarPatchErrors.SCHEMA_INVALID, e.getErrorCode());
    }

    @Test
    void v2OpMissingMethodRejected() throws Exception {
        JarPatchException e = assertThrows(JarPatchException.class,
                () -> ManifestParser.parse(res("bad/NJP-SCHEMA-INVALID__v2-op-missing-method.json")));
        assertEquals(JarPatchErrors.SCHEMA_INVALID, e.getErrorCode());
    }

    @Test
    void unsupportedVersionRejected() throws Exception {
        JarPatchException e = assertThrows(JarPatchException.class,
                () -> ManifestParser.parse(res("bad/NJP-SCHEMA-INVALID__bad-version.json")));
        assertEquals(JarPatchErrors.SCHEMA_INVALID, e.getErrorCode());
    }
}
