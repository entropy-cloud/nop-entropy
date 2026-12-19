package io.nop.code.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import picocli.CommandLine;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 1 skeleton contract: the root command exists, help/version short-circuit to stdout with
 * exit code 0, and the not-yet-implemented business command names are unknown subcommands.
 */
class TestNopCodeCliSkeleton {

    @Test
    void rootCommandNameIsNopCode() {
        assertEquals("nop-code", new CommandLine(new NopCodeRootCommand()).getCommandName());
    }

    @Test
    void helpExitsZeroAndWritesStdout() {
        RunResult result = run("--help");

        assertEquals(0, result.exitCode);
        assertTrue(result.stdout.contains("Usage: nop-code"), result.stdout);
        assertEquals("", result.stderr);
    }

    @Test
    void versionExitsZeroAndWritesExactlyOneLine() {
        RunResult result = run("--version");

        assertEquals(0, result.exitCode);
        assertEquals(1, result.stdout.lines().count(), result.stdout);
        assertEquals("nop-code dev", result.stdout.trim());
        assertEquals("", result.stderr);
    }

    @ParameterizedTest
    @ValueSource(strings = {"index", "export", "graph", "symbol"})
    void businessCommandIsUnknownSubcommand(String name) {
        RunResult result = run(name);

        assertEquals(2, result.exitCode);
        assertEquals("", result.stdout);
        assertTrue(result.stderr.contains("Unmatched argument"), result.stderr);
    }

    private RunResult run(String... argv) {
        PrintStream oldOut = System.out;
        PrintStream oldErr = System.err;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
            System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
            int exitCode = NopCodeCliMain.run(argv);
            return new RunResult(exitCode, out.toString(StandardCharsets.UTF_8),
                    err.toString(StandardCharsets.UTF_8));
        } finally {
            System.setOut(oldOut);
            System.setErr(oldErr);
        }
    }

    private record RunResult(int exitCode, String stdout, String stderr) {
    }
}
