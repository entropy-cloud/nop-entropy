package io.nop.code.cli;

import io.nop.api.core.exceptions.NopException;
import io.nop.code.api.dto.ExportResultDTO;
import io.nop.core.lang.json.JsonTool;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import picocli.CommandLine;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static io.nop.code.service.NopCodeErrors.ERR_CODE_EXPORT_PAYLOAD_TOO_LARGE;
import static io.nop.code.service.NopCodeErrors.ERR_CODE_EXPORT_UNKNOWN_COLLECTION;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code export} command behaviour through the real root command (argv level), with fake service and
 * exporter injected into the subcommand instance. No container is started.
 */
class TestExportCommand {
    @TempDir
    Path tempDir;

    private final CliTestSupport support = new CliTestSupport();
    private final FakeCodeIndexService service = new FakeCodeIndexService();
    private final FakeCodeIndexExporter exporter = new FakeCodeIndexExporter();

    @BeforeEach
    void setUp() {
        support.saveProperties();
        service.indexIds = new ArrayList<>(List.of("idx"));
        exporter.result = singleJsonResult("{\"format\":\"nop-code-export\",\"formatVersion\":1,\"indexId\":\"idx\"}");
    }

    @AfterEach
    void tearDown() {
        support.restoreProperties();
    }

    // ===== stdout passthrough =====

    @Test
    void singleJsonIsPassedThroughVerbatimWithOneNewline() {
        String distinctive = "{ \"format\" : \"nop-code-export\",  \"symbols\" : [ ] }";
        exporter.result = singleJsonResult(distinctive);

        CliTestSupport.Result result = run("export", "--index-id", "idx");

        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals(distinctive + "\n", result.stdout());
        assertEquals(1, result.stdout().lines().count(), result.stdout());
    }

    @Test
    void optionsAreMappedToExportOptions() {
        CliTestSupport.Result result = run("export", "--index-id", "idx", "--debug", "--skip-semantic-edges");

        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals("idx", exporter.lastIndexId);
        assertTrue(exporter.lastOptions.isDebug());
        assertFalse(exporter.lastOptions.isIncludeSemanticEdges());
        assertFalse(exporter.lastOptions.isSplit());
    }

    // ===== collections parsing =====

    @Test
    void collectionsAreTrimmedAndDeduplicated() {
        CliTestSupport.Result result = run("export", "--index-id", "idx",
                "--collections", " symbols, calls ,symbols ");

        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals(List.of("symbols", "calls"), exporter.lastOptions.getCollections());
    }

    @Test
    void absentCollectionsPassesNullSoTheExporterOwnsTheDefault() {
        CliTestSupport.Result result = run("export", "--index-id", "idx");

        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals(null, exporter.lastOptions.getCollections());
    }

    @ParameterizedTest
    @ValueSource(strings = {",,", "symbols,", " , ", ""})
    void emptyCollectionTokenIsUsageError(String collections) {
        CliTestSupport.Result result = run("export", "--index-id", "idx", "--collections", collections);

        assertEquals(2, result.exitCode(), result.stderr());
        assertEquals("", result.stdout());
        assertEquals(0, exporter.calls);
    }

    @Test
    void unknownCollectionIsJudgedByTheExporter() {
        exporter.failure = new NopException(ERR_CODE_EXPORT_UNKNOWN_COLLECTION).param("collection", "nope");

        CliTestSupport.Result result = run("export", "--index-id", "idx", "--collections", "nope");

        assertEquals(1, result.exitCode());
        assertEquals("", result.stdout());
        assertTrue(result.stderr().contains("code=nop.err.code.export-unknown-collection"), result.stderr());
        assertEquals(List.of("nope"), exporter.lastOptions.getCollections());
    }

    // ===== flag matrix =====

    @ParameterizedTest
    @ValueSource(strings = {"--split --out x.json", "--force", "--force --split"})
    void invalidFlagCombinationsAreUsageErrors(String flags) {
        List<String> argv = new ArrayList<>(List.of("export", "--index-id", "idx"));
        argv.addAll(List.of(flags.split(" ")));

        CliTestSupport.Result result = run(argv.toArray(new String[0]));

        assertEquals(2, result.exitCode(), result.stderr());
        assertEquals("", result.stdout());
        assertEquals(0, exporter.calls);
    }

    // ===== --out =====

    @Test
    void outWritesFileAndReceipt() throws IOException {
        String content = "{\"unicode\":\"中文\"}";
        exporter.result = singleJsonResult(content);
        Path target = tempDir.resolve("nested/out.json");
        Files.createDirectories(target.getParent());

        CliTestSupport.Result result = run("export", "--index-id", "idx", "--out", target.toString());

        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals(content, Files.readString(target));
        Map<String, Object> receipt = parse(result.stdout());
        assertEquals("idx", receipt.get("indexId"));
        assertEquals(7, ((Number) receipt.get("formatVersion")).intValue(),
                "formatVersion must come from the DTO, not a hardcoded 1");
        assertEquals(target.toAbsolutePath().normalize().toString(), receipt.get("path"));
        assertEquals(content.getBytes(StandardCharsets.UTF_8).length,
                ((Number) receipt.get("bytes")).intValue());
    }

    @Test
    void existingOutIsRefusedWithoutForce() throws IOException {
        Path target = tempDir.resolve("out.json");
        Files.writeString(target, "original");

        CliTestSupport.Result result = run("export", "--index-id", "idx", "--out", target.toString());

        assertEquals(1, result.exitCode());
        assertEquals("", result.stdout());
        assertTrue(result.stderr().contains("code=nop.err.code.cli.output-exists"), result.stderr());
        assertEquals("original", Files.readString(target));
    }

    @Test
    void forceOverwritesExistingOut() throws IOException {
        Path target = tempDir.resolve("out.json");
        Files.writeString(target, "original");
        exporter.result = singleJsonResult("replaced");

        CliTestSupport.Result result = run("export", "--index-id", "idx", "--out", target.toString(), "--force");

        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals("replaced", Files.readString(target));
    }

    @Test
    void missingOutParentFailsWithoutResidue() {
        Path target = tempDir.resolve("no-such-dir/out.json");

        CliTestSupport.Result result = run("export", "--index-id", "idx", "--out", target.toString());

        assertEquals(1, result.exitCode());
        assertEquals("", result.stdout());
        assertTrue(result.stderr().contains("code=nop.err.code.cli.output-not-writable"), result.stderr());
        assertTrue(result.stderr().contains(target.toAbsolutePath().normalize().toString()), result.stderr());
        assertFalse(Files.exists(target));
    }

    // ===== --split =====

    @Test
    void splitWritesReceiptOnly() {
        String artifactDir = tempDir.resolve("artifacts/idx-123").toString();
        exporter.result = splitResult(artifactDir);

        CliTestSupport.Result result = run("export", "--index-id", "idx", "--split");

        assertEquals(0, result.exitCode(), result.stderr());
        Map<String, Object> receipt = parse(result.stdout());
        assertEquals("idx", receipt.get("indexId"));
        assertEquals(7, ((Number) receipt.get("formatVersion")).intValue());
        assertEquals(artifactDir, receipt.get("artifactDir"));
        assertEquals(Path.of(artifactDir, "manifest.json").toString(), receipt.get("manifestPath"));
        assertFalse(Files.exists(Path.of(artifactDir)), "the CLI must not write artifact files itself");
    }

    // ===== bounded output =====

    @Test
    void payloadTooLargeAddsSplitHintWithoutRetry() {
        exporter.failure = new NopException(ERR_CODE_EXPORT_PAYLOAD_TOO_LARGE)
                .param("indexId", "idx").param("bytes", 1);

        CliTestSupport.Result result = run("export", "--index-id", "idx");

        assertEquals(1, result.exitCode());
        assertEquals("", result.stdout());
        assertTrue(result.stderr().contains("--split"), result.stderr());
        assertEquals(1, exporter.calls, "the exporter must be called exactly once (no automatic retry)");
    }

    // ===== index existence =====

    @Test
    void unknownIndexFailsBeforeExport() {
        service.indexIds = new ArrayList<>();

        CliTestSupport.Result result = run("export", "--index-id", "missing");

        assertEquals(1, result.exitCode());
        assertEquals("", result.stdout());
        assertTrue(result.stderr().contains("code=nop.err.code.index-not-found"), result.stderr());
        assertEquals(0, exporter.calls);
    }

    @Test
    void invalidIndexIdIsUsageError() {
        CliTestSupport.Result result = run("export", "--index-id", "bad.id");

        assertEquals(2, result.exitCode(), result.stderr());
        assertEquals("", result.stdout());
        assertTrue(result.stderr().contains("nop.err.code.cli.invalid-index-id"), result.stderr());
        assertEquals(0, exporter.calls);
    }

    // ===== helpers =====

    private CliTestSupport.Result run(String... argv) {
        List<String> args = new ArrayList<>();
        args.add("--data-dir");
        args.add(tempDir.resolve("data").toString());
        args.addAll(Arrays.asList(argv));
        return CliTestSupport.run(this::newCommandLine, (a, task) -> task.getAsInt(),
                args.toArray(new String[0]));
    }

    private CommandLine newCommandLine() {
        CommandLine commandLine = new CommandLine(new NopCodeRootCommand());
        ExportCommand export = (ExportCommand) commandLine.getSubcommands().get("export").getCommand();
        export.setExporter(exporter);
        export.setCodeIndexService(service);
        return commandLine;
    }

    private static ExportResultDTO singleJsonResult(String singleJson) {
        ExportResultDTO dto = new ExportResultDTO();
        dto.setFormatVersion(7);
        dto.setIndexId("idx");
        dto.setSingleJson(singleJson);
        return dto;
    }

    private static ExportResultDTO splitResult(String artifactDir) {
        ExportResultDTO dto = new ExportResultDTO();
        dto.setFormatVersion(7);
        dto.setIndexId("idx");
        dto.setArtifactDir(artifactDir);
        return dto;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parse(String json) {
        return (Map<String, Object>) JsonTool.parse(json);
    }

    @Test
    void moveReplaceNonForceFailsWhenTargetAppears(@TempDir Path dir) throws Exception {
        Path target = dir.resolve("out.json");
        Files.writeString(target, "old");
        Path temp = Files.createTempFile(dir, "out", ".tmp");
        Files.writeString(temp, "new");

        NopException e = assertThrows(NopException.class,
                () -> CliCommandSupport.moveReplace(temp, target, false));

        assertEquals("nop.err.code.cli.output-exists", e.getErrorCode().toString());
        assertEquals("old", Files.readString(target),
                "non-force move must never silently overwrite an existing target (TOCTOU fix)");
        Files.deleteIfExists(temp);
    }

    @Test
    void moveReplaceForceOverwrites(@TempDir Path dir) throws Exception {
        Path target = dir.resolve("out.json");
        Files.writeString(target, "old");
        Path temp = Files.createTempFile(dir, "out", ".tmp");
        Files.writeString(temp, "new");

        CliCommandSupport.moveReplace(temp, target, true);

        assertEquals("new", Files.readString(target));
    }
}
