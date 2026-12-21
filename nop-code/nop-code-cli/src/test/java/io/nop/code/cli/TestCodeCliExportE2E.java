package io.nop.code.cli;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.autotest.junit.JunitAutoTestCase;
import io.nop.code.api.dto.ExportOptions;
import io.nop.code.service.graph.ICodeIndexExporter;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.nop.code.cli.CodeCliTestSupport.execute;
import static io.nop.code.cli.CodeCliTestSupport.parse;
import static io.nop.code.cli.CodeCliTestSupport.withExporterField;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end export contract through the command layer: a real index built by the Phase 1
 * {@code index} command, then {@code export} in stdout / split / out modes, with every result
 * compared byte-for-byte against a direct {@link ICodeIndexExporter} call.
 *
 * <p>Snapshot mode stays at the default CHECKING with the snapshot directory redirected to
 * {@code target/_cases}; the artifact root is configured on the exporter bean because the command
 * layer does not go through bootstrap.
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestCodeCliExportE2E extends JunitAutoTestCase {
    private static final String INDEX_ID = "e2e-1";
    private static final List<String> REQUESTED = List.of("symbols", "calls");

    @TempDir
    Path tempDir;

    @Inject
    ICodeIndexExporter exporter;

    private Path dataDir;

    @Override
    public File getCasesDir() {
        return new File(getTargetDir(), "_cases");
    }

    @BeforeEach
    void buildIndex() throws IOException {
        dataDir = tempDir.resolve("data");
        Path project = CodeCliTestSupport.createJavaProject(tempDir.resolve("project"));
        CodeCliTestSupport.Result indexed = execute(dataDir,
                "index", "--project", project.toString(), "--index-id", INDEX_ID);
        assertEquals(0, indexed.exit(), indexed.stderr());
    }

    @Test
    @SuppressWarnings("unchecked")
    void singleJsonShape() {
        CodeCliTestSupport.Result result = execute(dataDir,
                "export", "--index-id", INDEX_ID, "--collections", "symbols,calls");

        assertEquals(0, result.exit(), result.stderr());
        assertEquals(1, result.stdout().lines().count(), result.stdout());
        Map<String, Object> root = parse(result.stdout());
        assertEquals(Set.of("format", "formatVersion", "indexId", "symbols", "calls"), root.keySet());
        assertEquals(1, ((Number) root.get("formatVersion")).intValue());
        assertEquals(INDEX_ID, root.get("indexId"));

        List<Map<String, Object>> symbols = (List<Map<String, Object>>) root.get("symbols");
        assertFalse(symbols.isEmpty(), "symbols must be non-empty for the fixture");
        assertTrue(root.get("calls") instanceof List, "calls must be a list");

        Map<String, Object> first = symbols.get(0);
        for (String required : List.of("id", "symbolId", "indexId", "symbolKey", "keyVersion", "kind", "name", "filePath")) {
            assertTrue(first.containsKey(required), "symbol row must contain " + required);
        }
        for (String banned : List.of("modifiers", "rawReturnType", "rawFieldType", "extData")) {
            assertFalse(first.containsKey(banned), "debug field " + banned + " must be absent");
        }
    }

    @Test
    void deterministicAndMatchesDirectExporter() {
        CodeCliTestSupport.Result first = execute(dataDir,
                "export", "--index-id", INDEX_ID, "--collections", "symbols,calls");
        CodeCliTestSupport.Result second = execute(dataDir,
                "export", "--index-id", INDEX_ID, "--collections", "symbols,calls");

        assertEquals(0, first.exit(), first.stderr());
        assertEquals(first.stdout(), second.stdout(), "two exports of the same index must be byte-identical");

        String directSingleJson = exporter.exportIndex(INDEX_ID, exportOptions()).getSingleJson();
        assertEquals(directSingleJson + "\n", first.stdout(), "CLI stdout must be the exporter document verbatim");
    }

    @Test
    @SuppressWarnings("unchecked")
    void splitMatchesDirectExporter() {
        withExporterField(exporter, "artifactRoot", tempDir.resolve("artifacts-cli").toString(), () -> {
            CodeCliTestSupport.Result cli = execute(dataDir,
                    "export", "--index-id", INDEX_ID, "--split", "--collections", "symbols,calls");
            assertEquals(0, cli.exit(), cli.stderr());
            Path cliDir = Path.of((String) parse(cli.stdout()).get("artifactDir"));

            ExportOptions options = exportOptions();
            options.setSplit(true);
            // A separate artifact root keeps the timestamped directories distinct, so the
            // comparison below cannot pass by both writes landing in the same directory.
            Path directDir = withExporterField(exporter, "artifactRoot",
                    tempDir.resolve("artifacts-direct").toString(),
                    () -> Path.of(exporter.exportIndex(INDEX_ID, options).getArtifactDir()));

            assertEquals(readString(directDir.resolve("manifest.json")), readString(cliDir.resolve("manifest.json")),
                    "manifest must be byte-identical to the direct exporter output");
            for (String collection : REQUESTED) {
                assertArrayEquals(readBytes(directDir.resolve(collection + ".ndjson")),
                        readBytes(cliDir.resolve(collection + ".ndjson")),
                        collection + ".ndjson must be byte-identical to the direct exporter output");
            }

            String manifestText = readString(cliDir.resolve("manifest.json"));
            Map<String, Object> manifest = parse(manifestText);
            assertEquals(Set.of("format", "formatVersion", "indexId", "collections"), manifest.keySet());
            Map<String, Object> collections = (Map<String, Object>) manifest.get("collections");
            assertEquals(Set.of("symbols", "calls"), collections.keySet());
            for (Map.Entry<String, Object> entry : collections.entrySet()) {
                Map<String, Object> info = (Map<String, Object>) entry.getValue();
                long lines = readLines(cliDir.resolve((String) info.get("file")));
                assertEquals(((Number) info.get("rows")).longValue(), lines,
                        "manifest rows must match NDJSON lines for " + entry.getKey());
            }
            assertFalse(manifestText.contains("timestamp"), "manifest must not contain timestamps");
            return null;
        });
    }

    @Test
    void failurePaths() throws IOException {
        Path outFile = tempDir.resolve("existing.json");
        Files.writeString(outFile, "existing");

        CodeCliTestSupport.Result exists = execute(dataDir,
                "export", "--index-id", INDEX_ID, "--out", outFile.toString());
        assertEquals(1, exists.exit());
        assertEquals("", exists.stdout());
        assertTrue(exists.stderr().contains("code=nop.err.code.cli.output-exists"), exists.stderr());

        CodeCliTestSupport.Result forced = execute(dataDir,
                "export", "--index-id", INDEX_ID, "--out", outFile.toString(), "--force");
        assertEquals(0, forced.exit(), forced.stderr());

        CodeCliTestSupport.Result unknownCollection = execute(dataDir,
                "export", "--index-id", INDEX_ID, "--collections", "nope");
        assertEquals(1, unknownCollection.exit());
        assertEquals("", unknownCollection.stdout());
        assertTrue(unknownCollection.stderr().contains("code=nop.err.code.export-unknown-collection"),
                unknownCollection.stderr());

        withExporterField(exporter, "singleJsonMaxBytes", 10L, () -> {
            CodeCliTestSupport.Result tooLarge = execute(dataDir, "export", "--index-id", INDEX_ID);
            assertEquals(1, tooLarge.exit());
            assertEquals("", tooLarge.stdout());
            assertTrue(tooLarge.stderr().contains("code=nop.err.code.export-payload-too-large"),
                    tooLarge.stderr());
            assertTrue(tooLarge.stderr().contains("--split"), tooLarge.stderr());
            return null;
        });

        CodeCliTestSupport.Result deleted = execute(dataDir, "index", "--delete", "--index-id", INDEX_ID);
        assertEquals(0, deleted.exit(), deleted.stderr());

        CodeCliTestSupport.Result missing = execute(dataDir, "export", "--index-id", INDEX_ID);
        assertEquals(1, missing.exit());
        assertEquals("", missing.stdout());
        assertTrue(missing.stderr().contains("code=nop.err.code.index-not-found"), missing.stderr());
    }

    // ===== helpers =====

    private static ExportOptions exportOptions() {
        ExportOptions options = new ExportOptions();
        options.setCollections(REQUESTED);
        return options;
    }

    private static String readString(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] readBytes(Path file) {
        try {
            return Files.readAllBytes(file);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static long readLines(Path file) {
        try {
            return Files.readAllLines(file).stream().filter(line -> !line.isBlank()).count();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
