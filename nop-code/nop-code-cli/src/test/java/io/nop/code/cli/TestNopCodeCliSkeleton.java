package io.nop.code.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Root command contract: the root command exists, help/version short-circuit to stdout with exit
 * code 0, and every registered business command is a known subcommand.
 */
class TestNopCodeCliSkeleton {
    @TempDir
    Path tempDir;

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

    @Test
    void indexIsAKnownSubcommand() {
        RunResult help = run("--help");
        assertTrue(help.stdout.contains("index"), help.stdout);

        RunResult result = runWithDataDir("index");

        assertEquals(2, result.exitCode, result.stderr);
        assertEquals("", result.stdout);
        assertFalse(result.stderr.contains("Unmatched argument"), result.stderr);
    }

    @Test
    void exportIsAKnownSubcommand() {
        RunResult help = run("--help");
        assertTrue(help.stdout.contains("export"), help.stdout);

        RunResult result = runWithDataDir("export");

        assertEquals(2, result.exitCode, result.stderr);
        assertEquals("", result.stdout);
        assertFalse(result.stderr.contains("Unmatched argument"), result.stderr);
        assertTrue(result.stderr.contains("--index-id"), result.stderr);
    }

    @Test
    void resourceDepsIsAKnownSubcommand() {
        RunResult help = run("--help");
        assertTrue(help.stdout.contains("resource-deps"), help.stdout);

        RunResult result = runWithDataDir("resource-deps");

        assertEquals(2, result.exitCode, result.stderr);
        assertEquals("", result.stdout);
        assertFalse(result.stderr.contains("Unmatched argument"), result.stderr);
        assertTrue(result.stderr.contains("--index-id"), result.stderr);
    }

    @Test
    void graphIsAKnownSubcommand() {
        RunResult help = run("--help");
        assertTrue(help.stdout.contains("graph"), help.stdout);

        RunResult result = runWithDataDir("graph");

        assertEquals(2, result.exitCode, result.stderr);
        assertEquals("", result.stdout);
        assertFalse(result.stderr.contains("Unmatched argument"), result.stderr);
        assertTrue(result.stderr.contains("--index-id"), result.stderr);
    }

    @Test
    void symbolIsAKnownSubcommand() {
        RunResult help = run("--help");
        assertTrue(help.stdout.contains("symbol"), help.stdout);

        RunResult result = runWithDataDir("symbol");

        assertEquals(2, result.exitCode, result.stderr);
        assertEquals("", result.stdout);
        assertFalse(result.stderr.contains("Unmatched argument"), result.stderr);
    }

    private RunResult run(String... argv) {
        return run(new ArrayList<>(Arrays.asList(argv)));
    }

    /** Known-subcommand invocations reach bootstrap option handling, so they use a temp data dir. */
    private RunResult runWithDataDir(String... argv) {
        List<String> args = new ArrayList<>();
        args.add("--data-dir");
        args.add(tempDir.resolve("data").toString());
        args.addAll(Arrays.asList(argv));
        return run(args);
    }

    private RunResult run(List<String> argv) {
        PrintStream oldOut = System.out;
        PrintStream oldErr = System.err;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
            System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
            // Fake boot runner: no container is started; the command layer still runs.
            int exitCode = NopCodeCliMain.run(argv.toArray(new String[0]),
                    new CommandLine(new NopCodeRootCommand()), (args, task) -> task.getAsInt());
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
