package io.nop.artifactpatch.core.wave3;

import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.creator.PatchCreator;
import io.nop.artifactpatch.core.layout.IndexNormalizer;
import io.nop.artifactpatch.core.layout.IndexNormalizer;
import io.nop.artifactpatch.core.layout.SpringBootLayouts;
import io.nop.artifactpatch.core.scanner.ContainerView;
import io.nop.artifactpatch.core.scanner.EntryRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Wave 3 phase 1/3/4 unit tests: layout fail-closed, idx normalization, strip. */
class Wave3LayoutAndIndexTest {
    static EntryRecord file(String path, String contentHex) {
        // logical/raw filled with distinct synthetic hex so lookups are by name only
        return new EntryRecord(path, false, contentHex, contentHex, 10, 10, 8);
    }

    private static String hex(char c) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 64; i++)
            sb.append(c);
        return sb.toString();
    }

    private static ContainerView view(List<EntryRecord> entries) {
        return new ContainerView(entries, hex('f'), 1000, null);
    }

    private static Map<String, String> attrs(String... kv) {
        Map<String, String> m = new HashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2)
            m.put(kv[i], kv[i + 1]);
        return m;
    }

    @Test
    void unknownLayoutFailsClosed() {
        // boot version declared but neither BOOT-INF nor WEB-INF roots present
        ContainerView v = view(List.of(file("META-INF/MANIFEST.MF", hex('1'))));
        var attrs = attrs(SpringBootLayouts.ATTR_VERSION, "4.1.1");
        assertEquals(SpringBootLayouts.UNKNOWN, SpringBootLayouts.detect(v, attrs));
        assertThrows(ArtifactPatchException.class,
                () -> SpringBootLayouts.validate(SpringBootLayouts.UNKNOWN, v, attrs, false));
    }

    @Test
    void warWithLayersIdxRejected() {
        List<EntryRecord> entries = List.of(
                file("WEB-INF/classes/", hex('1')),
                file("WEB-INF/lib/x.jar", hex('2')),
                file(SpringBootLayouts.LAYERS_IDX, hex('3')));
        ContainerView v = view(entries);
        var attrs = attrs(SpringBootLayouts.ATTR_VERSION, "4.1.1");
        assertEquals(SpringBootLayouts.BOOT_WAR, SpringBootLayouts.detect(v, attrs));
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class,
                () -> SpringBootLayouts.validate(SpringBootLayouts.BOOT_WAR, v, attrs, false));
        assertEquals(ArtifactPatchErrors.LAYOUT_INVALID, e.getErrorCode());
    }

    @Test
    void jarWithValidIdxPasses() {
        List<EntryRecord> entries = List.of(
                file("META-INF/MANIFEST.MF", hex('1')),
                file("BOOT-INF/classes/", hex('1')),
                file("BOOT-INF/lib/a.jar", hex('2')),
                file("BOOT-INF/lib/b.jar", hex('3')),
                file(SpringBootLayouts.CLASSPATH_IDX, "- \"BOOT-INF/lib/a.jar\"\n- \"BOOT-INF/lib/b.jar\"\n"),
                file(SpringBootLayouts.LAYERS_IDX, "- \"dependencies\":\n  - \"BOOT-INF/lib/\"\n- \"application\":\n  - \"BOOT-INF/classes/\"\n"));
        ContainerView v = view(entries);
        var attrs = attrs(SpringBootLayouts.ATTR_VERSION, "4.1.1");
        assertEquals(SpringBootLayouts.BOOT_JAR, SpringBootLayouts.detect(v, attrs));
        assertDoesNotThrow(() -> SpringBootLayouts.validate(
                SpringBootLayouts.BOOT_JAR, v, attrs, false));
    }

    @Test
    void classpathIdxWithForeignEntryRejected() {
        List<EntryRecord> entries = List.of(
                file("BOOT-INF/classes/", hex('1')),
                file("BOOT-INF/lib/a.jar", hex('2')),
                file(SpringBootLayouts.CLASSPATH_IDX, "- \"other-root/x.jar\"\n"));
        ContainerView v = view(entries);
        var attrs = attrs(SpringBootLayouts.ATTR_VERSION, "4.1.1");
        // synthetic views carry no readable bytes: full-path validate degrades the
        // content check to a warning; the text-level validator is the assertion
        List<String> warnings = new ArrayList<>();
        assertDoesNotThrow(() -> SpringBootLayouts.validate(
                SpringBootLayouts.BOOT_JAR, v, attrs, false));
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class,
                () -> SpringBootLayouts.validateClasspathIndex(v,
                        "- \"other-root/x.jar\"\n", "BOOT-INF/lib", warnings));
        assertEquals(ArtifactPatchErrors.LAYOUT_INVALID, e.getErrorCode());
    }

    @Test
    void classpathSlotInheritanceByCoordinate() {
        // old: a.jar,b.jar(=snake); final: a.jar,c.jar(snake successor) → c inherits b's slot
        String oldIdx = "- \"BOOT-INF/lib/a.jar\"\n- \"BOOT-INF/lib/b.jar\"\n";
        var coords = new HashMap<String, IndexNormalizer.Coordinate>();
        coords.put("BOOT-INF/lib/a.jar", new IndexNormalizer.Coordinate("g", "a", ""));
        coords.put("BOOT-INF/lib/c.jar", new IndexNormalizer.Coordinate("g", "snake", ""));
        CoordinateLookup lookup = new CoordinateLookup(coords);
        // vacated coordinate map is built from old list by the caller — emulate:
        var vacatedCoords = new HashMap<String, IndexNormalizer.Coordinate>();
        vacatedCoords.put("BOOT-INF/lib/b.jar", new IndexNormalizer.Coordinate("g", "snake", ""));
        String result = IndexNormalizer.rebuildClasspathIndexWithVacated(oldIdx,
                List.of("BOOT-INF/lib/a.jar", "BOOT-INF/lib/c.jar"), lookup, vacatedCoords);
        List<String> out = SpringBootLayouts.parseQuotedLines(result, "cp");
        assertEquals(2, out.size());
        assertEquals("BOOT-INF/lib/a.jar", out.get(0));
        assertEquals("BOOT-INF/lib/c.jar", out.get(1)); // inherited slot position
    }

    @Test
    void classpathAmbiguousRejected() {
        String oldIdx = "- \"BOOT-INF/lib/a.jar\"\n- \"BOOT-INF/lib/b.jar\"\n- \"BOOT-INF/lib/c.jar\"\n";
        var vacatedCoords = new HashMap<String, IndexNormalizer.Coordinate>();
        vacatedCoords.put("BOOT-INF/lib/a.jar", new IndexNormalizer.Coordinate("g", "snake", ""));
        vacatedCoords.put("BOOT-INF/lib/b.jar", new IndexNormalizer.Coordinate("g", "snake", ""));
        var lookup = new CoordinateLookup(java.util.Map.of());
        var additions = List.of("BOOT-INF/lib/snake-new.jar");
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class,
                () -> IndexNormalizer.rebuildClasspathIndexWithVacated(oldIdx, additions,
                        lookup, vacatedCoords));
        assertEquals(ArtifactPatchErrors.CLASSPATH_AMBIGUOUS, e.getErrorCode());
    }

    @Test
    void layersStaleExplicitFileDropped() {
        String old = "- \"dependencies\":\n  - \"BOOT-INF/lib/\"\n- \"application\":\n"
                + "  - \"BOOT-INF/classes/\"\n  - \"BOOT-INF/lib/gone.jar\"\n";
        String rewritten = IndexNormalizer.rewriteLayersIndex(old, p -> !p.endsWith("gone.jar"));
        assertFalse(rewritten.contains("gone.jar"));
        assertTrue(rewritten.contains("BOOT-INF/lib/"));
    }

    @Test
    void stripSignaturesRemovesFilesAndDigestSections() throws Exception {
        Path jar = tmp.resolve("signed.jar");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(jar))) {
            ZipEntry manifest = new ZipEntry("META-INF/MANIFEST.MF");
            manifest.setTime(1000L);
            zos.putNextEntry(manifest);
            zos.write(("Manifest-Version: 1.0\r\n\r\n"
                    + "Name: a.txt\r\nSHA-256-Digest: abc\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            ZipEntry sf = new ZipEntry("META-INF/KEY.SF");
            sf.setTime(1000L);
            zos.putNextEntry(sf);
            zos.write("Signature-Version: 1.0".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            ZipEntry txt = new ZipEntry("a.txt");
            txt.setTime(1000L);
            zos.putNextEntry(txt);
            zos.write("hello".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        var stripped = PatchCreator.stripSignatures(jar);
        assertEquals(1, stripped.count());
        try (ZipFile zf = new java.util.zip.ZipFile(stripped.path().toFile())) {
            org.junit.jupiter.api.Assertions.assertNull(zf.getEntry("META-INF/KEY.SF"));
            String manifest = new String(zf.getInputStream(
                    zf.getEntry("META-INF/MANIFEST.MF")).readAllBytes(), StandardCharsets.UTF_8);
            org.junit.jupiter.api.Assertions.assertFalse(manifest.contains("SHA-256-Digest"));
            assertTrue(manifest.contains("Manifest-Version: 1.0"));
        }
    }

    private static final class CoordinateLookup
            implements java.util.function.Function<String, IndexNormalizer.Coordinate> {
        private final Map<String, IndexNormalizer.Coordinate> map;

        CoordinateLookup(Map<String, IndexNormalizer.Coordinate> map) {
            this.map = map;
        }

        @Override
        public IndexNormalizer.Coordinate apply(String s) {
            return map.get(s);
        }
    }

    @TempDir
    Path tmp;
}
