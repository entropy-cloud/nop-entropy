package io.nop.code.cli;

import io.nop.code.api.dto.IndexStatsDTO;
import io.nop.core.lang.json.JsonTool;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import picocli.CommandLine;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code index} command behaviour through the real root command (argv level), with a fake service
 * injected into the subcommand instance. No container is started.
 */
class TestIndexCommand {
    @TempDir
    Path tempDir;

    private final CliTestSupport support = new CliTestSupport();
    private final FakeCodeIndexService service = new FakeCodeIndexService();

    @BeforeEach
    void setUp() {
        support.saveProperties();
    }

    @AfterEach
    void tearDown() {
        support.restoreProperties();
    }

    // ===== project mode =====

    @Test
    void projectModeIndexesAndMaterializes() throws IOException {
        Path project = Files.createDirectories(tempDir.resolve("project"));
        service.indexFileCount = 3;

        CliTestSupport.Result result = run("index", "--project", project.toString(), "--index-id", "my-index");

        assertEquals(0, result.exitCode(), result.stderr());
        Map<String, Object> payload = parse(result.stdout());
        assertEquals("index", payload.get("command"));
        assertEquals("my-index", payload.get("indexId"));
        assertEquals(project.toRealPath().toString(), payload.get("projectPath"));
        assertEquals(3, ((Number) payload.get("fileCount")).intValue());
        assertEquals("materialized", payload.get("metrics"));
        assertEquals(1, service.materializeCalls.get());
        assertEquals("my-index", service.lastIndexId);
        assertEquals(project.toRealPath().toString(), service.lastVfsPath);
        assertEquals(null, service.lastFilePattern);
        assertEquals(1, result.stdout().lines().count(), result.stdout());
        assertTrue(result.stdout().endsWith("\n"));
    }

    @Test
    void projectModePassesFilePattern() throws IOException {
        Path project = Files.createDirectories(tempDir.resolve("project"));

        CliTestSupport.Result result = run("index", "--project", project.toString(), "--file-pattern", "**/*.java");

        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals("**/*.java", service.lastFilePattern);
    }

    @Test
    void projectModeDerivesIndexIdFromRealPath() throws IOException {
        Path project = Files.createDirectories(tempDir.resolve("project"));

        CliTestSupport.Result result = run("index", "--project", project.toString());

        assertEquals(0, result.exitCode(), result.stderr());
        String derived = (String) parse(result.stdout()).get("indexId");
        assertEquals(IndexIdSupport.derive(project.toRealPath()), derived);
        assertTrue(IndexIdSupport.isValid(derived));
    }

    @Test
    void noMetricsSkipsMaterialization() throws IOException {
        Path project = Files.createDirectories(tempDir.resolve("project"));

        CliTestSupport.Result result = run("index", "--project", project.toString(), "--no-metrics");

        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals("skipped", parse(result.stdout()).get("metrics"));
        assertEquals(0, service.materializeCalls.get());
    }

    @Test
    void metricFailureKeepsExitZeroAndReportsFailed() throws IOException {
        Path project = Files.createDirectories(tempDir.resolve("project"));
        service.materializeFailure = new IllegalStateException("metric boom");

        CliTestSupport.Result result = run("index", "--project", project.toString());

        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals("failed", parse(result.stdout()).get("metrics"));
        assertTrue(result.stderr().contains("warning"), result.stderr());
        assertTrue(result.stderr().contains("graph metric materialization failed"), result.stderr());
        assertTrue(result.stderr().contains("metric boom"), result.stderr());
    }

    @Test
    void indexDirectoryFailureIsExecutionFailure() throws IOException {
        Path project = Files.createDirectories(tempDir.resolve("project"));
        service.indexDirectoryFailure = new IllegalStateException("index boom");

        CliTestSupport.Result result = run("index", "--project", project.toString());

        assertEquals(1, result.exitCode());
        assertEquals("", result.stdout());
        assertTrue(result.stderr().contains("index boom"), result.stderr());
        assertEquals(0, service.materializeCalls.get());
    }

    // ===== list / stats / delete =====

    @Test
    void listSortsIndexIds() {
        service.indexIds = new ArrayList<>(List.of("zeta", "alpha", "middle"));

        CliTestSupport.Result result = run("index", "--list");

        assertEquals(0, result.exitCode(), result.stderr());
        Map<String, Object> payload = parse(result.stdout());
        assertEquals(Map.of("indexIds", List.of("alpha", "middle", "zeta")), payload);
    }

    @Test
    void statsSerializesServiceDto() {
        service.indexIds = List.of("i1");
        service.stats = stats("i1", 2, 5, Map.of("CLASS", 4, "METHOD", 1));

        CliTestSupport.Result result = run("index", "--stats", "--index-id", "i1");

        assertEquals(0, result.exitCode(), result.stderr());
        Map<String, Object> payload = parse(result.stdout());
        assertEquals("i1", payload.get("indexId"));
        assertEquals(2, ((Number) payload.get("fileCount")).intValue());
        assertEquals(5, ((Number) payload.get("symbolCount")).intValue());
        assertEquals(Map.of("CLASS", 4, "METHOD", 1), payload.get("symbolCounts"));
    }

    @Test
    void statsUnknownIndexFails() {
        CliTestSupport.Result result = run("index", "--stats", "--index-id", "missing");

        assertEquals(1, result.exitCode());
        assertEquals("", result.stdout());
        assertTrue(result.stderr().contains("code=nop.err.code.index-not-found"), result.stderr());
        assertEquals(0, service.statsCalls.get(), "stats must not query a missing index");
    }

    @Test
    void deleteRemovesIndex() {
        service.indexIds = new ArrayList<>(List.of("i1"));

        CliTestSupport.Result result = run("index", "--delete", "--index-id", "i1");

        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals(Map.of("indexId", "i1", "deleted", true), parse(result.stdout()));
        assertEquals(List.of("i1"), service.deletedIds);
    }

    @Test
    void deleteUnknownIndexFailsWithoutSilentIdempotency() {
        CliTestSupport.Result result = run("index", "--delete", "--index-id", "missing");

        assertEquals(1, result.exitCode());
        assertEquals("", result.stdout());
        assertTrue(result.stderr().contains("code=nop.err.code.index-not-found"), result.stderr());
        assertEquals(0, service.deleteCalls.get());
    }

    // ===== mode matrix =====

    static Stream<Arguments> modeErrors() {
        return Stream.of(
                Arguments.of(List.of("index")),
                Arguments.of(List.of("index", "--project", "p", "--list")),
                Arguments.of(List.of("index", "--project", "p", "--stats", "--index-id", "i")),
                Arguments.of(List.of("index", "--stats", "--delete", "--index-id", "i")),
                Arguments.of(List.of("index", "--list", "--index-id", "i")),
                Arguments.of(List.of("index", "--list", "--file-pattern", "**/*.java")),
                Arguments.of(List.of("index", "--list", "--no-metrics")),
                Arguments.of(List.of("index", "--stats")),
                Arguments.of(List.of("index", "--delete")),
                Arguments.of(List.of("index", "--delete", "--project", "p")),
                Arguments.of(List.of("index", "--stats", "--file-pattern", "**/*.java", "--index-id", "i")),
                Arguments.of(List.of("index", "--delete", "--no-metrics", "--index-id", "i")));
    }

    @ParameterizedTest
    @MethodSource("modeErrors")
    void modeErrorsExitTwoWithEmptyStdout(List<String> argv) {
        CliTestSupport.Result result = run(argv.toArray(new String[0]));

        assertEquals(2, result.exitCode(), result.stderr());
        assertEquals("", result.stdout());
        assertEquals(0, service.indexDirectoryCalls.get());
    }

    // ===== indexId and project path input errors =====

    @ParameterizedTest
    @ValueSource(strings = {"", "a.b", "a/b", "a b", "CON", "0123456789012345678901234567890123456"})
    void invalidIndexIdIsUsageError(String id) {
        CliTestSupport.Result result = run("index", "--stats", "--index-id", id);

        assertEquals(2, result.exitCode(), result.stderr());
        assertEquals("", result.stdout());
        assertTrue(result.stderr().contains("nop.err.code.cli.invalid-index-id"), result.stderr());
    }

    @Test
    void missingProjectIsUsageError() {
        CliTestSupport.Result result = run("index", "--project", tempDir.resolve("missing").toString());

        assertEquals(2, result.exitCode(), result.stderr());
        assertEquals("", result.stdout());
        assertTrue(result.stderr().contains("nop.err.code.cli.project-not-found"), result.stderr());
    }

    @Test
    void projectFileIsUsageError() throws IOException {
        Path file = Files.createFile(tempDir.resolve("plain.txt"));

        CliTestSupport.Result result = run("index", "--project", file.toString());

        assertEquals(2, result.exitCode(), result.stderr());
        assertEquals("", result.stdout());
        assertTrue(result.stderr().contains("nop.err.code.cli.project-not-directory"), result.stderr());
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
        indexCommand(commandLine).setCodeIndexService(service);
        return commandLine;
    }

    private static IndexCommand indexCommand(CommandLine commandLine) {
        return (IndexCommand) commandLine.getSubcommands().get("index").getCommand();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parse(String json) {
        return (Map<String, Object>) JsonTool.parse(json);
    }

    private static IndexStatsDTO stats(String indexId, int fileCount, int symbolCount,
                                       Map<String, Integer> symbolCounts) {
        IndexStatsDTO stats = new IndexStatsDTO();
        stats.setIndexId(indexId);
        stats.setFileCount(fileCount);
        stats.setSymbolCount(symbolCount);
        stats.setSymbolCounts(new LinkedHashMap<>(symbolCounts));
        return stats;
    }
}
