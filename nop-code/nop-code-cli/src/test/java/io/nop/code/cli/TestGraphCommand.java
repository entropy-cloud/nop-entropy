package io.nop.code.cli;

import io.nop.api.core.exceptions.ErrorCode;
import io.nop.api.core.exceptions.NopException;
import io.nop.core.lang.json.JsonTool;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import picocli.CommandLine;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code graph} command behaviour through the real root command (argv level), with a fake
 * {@link io.nop.code.service.api.ICodeIndexService} injected into the subcommand instance. No
 * container is started.
 */
class TestGraphCommand {
    private static final ErrorCode ERR_TEST_GRAPH =
            ErrorCode.define("nop.err.code.cli.test-graph-failure", "Graph export failed");

    @TempDir
    Path tempDir;

    private final CliTestSupport support = new CliTestSupport();
    private final FakeCodeIndexService service = new FakeCodeIndexService();

    @BeforeEach
    void setUp() {
        support.saveProperties();
        service.indexIds = new ArrayList<>(List.of("idx"));
        service.graphDocument = "{\"nodes\":[],\"edges\":[]}";
    }

    @AfterEach
    void tearDown() {
        support.restoreProperties();
    }

    // ===== format and flags =====

    @Test
    void defaultsAreJsonAndNoCommunityView() {
        CliTestSupport.Result result = run("graph", "--index-id", "idx");

        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals("JSON", service.lastGraphFormat);
        assertFalse(service.lastCommunityView);
        assertEquals("idx", service.lastIndexId);
    }

    @ParameterizedTest
    @CsvSource({"json,JSON", "JSON,JSON", "Json,JSON",
            "graphml,GRAPHML", "GRAPHML,GRAPHML",
            "mermaid,MERMAID", "Mermaid,MERMAID"})
    void formatIsCaseInsensitiveAndForwardedUppercase(String given, String expected) {
        CliTestSupport.Result result = run("graph", "--index-id", "idx", "--format", given);

        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals(expected, service.lastGraphFormat);
    }

    @Test
    void invalidFormatIsUsageErrorWithoutServiceCall() {
        CliTestSupport.Result result = run("graph", "--index-id", "idx", "--format", "yaml");

        assertEquals(2, result.exitCode(), result.stderr());
        assertEquals("", result.stdout());
        assertEquals(0, service.exportGraphCalls.get());
    }

    @Test
    void communityViewIsForwarded() {
        CliTestSupport.Result result = run("graph", "--index-id", "idx", "--community-view");

        assertEquals(0, result.exitCode(), result.stderr());
        assertTrue(service.lastCommunityView);
    }

    @Test
    void forceWithoutOutIsUsageErrorWithoutServiceCall() {
        CliTestSupport.Result result = run("graph", "--index-id", "idx", "--force");

        assertEquals(2, result.exitCode(), result.stderr());
        assertEquals("", result.stdout());
        assertEquals(0, service.exportGraphCalls.get());
    }

    // ===== stdout discipline =====

    @ParameterizedTest
    @MethodSource("documentsWithTrailingNewlines")
    void stdoutKeepsExactlyOneTrailingNewline(String document, String expectedBody) {
        service.graphDocument = document;

        CliTestSupport.Result result = run("graph", "--index-id", "idx");

        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals(expectedBody + "\n", result.stdout());
    }

    static Stream<Arguments> documentsWithTrailingNewlines() {
        return Stream.of(
                Arguments.of("doc", "doc"),
                Arguments.of("doc\n", "doc"),
                Arguments.of("doc\n\n", "doc"),
                Arguments.of("doc\r\n", "doc"),
                Arguments.of("a\nb\n", "a\nb"));
    }

    @Test
    void emptyCallGraphDocumentIsAValidPayload() {
        service.graphDocument = "{\n  \"nodes\": [],\n  \"edges\": []\n}";

        CliTestSupport.Result result = run("graph", "--index-id", "idx");

        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals(service.graphDocument + "\n", result.stdout());
    }

    // ===== --out =====

    @Test
    void outWritesDocumentVerbatimAndPrintsReceipt() throws IOException {
        service.graphDocument = "{\"nodes\": [], \"edges\": []}\n";
        Path target = tempDir.resolve("out/graph.json");
        Files.createDirectories(target.getParent());

        CliTestSupport.Result result = run("graph", "--index-id", "idx", "--out", target.toString());

        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals(service.graphDocument, Files.readString(target),
                "the --out file keeps the service document; no newline is appended");
        Map<String, Object> receipt = parse(result.stdout());
        assertEquals(Set.of("indexId", "format", "path", "bytes"), receipt.keySet());
        assertEquals("idx", receipt.get("indexId"));
        assertEquals("json", receipt.get("format"));
        assertEquals(target.toAbsolutePath().normalize().toString(), receipt.get("path"));
        assertEquals(Files.size(target), ((Number) receipt.get("bytes")).longValue());
        assertEquals(1, result.stdout().lines().count(), result.stdout());
    }

    @Test
    void outReceiptFormatIsNormalizedToLowercase() {
        Path target = tempDir.resolve("graph.graphml");

        CliTestSupport.Result result = run("graph", "--index-id", "idx",
                "--format", "GRAPHML", "--out", target.toString());

        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals("GRAPHML", service.lastGraphFormat);
        assertEquals("graphml", parse(result.stdout()).get("format"));
    }

    @Test
    void existingOutIsRefusedWithoutForce() throws IOException {
        Path target = tempDir.resolve("out.json");
        Files.writeString(target, "original");

        CliTestSupport.Result result = run("graph", "--index-id", "idx", "--out", target.toString());

        assertEquals(1, result.exitCode());
        assertEquals("", result.stdout());
        assertTrue(result.stderr().contains("code=nop.err.code.cli.output-exists"), result.stderr());
        assertEquals("original", Files.readString(target));
    }

    @Test
    void forceOverwritesExistingOut() throws IOException {
        Path target = tempDir.resolve("out.json");
        Files.writeString(target, "original");
        service.graphDocument = "replaced";

        CliTestSupport.Result result = run("graph", "--index-id", "idx",
                "--out", target.toString(), "--force");

        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals("replaced", Files.readString(target));
    }

    @Test
    void missingOutParentFailsWithoutResidue() {
        Path target = tempDir.resolve("no-such-dir/out.json");

        CliTestSupport.Result result = run("graph", "--index-id", "idx", "--out", target.toString());

        assertEquals(1, result.exitCode());
        assertEquals("", result.stdout());
        assertTrue(result.stderr().contains("code=nop.err.code.cli.output-not-writable"), result.stderr());
        assertTrue(result.stderr().contains(target.toAbsolutePath().normalize().toString()), result.stderr());
        assertFalse(Files.exists(target));
    }

    @Test
    void unwritableOutParentFailsWithoutResidue() throws IOException {
        Assumptions.assumeTrue(supportsPosix(tempDir), "POSIX permissions are required");
        Path parent = Files.createDirectory(tempDir.resolve("locked"));
        Set<PosixFilePermission> original = Files.getPosixFilePermissions(parent);
        Files.setPosixFilePermissions(parent,
                EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_EXECUTE));
        try {
            CliTestSupport.Result result = run("graph", "--index-id", "idx",
                    "--out", parent.resolve("out.json").toString());

            assertEquals(1, result.exitCode());
            assertEquals("", result.stdout());
            assertTrue(result.stderr().contains("code=nop.err.code.cli.output-not-writable"), result.stderr());
            try (Stream<Path> entries = Files.list(parent)) {
                assertEquals(0, entries.count(), "no half-written file or temp file may remain");
            }
        } finally {
            Files.setPosixFilePermissions(parent, original);
        }
    }

    @Test
    void outTargetIsAnExistingDirectoryWithForceFailsWithoutResidue() throws IOException {
        Path target = Files.createDirectory(tempDir.resolve("dir-target"));

        CliTestSupport.Result result = run("graph", "--index-id", "idx",
                "--out", target.toString(), "--force");

        assertEquals(1, result.exitCode());
        assertEquals("", result.stdout());
        assertTrue(result.stderr().contains("code=nop.err.code.cli.output-not-writable"), result.stderr());
        assertTrue(Files.isDirectory(target));
        try (Stream<Path> entries = Files.list(tempDir)) {
            assertFalse(entries.anyMatch(p -> p.getFileName().toString().startsWith("dir-target.")
                            && p.getFileName().toString().endsWith(".tmp")),
                    "the temporary file must be cleaned up");
        }
    }

    // ===== service return and failure semantics =====

    @Test
    void nullDocumentIsAnExecutionFailureNotAWrittenPayload() {
        service.graphDocument = null;

        CliTestSupport.Result result = run("graph", "--index-id", "idx");

        assertEquals(1, result.exitCode());
        assertEquals("", result.stdout());
        assertEquals(1, result.stderr().lines().count(), result.stderr());
        assertTrue(result.stderr().contains("returned null"), result.stderr());
    }

    @Test
    void serviceFailureMapsToOneWithErrorCodeOnStderr() {
        service.graphFailure = new NopException(ERR_TEST_GRAPH);

        CliTestSupport.Result result = run("graph", "--index-id", "idx");

        assertEquals(1, result.exitCode());
        assertEquals("", result.stdout());
        assertTrue(result.stderr().contains("code=nop.err.code.cli.test-graph-failure"), result.stderr());
        assertEquals(1, result.stderr().lines().count(), result.stderr());
    }

    @Test
    void unknownIndexFailsBeforeExport() {
        service.indexIds = new ArrayList<>();

        CliTestSupport.Result result = run("graph", "--index-id", "missing");

        assertEquals(1, result.exitCode());
        assertEquals("", result.stdout());
        assertTrue(result.stderr().contains("code=nop.err.code.index-not-found"), result.stderr());
        assertEquals(0, service.exportGraphCalls.get());
    }

    @Test
    void invalidIndexIdIsUsageError() {
        CliTestSupport.Result result = run("graph", "--index-id", "bad.id");

        assertEquals(2, result.exitCode(), result.stderr());
        assertEquals("", result.stdout());
        assertTrue(result.stderr().contains("nop.err.code.cli.invalid-index-id"), result.stderr());
        assertEquals(0, service.exportGraphCalls.get());
    }

    // ===== help / version short-circuit =====

    @Test
    void helpShortCircuitsBeforeBootstrapAndBoot() {
        AtomicInteger bootCalls = new AtomicInteger();
        Path dataDir = tempDir.resolve("data");

        CliTestSupport.Result result = CliTestSupport.run(this::newCommandLine,
                (args, task) -> {
                    bootCalls.incrementAndGet();
                    return task.getAsInt();
                }, "--data-dir", dataDir.toString(), "graph", "--help");

        assertEquals(0, result.exitCode(), result.stderr());
        assertTrue(result.stdout().contains("Usage:"), result.stdout());
        assertEquals(0, bootCalls.get(), "help must not start the boot runner");
        assertFalse(Files.exists(dataDir), "help must not create the data directory");
    }

    @Test
    void versionShortCircuitsBeforeBootstrapAndBoot() {
        AtomicInteger bootCalls = new AtomicInteger();
        Path dataDir = tempDir.resolve("data");

        CliTestSupport.Result result = CliTestSupport.run(this::newCommandLine,
                (args, task) -> {
                    bootCalls.incrementAndGet();
                    return task.getAsInt();
                }, "--data-dir", dataDir.toString(), "graph", "--version");

        assertEquals(0, result.exitCode(), result.stderr());
        assertTrue(result.stdout().contains("nop-code"), result.stdout());
        assertEquals(0, bootCalls.get(), "version must not start the boot runner");
        assertFalse(Files.exists(dataDir), "version must not create the data directory");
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
        GraphCommand graph = (GraphCommand) commandLine.getSubcommands().get("graph").getCommand();
        graph.setCodeIndexService(service);
        return commandLine;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parse(String json) {
        return (Map<String, Object>) JsonTool.parse(json);
    }

    private static boolean supportsPosix(Path path) {
        return path.getFileSystem().supportedFileAttributeViews().contains("posix");
    }
}
