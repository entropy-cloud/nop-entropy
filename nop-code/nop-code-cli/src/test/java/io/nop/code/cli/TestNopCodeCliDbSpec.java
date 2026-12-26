package io.nop.code.cli;

import io.nop.dao.DaoConfigs;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code --db} discrimination, path normalization and credential rejection, exercised through the
 * CLI entry with a fake boot runner (no container).
 */
class TestNopCodeCliDbSpec {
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
        List<String> args = new ArrayList<>();
        args.add("--data-dir");
        args.add(tempDir.resolve("data").toString());
        args.addAll(Arrays.asList(argv));
        return CliTestSupport.run(args.toArray(new String[0]));
    }

    private String jdbcUrl() {
        return System.getProperty(BootstrapOptions.SYS_DATASOURCE_URL);
    }

    private String driver() {
        return System.getProperty(BootstrapOptions.SYS_DATASOURCE_DRIVER);
    }

    @Test
    void memorySpec() {
        CliTestSupport.Result result = run("--db", "mem", "ok");

        assertEquals(0, result.exitCode());
        assertEquals("jdbc:h2:mem:nop-code-cli;DB_CLOSE_DELAY=-1", jdbcUrl());
        assertEquals("org.h2.Driver", driver());
    }

    @Test
    void relativeFileSpecIsNormalizedAgainstWorkingDirectory() {
        CliTestSupport.Result result = run("--db", "relative/dir/db", "ok");

        assertEquals(0, result.exitCode());
        String expected = Path.of("relative/dir/db").toAbsolutePath().normalize()
                .toString().replace('\\', '/');
        assertEquals("jdbc:h2:file:" + expected, jdbcUrl());
        assertEquals("org.h2.Driver", driver());
    }

    @Test
    void defaultDbIsDataDirDb() {
        CliTestSupport.Result result = run("ok");

        assertEquals(0, result.exitCode());
        String expected = tempDir.resolve("data").resolve("db").toAbsolutePath().normalize()
                .toString().replace('\\', '/');
        assertEquals("jdbc:h2:file:" + expected, jdbcUrl());
    }

    /**
     * AUTO_COMPACT is an H2 1.x connection setting; H2 2.x rejects it at connect time.
     * The URL builder must gate it on the driver's major version (deterministic, no
     * connection involved).
     */
    @Test
    void h2FileUrlAppendsAutoCompactOnlyForH1() {
        Path path = Path.of("/tmp/x/db");
        assertTrue(BootstrapOptions.h2FileUrl(path, 1).endsWith(";AUTO_COMPACT=20000"),
                BootstrapOptions.h2FileUrl(path, 1));
        assertEquals("jdbc:h2:file:" + path, BootstrapOptions.h2FileUrl(path, 2));
        assertEquals("jdbc:h2:file:" + path, BootstrapOptions.h2FileUrl(path, 0));
    }

    @Test
    void jdbcH2SpecIsUsedAsIs() {
        CliTestSupport.Result result = run("--db", "jdbc:h2:mem:custom", "ok");

        assertEquals(0, result.exitCode());
        assertEquals("jdbc:h2:mem:custom", jdbcUrl());
        assertEquals("org.h2.Driver", driver());
    }

    @Test
    void jdbcMysqlSpecIsUsedAsIs() {
        CliTestSupport.Result result = run("--db", "jdbc:mysql://localhost:3306/demo", "ok");

        assertEquals(0, result.exitCode());
        assertEquals("jdbc:mysql://localhost:3306/demo", jdbcUrl());
        assertEquals("com.mysql.cj.jdbc.Driver", driver());
    }

    @Test
    void unknownJdbcSchemeIsUsageError() {
        CliTestSupport.Result result = run("--db", "jdbc:postgresql://host/db", "ok");

        assertEquals(2, result.exitCode());
        assertEquals("", result.stdout());
        assertTrue(result.stderr().trim().matches(
                        "^nop-code: error: .+ \\(code=nop\\.err\\.code\\.cli\\.invalid-db-spec\\)$"),
                result.stderr());
        assertEquals(null, jdbcUrl());
    }

    @Test
    void h2UrlWithPasswordIsRejectedWithoutEcho() {
        String value = "jdbc:h2:file:" + tempDir.resolve("x") + ";USER=sa;PASSWORD=topsecret";

        CliTestSupport.Result result = run("--db", value, "ok");

        assertEquals(2, result.exitCode());
        assertEquals("", result.stdout());
        assertTrue(result.stderr().contains("code=nop.err.code.cli.db-url-contains-secret"), result.stderr());
        assertFalse(result.stderr().contains("topsecret"), result.stderr());
        assertFalse(result.stderr().contains(value), result.stderr());
    }

    @Test
    void mysqlUrlWithPasswordParamIsRejected() {
        CliTestSupport.Result result = run("--db", "jdbc:mysql://host/db?PASSWORD=topsecret", "ok");

        assertEquals(2, result.exitCode());
        assertTrue(result.stderr().contains("code=nop.err.code.cli.db-url-contains-secret"), result.stderr());
        assertFalse(result.stderr().contains("topsecret"), result.stderr());
    }

    @Test
    void secretParamNamesAreCaseInsensitive() {
        CliTestSupport.Result result = run("--db", "jdbc:mysql://host/db?PaSsWoRd=topsecret", "ok");

        assertEquals(2, result.exitCode());
        assertTrue(result.stderr().contains("code=nop.err.code.cli.db-url-contains-secret"), result.stderr());
    }

    @Test
    void userInfoInJdbcUrlIsRejected() {
        CliTestSupport.Result result = run("--db", "jdbc:mysql://user:topsecret@host/db", "ok");

        assertEquals(2, result.exitCode());
        assertTrue(result.stderr().contains("code=nop.err.code.cli.db-url-contains-secret"), result.stderr());
        assertFalse(result.stderr().contains("topsecret"), result.stderr());
        assertFalse(result.stderr().contains("jdbc:mysql://user:topsecret@host/db"), result.stderr());
    }

    @Test
    void atSignInFilePathIsLegal() {
        CliTestSupport.Result result = run("--db", tempDir.resolve("foo@bar/db").toString(), "ok");

        assertEquals(0, result.exitCode());
        assertTrue(jdbcUrl().startsWith("jdbc:h2:file:"), jdbcUrl());
        assertTrue(jdbcUrl().contains("/foo@bar/db"), jdbcUrl());
    }

    @Test
    void dataDirNotWritableIsEnvironmentFailure() throws IOException {
        Path plainFile = Files.createFile(tempDir.resolve("plain-file"));
        AtomicInteger bootCalls = new AtomicInteger();

        CliTestSupport.Result result = CliTestSupport.run(CliTestCommands::commandLine, (args, task) -> {
            bootCalls.incrementAndGet();
            return task.getAsInt();
        }, "--data-dir", plainFile.resolve("nested").toString(), "ok");

        assertEquals(1, result.exitCode());
        assertEquals("", result.stdout());
        assertTrue(result.stderr().contains("code=nop.err.code.cli.data-dir-not-writable"), result.stderr());
        assertEquals(0, bootCalls.get(), "environment failure must not start the container");
    }

    @Test
    void artifactRootNotWritableIsEnvironmentFailure() throws IOException {
        Path plainFile = Files.createFile(tempDir.resolve("plain-file"));

        CliTestSupport.Result result = run("--artifact-root", plainFile.resolve("nested").toString(), "ok");

        assertEquals(1, result.exitCode());
        assertEquals("", result.stdout());
        assertTrue(result.stderr().contains("code=nop.err.code.cli.artifact-root-not-writable"), result.stderr());
        assertFalse(result.stderr().contains("data-dir-not-writable"), result.stderr());
    }

    @Test
    void artifactRootDefaultsToDataDirArtifacts() {
        CliTestSupport.Result result = run("ok");

        assertEquals(0, result.exitCode());
        Path expected = tempDir.resolve("data").resolve("artifacts").toAbsolutePath().normalize();
        assertEquals(expected.toString(), System.getProperty(BootstrapOptions.SYS_ARTIFACT_ROOT));
        assertTrue(Files.isDirectory(expected), "default artifact root must be created");
    }

    @Test
    void relativeArtifactRootIsNormalized() throws IOException {
        Path relative = Path.of("_tmp", "cli-test-artifacts");
        try {
            CliTestSupport.Result result = run("--artifact-root", relative.toString(), "ok");

            assertEquals(0, result.exitCode());
            assertEquals(relative.toAbsolutePath().normalize().toString(),
                    System.getProperty(BootstrapOptions.SYS_ARTIFACT_ROOT));
        } finally {
            deleteRecursively(relative.toAbsolutePath().normalize());
        }
    }

    @Test
    void configChainCredentialsAreNotOverridden() {
        System.setProperty("nop.datasource.username", "chain-user");
        System.setProperty("nop.datasource.password", "chain-pass");
        io.nop.api.core.config.AppConfig.getConfigProvider().reset();

        CliTestSupport.Result result = run("ok");

        assertEquals(0, result.exitCode());
        assertEquals("chain-user", DaoConfigs.CFG_DATASOURCE_USERNAME.get());
        assertEquals("chain-pass", DaoConfigs.CFG_DATASOURCE_PASSWORD.get());
        assertNotEquals("sa", DaoConfigs.CFG_DATASOURCE_USERNAME.get());
    }

    private static void deleteRecursively(Path path) throws IOException {
        if (!Files.exists(path)) {
            return;
        }
        try (var stream = Files.walk(path)) {
            List<Path> paths = stream.sorted(java.util.Comparator.reverseOrder()).toList();
            for (Path item : paths) {
                Files.deleteIfExists(item);
            }
        }
    }
}
