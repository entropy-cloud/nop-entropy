package io.nop.code.cli;

import io.nop.api.core.exceptions.ErrorCode;
import io.nop.api.core.exceptions.NopException;
import io.nop.code.api.dto.CallHierarchyDTO;
import io.nop.code.api.dto.SymbolInfoDTO;
import io.nop.code.api.dto.TypeHierarchyDTO;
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
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code symbol type-hierarchy} / {@code symbol call-hierarchy} behaviour through the real root
 * command (argv level), with a fake {@link io.nop.code.service.api.ICodeIndexService} injected into
 * both subcommand instances. No container is started.
 */
class TestHierarchyCommands {
    private static final ErrorCode ERR_TEST_HIERARCHY =
            ErrorCode.define("nop.err.code.cli.test-hierarchy-failure", "Hierarchy query failed");

    @TempDir
    Path tempDir;

    private final CliTestSupport support = new CliTestSupport();
    private final FakeCodeIndexService service = new FakeCodeIndexService();

    @BeforeEach
    void setUp() {
        support.saveProperties();
        service.indexIds = new ArrayList<>(List.of("idx"));
        service.typeHierarchy = new TypeHierarchyDTO();
        service.typeHierarchy.setSymbol(info("com.example.Derived", "Derived"));
        service.callHierarchy = new CallHierarchyDTO();
        service.callHierarchy.setSymbol(info("com.example.Derived.caller", "caller"));
    }

    @AfterEach
    void tearDown() {
        support.restoreProperties();
    }

    // ===== type-hierarchy =====

    @Test
    void typeHierarchyDefaultsAreBothAndFive() {
        CliTestSupport.Result result = run("symbol", "type-hierarchy", "--index-id", "idx",
                "--qualified-name", "com.example.Derived");

        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals("both", service.lastHierarchyDirection);
        assertEquals(5, service.lastMaxDepth);
        assertEquals(1, service.typeHierarchyCalls.get());
    }

    @ParameterizedTest
    @CsvSource({"SUPER,super", "Sub,sub", "BOTH,both", "both,both"})
    void typeHierarchyDirectionIsNormalizedToLowercase(String given, String expected) {
        CliTestSupport.Result result = run("symbol", "type-hierarchy", "--index-id", "idx",
                "--qualified-name", "com.example.Derived", "--direction", given);

        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals(expected, service.lastHierarchyDirection);
    }

    @Test
    void typeHierarchyInvalidDirectionIsUsageError() {
        CliTestSupport.Result result = run("symbol", "type-hierarchy", "--index-id", "idx",
                "--qualified-name", "com.example.Derived", "--direction", "up");

        assertEquals(2, result.exitCode(), result.stderr());
        assertEquals("", result.stdout());
        assertEquals(0, service.typeHierarchyCalls.get());
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "abc"})
    void typeHierarchyInvalidMaxDepthIsUsageError(String depth) {
        CliTestSupport.Result result = run("symbol", "type-hierarchy", "--index-id", "idx",
                "--qualified-name", "com.example.Derived", "--max-depth", depth);

        assertEquals(2, result.exitCode(), result.stderr());
        assertEquals("", result.stdout());
        assertEquals(0, service.typeHierarchyCalls.get());
    }

    @Test
    void typeHierarchyExplicitDepthIsForwarded() {
        CliTestSupport.Result result = run("symbol", "type-hierarchy", "--index-id", "idx",
                "--qualified-name", "com.example.Derived", "--max-depth", "7");

        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals(7, service.lastMaxDepth);
    }

    @Test
    void typeHierarchyNullPayloadIsANullDocument() {
        service.typeHierarchy = null;

        CliTestSupport.Result result = run("symbol", "type-hierarchy", "--index-id", "idx",
                "--qualified-name", "com.example.NoSuch");

        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals("null\n", result.stdout());
        assertEquals("", result.stderr());
    }

    // ===== call-hierarchy =====

    @Test
    void callHierarchyDefaultsAreBothAndThree() {
        CliTestSupport.Result result = run("symbol", "call-hierarchy", "--index-id", "idx",
                "--qualified-name", "com.example.Derived.caller");

        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals("both", service.lastHierarchyDirection);
        assertEquals(3, service.lastMaxDepth);
        assertEquals(1, service.callHierarchyCalls.get());
    }

    @ParameterizedTest
    @CsvSource({"INCOMING,incoming", "Outgoing,outgoing", "BOTH,both"})
    void callHierarchyDirectionIsNormalizedToLowercase(String given, String expected) {
        CliTestSupport.Result result = run("symbol", "call-hierarchy", "--index-id", "idx",
                "--qualified-name", "com.example.Derived.caller", "--direction", given);

        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals(expected, service.lastHierarchyDirection);
    }

    @Test
    void callHierarchyInvalidDirectionIsUsageError() {
        CliTestSupport.Result result = run("symbol", "call-hierarchy", "--index-id", "idx",
                "--qualified-name", "com.example.Derived.caller", "--direction", "sideways");

        assertEquals(2, result.exitCode(), result.stderr());
        assertEquals("", result.stdout());
        assertEquals(0, service.callHierarchyCalls.get());
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-5", "abc"})
    void callHierarchyInvalidMaxDepthIsUsageError(String depth) {
        CliTestSupport.Result result = run("symbol", "call-hierarchy", "--index-id", "idx",
                "--qualified-name", "com.example.Derived.caller", "--max-depth", depth);

        assertEquals(2, result.exitCode(), result.stderr());
        assertEquals("", result.stdout());
        assertEquals(0, service.callHierarchyCalls.get());
    }

    @Test
    void emptyRootNodePayloadIsStillAnObjectDocument() {
        CliTestSupport.Result result = run("symbol", "call-hierarchy", "--index-id", "idx",
                "--qualified-name", "com.example.NoSuch");

        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals(JsonTool.stringify(service.callHierarchy) + "\n", result.stdout());
    }

    // ===== shared failure semantics =====

    @Test
    void unknownIndexFailsBeforeBothQueries() {
        service.indexIds = new ArrayList<>();

        CliTestSupport.Result type = run("symbol", "type-hierarchy", "--index-id", "missing",
                "--qualified-name", "com.example.Derived");
        CliTestSupport.Result call = run("symbol", "call-hierarchy", "--index-id", "missing",
                "--qualified-name", "com.example.Derived.caller");

        assertEquals(1, type.exitCode());
        assertEquals(1, call.exitCode());
        assertEquals("", type.stdout());
        assertEquals("", call.stdout());
        assertTrue(type.stderr().contains("code=nop.err.code.index-not-found"), type.stderr());
        assertTrue(call.stderr().contains("code=nop.err.code.index-not-found"), call.stderr());
        assertEquals(0, service.typeHierarchyCalls.get());
        assertEquals(0, service.callHierarchyCalls.get());
    }

    @Test
    void serviceFailureMapsToOneForBothQueries() {
        service.queryFailure = new NopException(ERR_TEST_HIERARCHY);

        CliTestSupport.Result type = run("symbol", "type-hierarchy", "--index-id", "idx",
                "--qualified-name", "com.example.Derived");
        CliTestSupport.Result call = run("symbol", "call-hierarchy", "--index-id", "idx",
                "--qualified-name", "com.example.Derived.caller");

        assertEquals(1, type.exitCode());
        assertEquals(1, call.exitCode());
        assertEquals("", type.stdout());
        assertEquals("", call.stdout());
        assertTrue(type.stderr().contains("code=nop.err.code.cli.test-hierarchy-failure"),
                type.stderr());
        assertTrue(call.stderr().contains("code=nop.err.code.cli.test-hierarchy-failure"),
                call.stderr());
    }

    // ===== command tree and help/version =====

    @Test
    void parentHelpListsHierarchyChildren() {
        CliTestSupport.Result result = run("symbol", "--help");

        assertEquals(0, result.exitCode(), result.stderr());
        assertTrue(result.stdout().contains("type-hierarchy"), result.stdout());
        assertTrue(result.stdout().contains("call-hierarchy"), result.stdout());
    }

    @Test
    void helpAndVersionOfHierarchyCommandsShortCircuit() {
        AtomicInteger bootCalls = new AtomicInteger();
        Path dataDir = tempDir.resolve("data");

        for (String subcommand : List.of("type-hierarchy", "call-hierarchy")) {
            CliTestSupport.Result help = runCounting(bootCalls,
                    "--data-dir", dataDir.toString(), "symbol", subcommand, "--help");
            assertEquals(0, help.exitCode(), subcommand + ": " + help.stderr());
            assertFalse(help.stdout().isEmpty(), subcommand + " help must write to stdout");

            CliTestSupport.Result version = runCounting(bootCalls,
                    "--data-dir", dataDir.toString(), "symbol", subcommand, "--version");
            assertEquals(0, version.exitCode(), subcommand + ": " + version.stderr());
            assertTrue(version.stdout().contains("nop-code"), version.stdout());
        }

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
        for (String name : List.of("type-hierarchy", "call-hierarchy")) {
            AbstractSymbolCommand command =
                    (AbstractSymbolCommand) symbol.getSubcommands().get(name).getCommand();
            command.setCodeIndexService(service);
        }
        return commandLine;
    }

    private static SymbolInfoDTO info(String qualifiedName, String name) {
        SymbolInfoDTO info = new SymbolInfoDTO();
        info.setQualifiedName(qualifiedName);
        info.setName(name);
        return info;
    }
}
