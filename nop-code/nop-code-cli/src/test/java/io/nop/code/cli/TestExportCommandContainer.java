package io.nop.code.cli;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.autotest.junit.JunitAutoTestCase;
import io.nop.code.api.dto.ExportOptions;
import io.nop.code.service.graph.ICodeIndexExporter;
import io.nop.code.service.impl.graph.CodeIndexExporter;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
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
 * Container test for the {@code export} command with the real exporter bean on a temporary H2
 * database, driven through the root command at argv level.
 *
 * <p>Snapshot mode stays at the default CHECKING and the snapshot directory is redirected to
 * {@code target/_cases}. The artifact root is configured on the exporter bean (the command layer
 * does not go through bootstrap, so {@code --artifact-root} cannot take effect here).
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestExportCommandContainer extends JunitAutoTestCase {
    @TempDir
    Path tempDir;

    @Inject
    ICodeIndexExporter exporter;

    @Override
    public File getCasesDir() {
        return new File(getTargetDir(), "_cases");
    }

    @Test
    @SuppressWarnings("unchecked")
    void exportSingleJsonSplitAndOutThroughArgv() throws IOException {
        Path dataDir = indexFixture("exp-c1");

        // ===== single JSON: shape, whitelist, determinism, direct-exporter equality =====
        CodeCliTestSupport.Result single = execute(dataDir, "export", "--index-id", "exp-c1");
        assertEquals(0, single.exit(), single.stderr());
        Map<String, Object> root = parse(single.stdout());
        assertEquals("nop-code-export", root.get("format"));
        assertEquals(1, ((Number) root.get("formatVersion")).intValue());
        assertEquals("exp-c1", root.get("indexId"));
        Set<String> expectedKeys = new LinkedHashSet<>(List.of("format", "formatVersion", "indexId"));
        expectedKeys.addAll(CodeIndexExporter.ALL_COLLECTIONS);
        assertEquals(expectedKeys, root.keySet());
        assertFalse(single.stdout().contains("exportedAt"), "payload must not contain timestamps");

        List<Map<String, Object>> symbols = (List<Map<String, Object>>) root.get("symbols");
        assertFalse(symbols.isEmpty());
        Map<String, Object> first = symbols.get(0);
        for (String required : List.of("id", "kind", "name", "filePath")) {
            assertTrue(first.containsKey(required), "symbol row must contain " + required);
        }
        for (String banned : List.of("modifiers", "rawReturnType", "rawFieldType", "extData")) {
            assertFalse(first.containsKey(banned), "banned field " + banned + " must not be exported");
        }

        CodeCliTestSupport.Result again = execute(dataDir, "export", "--index-id", "exp-c1");
        assertEquals(single.stdout(), again.stdout(), "same index exported twice must be byte-identical");
        String directSingleJson = exporter.exportIndex("exp-c1", new ExportOptions()).getSingleJson();
        assertEquals(directSingleJson + "\n", single.stdout(),
                "CLI stdout must be the direct exporter singleJson verbatim");

        CodeCliTestSupport.Result subset = execute(dataDir,
                "export", "--index-id", "exp-c1", "--collections", "symbols,calls");
        assertEquals(0, subset.exit(), subset.stderr());
        assertEquals(Set.of("format", "formatVersion", "indexId", "symbols", "calls"),
                parse(subset.stdout()).keySet());

        CodeCliTestSupport.Result empty = execute(dataDir,
                "export", "--index-id", "exp-c1", "--collections", "resourceDependencies");
        assertEquals(List.of(), parse(empty.stdout()).get("resourceDependencies"),
                "a requested empty collection must be []");

        // ===== split: receipt and byte equality with the direct exporter =====
        withExporterField(exporter, "artifactRoot", tempDir.resolve("artifacts-cli").toString(), () -> {
            CodeCliTestSupport.Result split = execute(dataDir, "export", "--index-id", "exp-c1",
                    "--split", "--collections", "symbols,resourceDependencies");
            assertEquals(0, split.exit(), split.stderr());
            Map<String, Object> receipt = parse(split.stdout());
            String artifactDir = (String) receipt.get("artifactDir");
            assertEquals(Path.of(artifactDir, "manifest.json").toString(), receipt.get("manifestPath"));

            ExportOptions options = new ExportOptions();
            options.setCollections(List.of("symbols", "resourceDependencies"));
            options.setSplit(true);
            // A separate artifact root keeps the timestamped directories distinct, so the
            // comparison below cannot pass by both writes landing in the same directory.
            Path directDir = withExporterField(exporter, "artifactRoot",
                    tempDir.resolve("artifacts-direct").toString(),
                    () -> Path.of(exporter.exportIndex("exp-c1", options).getArtifactDir()));

            String manifestText = readString(Path.of(artifactDir, "manifest.json"));
            assertEquals(readString(directDir.resolve("manifest.json")), manifestText,
                    "manifest must be byte-identical to the direct exporter output");
            for (String collection : List.of("symbols", "resourceDependencies")) {
                assertArrayEquals(readBytes(directDir.resolve(collection + ".ndjson")),
                        readBytes(Path.of(artifactDir, collection + ".ndjson")),
                        collection + ".ndjson must be byte-identical to the direct exporter output");
            }

            Map<String, Object> manifest = parse(manifestText);
            assertEquals(Set.of("format", "formatVersion", "indexId", "collections"), manifest.keySet());
            Map<String, Object> collections = (Map<String, Object>) manifest.get("collections");
            assertEquals(Set.of("symbols", "resourceDependencies"), collections.keySet());

            long symbolLines = nonBlankLines(Path.of(artifactDir, "symbols.ndjson"));
            assertEquals(((Number) ((Map<String, Object>) collections.get("symbols")).get("rows")).longValue(),
                    symbolLines, "manifest rows must match NDJSON non-blank lines");
            assertEquals(0, ((Number) ((Map<String, Object>) collections.get("resourceDependencies"))
                    .get("rows")).intValue());
            assertEquals(0, fileSize(Path.of(artifactDir, "resourceDependencies.ndjson")),
                    "zero-row collection must still write an empty file");
            assertFalse(manifestText.contains("timestamp"), "manifest must not contain timestamps");
            return null;
        });

        // ===== --out / --force =====
        Path outFile = tempDir.resolve("out/export.json");
        Files.createDirectories(outFile.getParent());
        CodeCliTestSupport.Result outResult = execute(dataDir,
                "export", "--index-id", "exp-c1", "--out", outFile.toString());
        assertEquals(0, outResult.exit(), outResult.stderr());
        Map<String, Object> outReceipt = parse(outResult.stdout());
        assertEquals(outFile.toAbsolutePath().normalize().toString(), outReceipt.get("path"));
        assertEquals(Files.size(outFile), ((Number) outReceipt.get("bytes")).longValue());
        assertEquals(single.stdout(), Files.readString(outFile) + "\n",
                "the file content must equal the stdout payload");

        CodeCliTestSupport.Result exists = execute(dataDir,
                "export", "--index-id", "exp-c1", "--out", outFile.toString());
        assertEquals(1, exists.exit());
        assertEquals("", exists.stdout());
        assertTrue(exists.stderr().contains("code=nop.err.code.cli.output-exists"), exists.stderr());

        CodeCliTestSupport.Result forced = execute(dataDir,
                "export", "--index-id", "exp-c1", "--out", outFile.toString(), "--force");
        assertEquals(0, forced.exit(), forced.stderr());

        // ===== failure paths =====
        CodeCliTestSupport.Result unknownCollection = execute(dataDir,
                "export", "--index-id", "exp-c1", "--collections", "nope");
        assertEquals(1, unknownCollection.exit());
        assertEquals("", unknownCollection.stdout());
        assertTrue(unknownCollection.stderr().contains("code=nop.err.code.export-unknown-collection"),
                unknownCollection.stderr());

        CodeCliTestSupport.Result unknownIndex = execute(dataDir, "export", "--index-id", "no-such-index");
        assertEquals(1, unknownIndex.exit());
        assertEquals("", unknownIndex.stdout());
        assertTrue(unknownIndex.stderr().contains("code=nop.err.code.index-not-found"), unknownIndex.stderr());
    }

    @Test
    @SuppressWarnings("unchecked")
    void debugAndSkipSemanticEdgesThroughArgv() throws IOException {
        Path dataDir = indexFixture("exp-dbg");

        CodeCliTestSupport.Result debug = execute(dataDir,
                "export", "--index-id", "exp-dbg", "--debug", "--collections", "files,symbols");
        assertEquals(0, debug.exit(), debug.stderr());
        Map<String, Object> debugRoot = parse(debug.stdout());
        Map<String, Object> fileRow = ((List<Map<String, Object>>) debugRoot.get("files")).get(0);
        for (String field : List.of("sourceCode", "imports", "lastModified", "fileSize")) {
            assertTrue(fileRow.containsKey(field), "debug files row must contain " + field);
        }
        Map<String, Object> symbolRow = ((List<Map<String, Object>>) debugRoot.get("symbols")).get(0);
        for (String field : List.of("modifiers", "rawReturnType", "rawFieldType", "extData")) {
            assertTrue(symbolRow.containsKey(field), "debug symbols row must contain " + field);
        }

        CodeCliTestSupport.Result plainCalls = execute(dataDir,
                "export", "--index-id", "exp-dbg", "--collections", "calls");
        CodeCliTestSupport.Result debugCalls = execute(dataDir,
                "export", "--index-id", "exp-dbg", "--debug", "--collections", "calls");
        List<Map<String, Object>> plainRows = (List<Map<String, Object>>) parse(plainCalls.stdout()).get("calls");
        List<Map<String, Object>> debugRows = (List<Map<String, Object>>) parse(debugCalls.stdout()).get("calls");
        assertEquals(plainRows.size(), debugRows.size());
        for (int i = 0; i < plainRows.size(); i++) {
            assertEquals(plainRows.get(i).keySet(), debugRows.get(i).keySet(),
                    "debug must not change other collections' row key set");
        }

        CodeCliTestSupport.Result semantic = execute(dataDir,
                "export", "--index-id", "exp-dbg", "--skip-semantic-edges", "--collections", "semanticEdges");
        assertEquals(0, semantic.exit(), semantic.stderr());
        assertFalse(parse(semantic.stdout()).containsKey("semanticEdges"),
                "skip-semantic-edges must omit the key, not emit an empty array");
    }

    @Test
    void singleJsonCapThroughArgv() throws IOException {
        Path dataDir = indexFixture("exp-cap");

        withExporterField(exporter, "singleJsonMaxBytes", 10L, () -> {
            CodeCliTestSupport.Result tooLarge = execute(dataDir, "export", "--index-id", "exp-cap");
            assertEquals(1, tooLarge.exit());
            assertEquals("", tooLarge.stdout());
            assertTrue(tooLarge.stderr().contains("code=nop.err.code.export-payload-too-large"),
                    tooLarge.stderr());
            assertTrue(tooLarge.stderr().contains("--split"), tooLarge.stderr());
            return null;
        });
    }

    @Test
    void moduleRootHasNoCasesDir() {
        File moduleRoot = new File(getTargetDir(), "..");
        assertFalse(new File(moduleRoot, "_cases").exists(),
                "snapshot cases must stay under target/_cases");
    }

    // ===== helpers =====

    private Path indexFixture(String indexId) throws IOException {
        Path project = CodeCliTestSupport.createJavaProject(tempDir.resolve("project"));
        Path dataDir = tempDir.resolve("data");
        CodeCliTestSupport.Result indexed = execute(dataDir,
                "index", "--project", project.toString(), "--index-id", indexId);
        assertEquals(0, indexed.exit(), indexed.stderr());
        return dataDir;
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

    private static long nonBlankLines(Path file) {
        try {
            return Files.readAllLines(file).stream().filter(line -> !line.isBlank()).count();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static long fileSize(Path file) {
        try {
            return Files.size(file);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
