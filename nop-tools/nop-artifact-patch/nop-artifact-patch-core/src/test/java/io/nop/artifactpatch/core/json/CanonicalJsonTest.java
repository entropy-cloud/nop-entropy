package io.nop.artifactpatch.core.json;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CanonicalJsonTest {
    @Test
    void keysSortedByUtf8BytesAndCompact() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("zeta", 1);
        m.put("alpha", 2);
        m.put("Ömega", 3); // U+00D6 sorts before 'z' in UTF-8 bytes? 'Ã' = 0xC3 0x96 > 'a'
        byte[] out = CanonicalJson.write(m);
        // byte order: "alpha"(0x61..) < "zeta"(0x7a..) < "Ömega"(0xc3..)
        assertEquals("{\"alpha\":2,\"zeta\":1,\"Ömega\":3}",
                new String(out, StandardCharsets.UTF_8));
    }

    @Test
    void controlCharsShortestEscapeLowercaseHex() {
        byte[] out = CanonicalJson.write("a\u0001b\n\"x\"\t\\");
        assertEquals("\"a\\" + "u0001b\\n\\\"x\\\"\\t\\\\\"",
                new String(out, StandardCharsets.UTF_8));
    }

    @Test
    void nonAsciiRawNoUnicodeEscape() {
        byte[] out = CanonicalJson.write("中文");
        assertArrayEquals("\"中文\"".getBytes(StandardCharsets.UTF_8), out);
    }

    @Test
    void roundTripStructure() {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("n", -9223372036854775808L);
        root.put("list", java.util.Arrays.asList(Boolean.TRUE, null, "x"));
        byte[] bytes = CanonicalJson.write(root);
        Object back = CanonicalJson.parse(bytes);
        assertEquals(root, back);
    }

    @Test
    void duplicateKeyRejected() {
        assertThrows(io.nop.artifactpatch.core.ArtifactPatchException.class,
                () -> CanonicalJson.parse("{\"a\":1,\"a\":2}".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void floatsAndExponentsRejected() {
        for (String bad : new String[]{"{\"a\":1.5}", "{\"a\":1e3}", "{\"a\":-0.0}"})
            assertThrows(io.nop.artifactpatch.core.ArtifactPatchException.class,
                    () -> CanonicalJson.parse(bad.getBytes(StandardCharsets.UTF_8)), bad);
    }

    @Test
    void integerOverflowRejected() {
        assertThrows(io.nop.artifactpatch.core.ArtifactPatchException.class,
                () -> CanonicalJson.parse("{\"a\":9223372036854775808}".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void trailingContentRejected() {
        assertThrows(io.nop.artifactpatch.core.ArtifactPatchException.class,
                () -> CanonicalJson.parse("{} x".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void invalidUtf8Rejected() {
        assertThrows(io.nop.artifactpatch.core.ArtifactPatchException.class,
                () -> CanonicalJson.parse(new byte[]{'"', (byte) 0xff, '"'}));
    }

    @Test
    void depthBudgetEnforced() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 70; i++)
            sb.append('[');
        for (int i = 0; i < 70; i++)
            sb.append(']');
        assertThrows(io.nop.artifactpatch.core.ArtifactPatchException.class,
                () -> CanonicalJson.parse(sb.toString().getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void unpairedSurrogateRejected() {
        byte[] raw = new byte[]{'"', (byte) 0xed, (byte) 0xa0, (byte) 0x80, '"'}; // lone high surrogate in CESU-ish bytes
        // Note: those bytes are invalid UTF-8 for a scalar value, reported as malformed by the decoder
        assertThrows(io.nop.artifactpatch.core.ArtifactPatchException.class, () -> CanonicalJson.parse(raw));
    }
}
