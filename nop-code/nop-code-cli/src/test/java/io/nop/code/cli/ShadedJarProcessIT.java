package io.nop.code.cli;

import io.nop.core.lang.json.JsonTool;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Process-level smoke of the shaded jar (design §3.2/§3.7): the only layer that runs {@code main}
 * through {@code java -jar} instead of the test classpath.
 *
 * <p>Run explicitly with
 * {@code ib-run test --class nop-code-cli:io.nop.code.cli.ShadedJarProcessIT --force --json};
 * the name does not match the surefire default includes. Child stdout/stderr are redirected to
 * files (no pipe can fill up), each child is bounded by a timeout and force-killed on expiry, and
 * every pid/exit is appended to {@code target/shaded-jar-process-report.txt}.
 */
@Timeout(600)
class ShadedJarProcessIT {
    private static final String PROJECT_VERSION = "1.0.0-SNAPSHOT";
    private static final long PROCESS_TIMEOUT_SECONDS = 180;

    @TempDir
    Path tempDir;

    private static Path jarPath;

    @BeforeAll
    static void locateJar() {
        Path moduleDir = Path.of("").toAbsolutePath().normalize();
        jarPath = moduleDir.resolve("target").resolve("nop-code.jar");
        if (!Files.isRegularFile(jarPath)) {
            throw new AssertionError("shaded jar is missing: " + jarPath
                    + " (run ./mvnw -o -pl nop-code/nop-code-cli -am -Dmaven.test.skip=true package first)");
        }
    }

    @Test
    void versionAndHelpShortCircuitWithoutCreatingDataDir() throws Exception {
        Path cwd = Files.createDirectories(tempDir.resolve("entry-cwd"));
        Path dataDir = tempDir.resolve("entry-data");

        ProcessResult version = runJar(cwd, "--data-dir", dataDir.toString(), "--version");
        assertEquals(0, version.exit(), version.stderr());
        assertEquals(1, version.stdout().lines().count(), version.stdout());
        assertEquals("nop-code " + PROJECT_VERSION, version.stdout().trim());
        assertEquals("", version.stderr(), "version must not write diagnostics");
        assertFalse(Files.exists(dataDir), "version must not create the data directory");

        ProcessResult help = runJar(cwd, "--data-dir", dataDir.toString(), "--help");
        assertEquals(0, help.exit(), help.stderr());
        assertTrue(help.stdout().contains("Usage: nop-code"), help.stdout());
        assertEquals("", help.stderr(), "help must not write diagnostics");
        assertFalse(Files.exists(dataDir), "help must not create the data directory");

        ProcessResult exportHelp = runJar(cwd, "--data-dir", dataDir.toString(), "export", "--help");
        assertEquals(0, exportHelp.exit(), exportHelp.stderr());
        assertTrue(exportHelp.stdout().contains("Usage: nop-code"), exportHelp.stdout());
        assertEquals("", exportHelp.stderr(), "subcommand help must not write diagnostics");
        assertFalse(Files.exists(dataDir), "subcommand help must not create the data directory");
    }

    @Test
    void indexAndExportRoundTripAcrossTwoJvmsWithNegativeControl() throws Exception {
        Path cwd = Files.createDirectories(tempDir.resolve("roundtrip-cwd"));
        Path project = CodeCliTestSupport.createJavaProject(tempDir.resolve("project"));
        Path dataDir = tempDir.resolve("roundtrip-data");
        Path db = tempDir.resolve("roundtrip-db");
        String indexId = "smoke-1";

        Path dbFile = Path.of(db + ".mv.db");
        ProcessResult index = runJar(cwd, "--data-dir", dataDir.toString(), "--db", db.toString(),
                "index", "--project", project.toString(), "--index-id", indexId);
        assertEquals(0, index.exit(), index.stderr());
        assertSinglePayload(index);
        Map<String, Object> indexPayload = parse(index.stdout());
        assertEquals(indexId, indexPayload.get("indexId"));
        assertTrue(Files.exists(dbFile), "process A must persist the H2 file database: " + dbFile);

        ProcessResult export = runJar(cwd, "--data-dir", dataDir.toString(), "--db", db.toString(),
                "export", "--index-id", indexId, "--collections", "symbols");
        assertEquals(0, export.exit(), export.stderr());
        assertSinglePayload(export);
        Map<String, Object> exportPayload = parse(export.stdout());
        assertEquals(indexId, exportPayload.get("indexId"));
        assertFalse(((List<?>) exportPayload.get("symbols")).isEmpty(),
                "the export must contain symbols from the index built by process A");

        // Negative control: a fresh in-memory database and a different data dir cannot see A's
        // index, so B's success above is proven to come from A's persisted state.
        ProcessResult control = runJar(cwd, "--data-dir", tempDir.resolve("control-data").toString(),
                "--db", "mem", "export", "--index-id", indexId, "--collections", "symbols");
        assertEquals(1, control.exit(), control.stderr());
        assertEquals("", control.stdout(), "a failed export must not write a payload");
        assertTrue(control.stderr().contains("nop.err.code.index-not-found"), control.stderr());
    }

    @Test
    void rogueCwdVfsTreesAreIgnored() throws Exception {
        Path cwd = Files.createDirectories(tempDir.resolve("rogue-cwd"));
        byte[] corrupted = "this is not a beans xml <<<".getBytes(StandardCharsets.UTF_8);
        for (Path root : List.of(cwd.resolve("_vfs"), cwd.resolve("src/main/resources/_vfs"))) {
            Path rogue = root.resolve("nop/code/beans/app-service.beans.xml");
            Files.createDirectories(rogue.getParent());
            Files.write(rogue, corrupted);
        }

        Path project = CodeCliTestSupport.createJavaProject(tempDir.resolve("rogue-project"));
        Path dataDir = tempDir.resolve("rogue-data");
        Path db = tempDir.resolve("rogue-db");
        String indexId = "rogue-1";

        ProcessResult index = runJar(cwd, "--data-dir", dataDir.toString(), "--db", db.toString(),
                "index", "--project", project.toString(), "--index-id", indexId);
        assertEquals(0, index.exit(), index.stderr());
        assertSinglePayload(index);
        assertEquals(indexId, parse(index.stdout()).get("indexId"));

        ProcessResult export = runJar(cwd, "--data-dir", dataDir.toString(), "--db", db.toString(),
                "export", "--index-id", indexId, "--collections", "symbols");
        assertEquals(0, export.exit(), export.stderr());
        assertSinglePayload(export);
        assertFalse(((List<?>) parse(export.stdout()).get("symbols")).isEmpty());
    }

    private void assertSinglePayload(ProcessResult result) {
        assertEquals(1, result.stdout().lines().count(), result.stdout());
        assertTrue(result.stdout().endsWith("\n"), "one payload plus one newline");
        assertFalse(result.stdout().startsWith("["), "no log lines on stdout: " + result.stdout());
    }

    private ProcessResult runJar(Path cwd, String... args) throws Exception {
        List<String> command = new ArrayList<>();
        command.add(javaBinary());
        command.add("-jar");
        command.add(jarPath.toString());
        command.addAll(Arrays.asList(args));

        Path stdout = Files.createTempFile(tempDir, "stdout-", ".txt");
        Path stderr = Files.createTempFile(tempDir, "stderr-", ".txt");
        ProcessBuilder builder = new ProcessBuilder(command)
                .directory(cwd.toFile())
                .redirectOutput(stdout.toFile())
                .redirectError(stderr.toFile());
        Process process = builder.start();
        long pid = process.pid();
        int exit;
        try {
            if (!process.waitFor(PROCESS_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new AssertionError("process " + pid + " timed out: " + command);
            }
            exit = process.exitValue();
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                process.waitFor(30, TimeUnit.SECONDS);
            }
        }
        assertFalse(process.isAlive(), "process " + pid + " must be gone after the call");

        ProcessResult result = new ProcessResult(pid, exit, Files.readString(stdout),
                Files.readString(stderr), String.join(" ", command));
        record(result);
        return result;
    }

    private void record(ProcessResult result) throws IOException {
        Path report = Path.of("").toAbsolutePath().normalize()
                .resolve("target/shaded-jar-process-report.txt");
        String line = "pid=" + result.pid() + " exit=" + result.exit() + " command=" + result.command()
                + System.lineSeparator();
        Files.writeString(report, line, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    private static String javaBinary() {
        String executable = System.getProperty("os.name", "").toLowerCase().contains("win")
                ? "java.exe" : "java";
        return Path.of(System.getProperty("java.home"), "bin", executable).toString();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parse(String json) {
        return (Map<String, Object>) JsonTool.parse(json);
    }

    private record ProcessResult(long pid, int exit, String stdout, String stderr, String command) {
    }
}
