package io.nop.artifactpatch.core.fixtures;

import io.nop.artifactpatch.core.ArtifactPatchException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Illegal fixture suite: every committed {@code bad/<CODE>__<name>} file must
 * be rejected with exactly the error code encoded in its filename. The
 * oversized-manifest (32 MiB) class is exercised by the parser size cap check
 * rather than a committed file.
 */
public class FixtureSuiteTest {
    @TempDir
    Path tmp;

    private List<Path> badFixtures() throws IOException {
        try (var s = Files.list(listRoot())) {
            List<Path> out = new ArrayList<>();
            s.filter(p -> p.getFileName().toString().matches("^[A-Z0-9-]+__.*"))
                    .forEach(out::add);
            return out;
        }
    }

    private Path listRoot() throws IOException {
        // copy committed fixtures to a temp dir so the suite also asserts
        // rejection leaves no dependency on test-resource ordering
        Path root = tmp.resolve("bad");
        Files.createDirectories(root);
        String dir = "/fixtures/bad";
        var url = FixtureSuiteTest.class.getResource(dir);
        if (url == null)
            throw new IllegalStateException("missing bad fixture directory");
        try {
            try (var walk = Files.walk(Path.of(url.toURI()))) {
                for (Path p : walk.filter(Files::isRegularFile).toList())
                    try (InputStream in = Files.newInputStream(p)) {
                        Files.copy(in, root.resolve(p.getFileName().toString()));
                    }
            }
        } catch (java.net.URISyntaxException e) {
            throw new IOException(e);
        }
        return root;
    }

    @Test
    void badFixtureRejectedWithDeclaredCode() throws IOException {
        List<Path> fixtures = badFixtures();
        assertTrue(fixtures.size() >= 15, "bad fixture suite must not shrink: " + fixtures.size());
        for (Path fixture : fixtures) {
            String name = fixture.getFileName().toString();
            String expected = name.substring(0, name.indexOf("__"));
            byte[] bytes = Files.readAllBytes(fixture);
            String lower = name.toLowerCase(java.util.Locale.ROOT);
            ArtifactPatchException e = assertThrows(ArtifactPatchException.class, () -> {
                if (lower.endsWith(".bin"))
                    io.nop.artifactpatch.core.json.CanonicalJson.parse(bytes);
                else
                    io.nop.artifactpatch.core.manifest.ManifestParser.parse(bytes);
            }, name);
            assertEquals(expected, e.getErrorCode(), name);
            assertTrue(e.getErrorCode().startsWith("NJP-"));
        }
    }
}
