package io.nop.code.cli;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exit-code mapping and stdout/stderr routing through the entry: 0 success, 1 execution failure
 * (never -1/255 from an error-code status), 2 usage/input error.
 */
class TestNopCodeCliExitCodes {
    @TempDir
    Path tempDir;

    private final CliTestSupport support = new CliTestSupport();

    @BeforeEach
    void setUp() {
        support.saveProperties();
    }

    @AfterEach
    void tearDown() {
        support.restoreProperties();
    }

    private CliTestSupport.Result run(String... argv) {
        return CliTestSupport.run(argv);
    }

    private String[] withDataDir(String... argv) {
        String[] args = new String[argv.length + 2];
        args[0] = "--data-dir";
        args[1] = tempDir.resolve("data").toString();
        System.arraycopy(argv, 0, args, 2, argv.length);
        return args;
    }

    @Test
    void nopExceptionMapsToOne() {
        CliTestSupport.Result result = run(withDataDir("fail"));

        assertEquals(1, result.exitCode());
        assertNotEquals(-1, result.exitCode());
        assertNotEquals(255, result.exitCode());
        assertEquals("", result.stdout());
        assertEquals(1, result.stderr().lines().count(), result.stderr());
        assertTrue(result.stderr().contains("code=nop.err.code.cli.test-failure"), result.stderr());
    }

    @Test
    void invalidPathArgumentMapsToUsageExitCode() {
        // NUL 在任何文件系统上都非合法路径字符：Path.of 抛 InvalidPathException（F-06）
        CliTestSupport.Result result = run("--data-dir", tempDir + "/bad\0dir", "index", tempDir.toString());

        assertEquals(2, result.exitCode(), "invalid path must map to EXIT_USAGE");
        assertEquals("", result.stdout());
        assertEquals(1, result.stderr().lines().count(), result.stderr());
        assertTrue(result.stderr().contains("nop.err.code.cli.invalid-path"), result.stderr());
    }

    @Test
    void stacktraceAppendsFramesToStderr() {
        CliTestSupport.Result result = run(withDataDir("--stacktrace", "fail"));

        assertEquals(1, result.exitCode());
        assertEquals("", result.stdout());
        assertTrue(result.stderr().contains("code=nop.err.code.cli.test-failure"), result.stderr());
        assertTrue(result.stderr().contains("at io.nop.code.cli"), result.stderr());
        assertTrue(result.stderr().lines().count() > 1, result.stderr());
    }

    @Test
    void parameterTypeErrorIsUsageError() {
        CliTestSupport.Result result = run("count", "--count", "abc");

        assertEquals(2, result.exitCode());
        assertEquals("", result.stdout());
    }

    @Test
    void missingDbValueIsUsageError() {
        CliTestSupport.Result result = run("--db");

        assertEquals(2, result.exitCode());
        assertEquals("", result.stdout());
    }

    @Test
    void unknownOptionIsUsageError() {
        CliTestSupport.Result result = run("--no-such-option", "ok");

        assertEquals(2, result.exitCode());
        assertEquals("", result.stdout());
    }

    @Test
    void successIsZeroWithSinglePayloadLine() {
        CliTestSupport.Result result = run(withDataDir("ok"));

        assertEquals(0, result.exitCode());
        assertEquals("{\"command\":\"ok\"}\n", result.stdout());
        assertEquals("", result.stderr());
    }

    @Test
    void noArgumentsIsUsageError() {
        CliTestSupport.Result result = run();

        assertEquals(2, result.exitCode());
        assertEquals("", result.stdout());
        assertTrue(result.stderr().contains("Usage: nop-code"), result.stderr());
    }

    @Test
    void unknownSubcommandIsUsageError() {
        CliTestSupport.Result result = run("does-not-exist");

        assertEquals(2, result.exitCode());
        assertEquals("", result.stdout());
    }

    @Test
    void productionRootDoesNotKnowTestCommands() {
        try (CliTestSupport.Captured captured = new CliTestSupport.Captured()) {
            int exitCode = NopCodeCliMain.run(new String[]{"smoke"},
                    new CommandLine(new NopCodeRootCommand()), (args, task) -> task.getAsInt());

            assertEquals(2, exitCode);
            assertEquals("", captured.out());
            assertTrue(captured.err().contains("Unmatched argument"), captured.err());
        }
    }
}
