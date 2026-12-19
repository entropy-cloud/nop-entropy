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
}
