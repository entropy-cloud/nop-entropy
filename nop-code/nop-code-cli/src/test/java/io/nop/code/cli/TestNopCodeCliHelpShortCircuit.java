package io.nop.code.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Parse-first contract: help/version short-circuit after a successful parse, before {@code --db}
 * validation and before any container/bootstrap work.
 */
class TestNopCodeCliHelpShortCircuit {
    @TempDir
    Path tempDir;

    private CliTestSupport.Result runCounting(AtomicInteger bootCalls, String... argv) {
        return CliTestSupport.run(CliTestCommands::commandLine, (args, task) -> {
            bootCalls.incrementAndGet();
            return task.getAsInt();
        }, argv);
    }

    @Test
    void helpWinsOverInvalidDb() {
        AtomicInteger bootCalls = new AtomicInteger();

        CliTestSupport.Result result = runCounting(bootCalls,
                "--help", "--db", "jdbc:postgresql://host/db");

        assertEquals(0, result.exitCode());
        assertTrue(result.stdout().contains("Usage: nop-code"), result.stdout());
        assertEquals("", result.stderr());
        assertEquals(0, bootCalls.get(), "help must not start the boot runner");
    }

    @Test
    void helpDoesNotApplyBootOptions() {
        AtomicInteger bootCalls = new AtomicInteger();
        Path nested = tempDir.resolve("nested");

        CliTestSupport.Result result = runCounting(bootCalls,
                "--help", "--db", "jdbc:postgresql://host/db", "--data-dir", nested.toString());

        assertEquals(0, result.exitCode());
        assertFalse(Files.exists(nested), "help must not reach applyBootOptions");
        assertEquals(0, bootCalls.get(), "help must not start the boot runner");
    }

    @Test
    void versionWinsOverCredentialUrl() {
        AtomicInteger bootCalls = new AtomicInteger();

        CliTestSupport.Result result = runCounting(bootCalls,
                "--version", "--db", "jdbc:mysql://u:p@host/db");

        assertEquals(0, result.exitCode());
        assertEquals(1, result.stdout().lines().count(), result.stdout());
        assertEquals("", result.stderr());
        assertEquals(0, bootCalls.get(), "version must not start the boot runner");
    }

    @Test
    void subcommandHelpAndVersionShortCircuitToo() {
        AtomicInteger bootCalls = new AtomicInteger();
        Path dataDir = tempDir.resolve("data");

        CliTestSupport.Result graphHelp = runCounting(bootCalls,
                "--data-dir", dataDir.toString(), "graph", "--help");
        assertEquals(0, graphHelp.exitCode());
        assertTrue(graphHelp.stdout().contains("Usage:"), graphHelp.stdout());
        assertFalse(Files.exists(dataDir), "subcommand help must not create the data directory");

        CliTestSupport.Result exportHelp = runCounting(bootCalls,
                "--data-dir", dataDir.toString(), "export", "--help");
        assertEquals(0, exportHelp.exitCode());
        assertTrue(exportHelp.stdout().contains("Usage:"), exportHelp.stdout());

        CliTestSupport.Result graphVersion = runCounting(bootCalls,
                "--data-dir", dataDir.toString(), "graph", "--version");
        assertEquals(0, graphVersion.exitCode());
        assertTrue(graphVersion.stdout().contains("nop-code"), graphVersion.stdout());

        CliTestSupport.Result exportVersion = runCounting(bootCalls,
                "--data-dir", dataDir.toString(), "export", "--version");
        assertEquals(0, exportVersion.exitCode());
        assertTrue(exportVersion.stdout().contains("nop-code"), exportVersion.stdout());

        assertEquals(0, bootCalls.get(), "help/version at any level must not start the boot runner");
        assertFalse(Files.exists(dataDir), "help/version must not create the data directory");
    }

    @Test
    void subcommandHelpWinsOverInvalidDb() {
        AtomicInteger bootCalls = new AtomicInteger();

        CliTestSupport.Result result = runCounting(bootCalls,
                "--db", "jdbc:postgresql://host/db", "graph", "--help");

        assertEquals(0, result.exitCode());
        assertTrue(result.stdout().contains("Usage:"), result.stdout());
        assertEquals(0, bootCalls.get());
    }

    @Test
    void realParseErrorsAreNotMaskedByHelp() {
        AtomicInteger bootCalls = new AtomicInteger();

        CliTestSupport.Result unknownOption = runCounting(bootCalls, "--bad", "graph", "--help");
        assertEquals(2, unknownOption.exitCode(), "an unknown root option is still a parse error");

        CliTestSupport.Result badEnum = runCounting(bootCalls, "graph", "--help", "--format", "yaml");
        assertEquals(2, badEnum.exitCode(), "an invalid enum value is still a parse error");

        CliTestSupport.Result missingValue = runCounting(bootCalls, "graph", "--index-id", "--help");
        assertEquals(2, missingValue.exitCode(), "a missing option value is still a parse error");

        assertEquals(0, bootCalls.get());
    }
}
