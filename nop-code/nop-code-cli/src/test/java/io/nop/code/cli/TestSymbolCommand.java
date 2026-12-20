package io.nop.code.cli;

import io.nop.api.core.beans.PageBean;
import io.nop.api.core.exceptions.ErrorCode;
import io.nop.api.core.exceptions.NopException;
import io.nop.code.api.dto.FileOutlineDTO;
import io.nop.code.api.dto.ReferenceDTO;
import io.nop.code.api.dto.SymbolSourceDTO;
import io.nop.code.core.model.CodeSymbol;
import io.nop.code.core.model.CodeSymbolKind;
import io.nop.core.lang.json.JsonTool;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import picocli.CommandLine;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code symbol} query subcommand behaviour through the real root command (argv level), with a
 * fake {@link io.nop.code.service.api.ICodeIndexService} injected into every subcommand instance.
 * No container is started.
 */
class TestSymbolCommand {
    private static final ErrorCode ERR_TEST_QUERY =
            ErrorCode.define("nop.err.code.cli.test-query-failure", "Symbol query failed");

    @TempDir
    Path tempDir;

    private final CliTestSupport support = new CliTestSupport();
    private final FakeCodeIndexService service = new FakeCodeIndexService();

    @BeforeEach
    void setUp() {
        support.saveProperties();
        service.indexIds = new ArrayList<>(List.of("idx"));
        service.symbolPage = page(symbol("s1", "com.example.Hello.add"));
        service.symbol = symbol("s1", "com.example.Hello.add");
        service.symbolByQualifiedName = symbol("s2", "com.example.Greeter.greet");
        service.fileOutline = new FileOutlineDTO();
        service.fileOutline.setFilePath("src/main/java/com/example/Hello.java");
        service.fileOutline.setPackageName("com.example");
        service.fileOutline.setLineCount(8);
        service.symbolSource = new SymbolSourceDTO();
        service.symbolSource.setQualifiedName("com.example.Hello.add");
        service.symbolSource.setSourceCode("public int add(int a, int b) { return a + b; }");
        service.references = new ArrayList<>();
    }

    @AfterEach
    void tearDown() {
        support.restoreProperties();
    }

    // ===== find =====

    @Test
    void findDefaultsAreForwarded() {
        CliTestSupport.Result result = run("symbol", "find", "--index-id", "idx");

        assertEquals(0, result.exitCode(), result.stderr());
        assertNull(service.lastQuery);
        assertNull(service.lastKinds);
        assertNull(service.lastPackageName);
        assertEquals(0, service.lastOffset);
        assertEquals(20, service.lastLimit);

        Map<String, Object> payload = parse(result.stdout());
        assertTrue(payload.containsKey("items"), result.stdout());
        assertEquals(1, ((Number) payload.get("total")).intValue());
        assertEquals(1, result.stdout().lines().count(), result.stdout());
    }

    @Test
    void findExplicitOptionsAreForwarded() {
        CliTestSupport.Result result = run("symbol", "find", "--index-id", "idx",
                "--query", "add", "--package", "com.example",
                "--offset", "5", "--limit", "7",
                "--kind", "class,method", "--kind", "FIELD");

        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals("add", service.lastQuery);
        assertEquals("com.example", service.lastPackageName);
        assertEquals(5, service.lastOffset);
        assertEquals(7, service.lastLimit);
        assertEquals(List.of(CodeSymbolKind.CLASS, CodeSymbolKind.METHOD, CodeSymbolKind.FIELD),
                service.lastKinds);
    }

    @Test
    void findKindsAreCaseInsensitiveAndDeduplicatedInOrder() {
        CliTestSupport.Result result = run("symbol", "find", "--index-id", "idx",
                "--kind", "METHOD", "--kind", "method,Class");

        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals(List.of(CodeSymbolKind.METHOD, CodeSymbolKind.CLASS), service.lastKinds);
    }

    @Test
    void findInvalidKindIsUsageErrorWithoutQuery() {
        CliTestSupport.Result result = run("symbol", "find", "--index-id", "idx", "--kind", "nope");

        assertEquals(2, result.exitCode(), result.stderr());
        assertEquals("", result.stdout());
        assertEquals(0, service.findSymbolsPageCalls.get());
    }

    @ParameterizedTest
    @CsvSource({"--offset,-1", "--limit,0", "--limit,-1", "--limit,abc"})
    void findInvalidRangesAreUsageErrors(String option, String value) {
        CliTestSupport.Result result = run("symbol", "find", "--index-id", "idx", option, value);

        assertEquals(2, result.exitCode(), result.stderr());
        assertEquals("", result.stdout());
        assertEquals(0, service.findSymbolsPageCalls.get());
    }

    // ===== get =====

    @Test
    void getByIdForwardsId() {
        CliTestSupport.Result result = run("symbol", "get", "--index-id", "idx", "--id", "s1");

        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals("s1", service.lastSymbolId);
        assertEquals(1, service.getSymbolByIdCalls.get());
        assertEquals(0, service.findByQualifiedNameCalls.get());
    }

    @Test
    void getByQualifiedNameForwardsName() {
        CliTestSupport.Result result = run("symbol", "get", "--index-id", "idx",
                "--qualified-name", "com.example.Greeter.greet");

        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals("com.example.Greeter.greet", service.lastQualifiedName);
        assertEquals(1, service.findByQualifiedNameCalls.get());
        assertEquals(0, service.getSymbolByIdCalls.get());
    }

    @Test
    void getRequiresExactlyOneSelector() {
        CliTestSupport.Result both = run("symbol", "get", "--index-id", "idx",
                "--id", "s1", "--qualified-name", "com.example.Hello.add");
        assertEquals(2, both.exitCode(), both.stderr());
        assertEquals("", both.stdout());

        CliTestSupport.Result neither = run("symbol", "get", "--index-id", "idx");
        assertEquals(2, neither.exitCode(), neither.stderr());
        assertEquals("", neither.stdout());

        assertEquals(0, service.getSymbolByIdCalls.get());
        assertEquals(0, service.findByQualifiedNameCalls.get());
    }

    // ===== outline =====

    @Test
    void outlineForwardsStoredFileTextUnchanged() {
        String stored = "src/main/java/com/example/Hello.java";

        CliTestSupport.Result result = run("symbol", "outline", "--index-id", "idx", "--file", stored);

        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals(stored, service.lastFilePath);
    }

    @Test
    void outlineMissingFileIsUsageError() {
        CliTestSupport.Result result = run("symbol", "outline", "--index-id", "idx");

        assertEquals(2, result.exitCode(), result.stderr());
        assertEquals("", result.stdout());
        assertEquals(0, service.fileOutlineCalls.get());
    }

    // ===== source =====

    @Test
    void sourceIncludesBodyByDefault() {
        CliTestSupport.Result result = run("symbol", "source", "--index-id", "idx",
                "--qualified-name", "com.example.Hello.add");

        assertEquals(0, result.exitCode(), result.stderr());
        assertTrue(service.lastIncludeBody);
    }

    @Test
    void sourceNoBodyFlagAsksForSignatureOnly() {
        CliTestSupport.Result result = run("symbol", "source", "--index-id", "idx",
                "--qualified-name", "com.example.Hello.add", "--no-body");

        assertEquals(0, result.exitCode(), result.stderr());
        assertFalse(service.lastIncludeBody);
    }

    @Test
    void sourceMissingQualifiedNameIsUsageError() {
        CliTestSupport.Result result = run("symbol", "source", "--index-id", "idx");

        assertEquals(2, result.exitCode(), result.stderr());
        assertEquals(0, service.symbolSourceCalls.get());
    }

    // ===== refs =====

    @Test
    void refsDefaultsAreForwarded() {
        service.references = new ArrayList<>();
        service.references.add(reference("A.java", 3, 9, "CALL"));

        CliTestSupport.Result result = run("symbol", "refs", "--index-id", "idx",
                "--qualified-name", "com.example.Hello.add");

        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals(50, service.lastLimit);
        assertNull(service.lastReferenceKind);
        assertEquals("com.example.Hello.add", service.lastQualifiedName);
        assertTrue(result.stdout().startsWith("["), result.stdout());
    }

    @Test
    void refsKindAndLimitAreForwarded() {
        CliTestSupport.Result result = run("symbol", "refs", "--index-id", "idx",
                "--qualified-name", "com.example.Hello.add", "--kind", "CALL", "--limit", "7");

        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals("CALL", service.lastReferenceKind);
        assertEquals(7, service.lastLimit);
    }

    @Test
    void refsEmptyResultIsAnEmptyListDocument() {
        CliTestSupport.Result result = run("symbol", "refs", "--index-id", "idx",
                "--qualified-name", "com.example.Hello.add");

        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals("[]\n", result.stdout());
    }

    @Test
    void refsEmptyKindIsUsageError() {
        CliTestSupport.Result result = run("symbol", "refs", "--index-id", "idx",
                "--qualified-name", "com.example.Hello.add", "--kind", "");

        assertEquals(2, result.exitCode(), result.stderr());
        assertEquals("", result.stdout());
        assertEquals(0, service.referencedByCalls.get());
    }

    @Test
    void refsInvalidLimitIsUsageError() {
        CliTestSupport.Result result = run("symbol", "refs", "--index-id", "idx",
                "--qualified-name", "com.example.Hello.add", "--limit", "0");

        assertEquals(2, result.exitCode(), result.stderr());
        assertEquals(0, service.referencedByCalls.get());
    }

    // ===== null payloads =====

    @ParameterizedTest
    @ValueSource(strings = {"get", "outline", "source"})
    void missingResultIsANullDocumentWithExitZero(String subcommand) {
        service.symbol = null;
        service.symbolByQualifiedName = null;
        service.fileOutline = null;
        service.symbolSource = null;
        List<String> argv = new ArrayList<>(List.of("symbol", subcommand, "--index-id", "idx"));
        switch (subcommand) {
            case "get" -> argv.addAll(List.of("--id", "s1"));
            case "outline" -> argv.addAll(List.of("--file", "A.java"));
            default -> argv.addAll(List.of("--qualified-name", "com.example.Hello.add"));
        }

        CliTestSupport.Result result = run(argv.toArray(new String[0]));

        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals("null\n", result.stdout());
        assertEquals("", result.stderr());
    }

    // ===== failure semantics =====

    @Test
    void serviceExceptionMapsToOne() {
        service.queryFailure = new NopException(ERR_TEST_QUERY);

        CliTestSupport.Result result = run("symbol", "find", "--index-id", "idx");

        assertEquals(1, result.exitCode());
        assertEquals("", result.stdout());
        assertTrue(result.stderr().contains("code=nop.err.code.cli.test-query-failure"), result.stderr());
        assertEquals(1, result.stderr().lines().count(), result.stderr());
    }

    @Test
    void unknownIndexFailsBeforeQuery() {
        service.indexIds = new ArrayList<>();

        CliTestSupport.Result result = run("symbol", "find", "--index-id", "missing");

        assertEquals(1, result.exitCode());
        assertEquals("", result.stdout());
        assertTrue(result.stderr().contains("code=nop.err.code.index-not-found"), result.stderr());
        assertEquals(0, service.findSymbolsPageCalls.get());
    }

    @Test
    void invalidIndexIdIsUsageError() {
        CliTestSupport.Result result = run("symbol", "find", "--index-id", "bad.id");

        assertEquals(2, result.exitCode(), result.stderr());
        assertEquals("", result.stdout());
        assertTrue(result.stderr().contains("nop.err.code.cli.invalid-index-id"), result.stderr());
        assertEquals(0, service.findSymbolsPageCalls.get());
    }

    // ===== command tree and help/version =====

    @Test
    void symbolWithoutSubcommandIsUsageError() {
        CliTestSupport.Result result = run("symbol");

        assertEquals(2, result.exitCode(), result.stderr());
        assertEquals("", result.stdout());
        assertFalse(result.stderr().contains("Unmatched argument"), result.stderr());
    }

    @Test
    void parentHelpListsQueryChildren() {
        CliTestSupport.Result result = run("symbol", "--help");

        assertEquals(0, result.exitCode(), result.stderr());
        for (String child : List.of("find", "get", "outline", "source", "refs")) {
            assertTrue(result.stdout().contains(child), "parent help must list " + child);
        }
    }

    @Test
    void helpAndVersionOfEverySymbolCommandShortCircuit() {
        AtomicInteger bootCalls = new AtomicInteger();
        Path dataDir = tempDir.resolve("data");

        for (String subcommand : List.of("find", "get", "outline", "source", "refs")) {
            CliTestSupport.Result help = runCounting(bootCalls,
                    "--data-dir", dataDir.toString(), "symbol", subcommand, "--help");
            assertEquals(0, help.exitCode(), subcommand + ": " + help.stderr());
            assertFalse(help.stdout().isEmpty(), subcommand + " help must write to stdout");

            CliTestSupport.Result version = runCounting(bootCalls,
                    "--data-dir", dataDir.toString(), "symbol", subcommand, "--version");
            assertEquals(0, version.exitCode(), subcommand + ": " + version.stderr());
            assertTrue(version.stdout().contains("nop-code"), version.stdout());
        }

        CliTestSupport.Result parentHelp = runCounting(bootCalls,
                "--data-dir", dataDir.toString(), "symbol", "--help");
        assertEquals(0, parentHelp.exitCode(), parentHelp.stderr());

        assertEquals(0, bootCalls.get(), "help/version must not start the boot runner");
        assertFalse(Files.exists(dataDir), "help/version must not create the data directory");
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

    private CliTestSupport.Result runCounting(AtomicInteger bootCalls, String... argv) {
        return CliTestSupport.run(this::newCommandLine, (a, task) -> {
            bootCalls.incrementAndGet();
            return task.getAsInt();
        }, argv);
    }

    private CommandLine newCommandLine() {
        CommandLine commandLine = new CommandLine(new NopCodeRootCommand());
        CommandLine symbol = commandLine.getSubcommands().get("symbol");
        for (String name : List.of("find", "get", "outline", "source", "refs")) {
            AbstractSymbolCommand command =
                    (AbstractSymbolCommand) symbol.getSubcommands().get(name).getCommand();
            command.setCodeIndexService(service);
        }
        return commandLine;
    }

    private static CodeSymbol symbol(String id, String qualifiedName) {
        CodeSymbol symbol = new CodeSymbol();
        symbol.setId(id);
        symbol.setQualifiedName(qualifiedName);
        symbol.setName(qualifiedName.substring(qualifiedName.lastIndexOf('.') + 1));
        symbol.setKind(CodeSymbolKind.METHOD);
        return symbol;
    }

    private static PageBean<CodeSymbol> page(CodeSymbol... items) {
        PageBean<CodeSymbol> page = new PageBean<>();
        page.setItems(List.of(items));
        page.setTotal(items.length);
        page.setOffset(0);
        page.setLimit(20);
        return page;
    }

    private static ReferenceDTO reference(String filePath, int line, int column, String kind) {
        ReferenceDTO reference = new ReferenceDTO();
        reference.setFilePath(filePath);
        reference.setLine(line);
        reference.setColumn(column);
        reference.setKind(kind);
        return reference;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parse(String json) {
        return (Map<String, Object>) JsonTool.parse(json);
    }
}
