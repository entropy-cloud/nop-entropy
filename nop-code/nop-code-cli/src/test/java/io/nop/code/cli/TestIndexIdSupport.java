package io.nop.code.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * indexId contract (design §3.6): charset/length, Windows reserved names and the default derivation.
 */
class TestIndexIdSupport {

    @ParameterizedTest
    @ValueSource(strings = {"a", "A1", "code-0123456789abcdef", "my_index-2", "012345678901234567890123456789012345"})
    void validIds(String id) {
        assertTrue(IndexIdSupport.isValid(id), id);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "-start", "_start", "a.b", "a/b", "a\\b", "a b", "a:b", "con", "CON", "Nul",
            "COM1", "lpt9"})
    void invalidIds(String id) {
        assertFalse(IndexIdSupport.isValid(id), id);
    }

    @Test
    void nullAndOverlongAreInvalid() {
        assertFalse(IndexIdSupport.isValid(null));
        assertFalse(IndexIdSupport.isValid("a".repeat(IndexIdSupport.MAX_LENGTH + 1)));
        assertTrue(IndexIdSupport.isValid("a".repeat(IndexIdSupport.MAX_LENGTH)));
    }

    @Test
    void deriveMatchesSha256OfCanonicalPath() throws Exception {
        Path path = Path.of("/work/demo");
        byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest("/work/demo".getBytes(StandardCharsets.UTF_8));
        String expected = "code-" + HexFormat.of().formatHex(digest).substring(0, 16);

        assertEquals(expected, IndexIdSupport.derive(path));
        assertTrue(IndexIdSupport.isValid(expected));
        assertEquals(21, expected.length());
    }

    @Test
    void deriveIsStableForTheSameNormalizedPath() {
        // Callers pass a toRealPath()-normalized path (IndexCommand); normalization is their job.
        Path normalized = Path.of("/work/other/../demo").normalize();

        assertEquals(IndexIdSupport.derive(Path.of("/work/demo")), IndexIdSupport.derive(normalized));
        assertEquals(IndexIdSupport.derive(Path.of("/work/demo")), IndexIdSupport.derive(Path.of("/work/demo/")));
    }

    @Test
    void deriveDiffersPerPath() {
        assertNotEquals(IndexIdSupport.derive(Path.of("/work/a")), IndexIdSupport.derive(Path.of("/work/b")));
    }

    @Test
    void canonicalPathUsesForwardSlashesWithoutTrailingSeparator() {
        assertEquals("C:/work/demo", IndexIdSupport.canonicalPath(Path.of("C:\\work\\demo\\")));
        assertEquals("/", IndexIdSupport.canonicalPath(Path.of("/")));
    }
}
