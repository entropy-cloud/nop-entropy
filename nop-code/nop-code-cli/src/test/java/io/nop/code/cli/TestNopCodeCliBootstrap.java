package io.nop.code.cli;

import io.nop.api.core.ApiConfigs;
import io.nop.api.core.config.AppConfig;
import io.nop.boot.NopApplication;
import io.nop.boot.NopBootConfigs;
import io.nop.core.CoreConfigs;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.lang.json.JsonTool;
import io.nop.core.resource.ResourceHelper;
import io.nop.orm.OrmConfigs;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.joran.JoranConfigurator;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Container bootstrap smoke: argv → prescan → NopApplication → container → command → stdout.
 *
 * <p>Plain JUnit with a manual bootstrap (no nop-autotest-junit dependency). The output capture is
 * class-level because logback resolves the stderr appender stream when it initializes; streams are
 * restored (and logback reset) after the class.
 */
class TestNopCodeCliBootstrap {
    @TempDir
    Path tempDir;

    private final CliTestSupport support = new CliTestSupport();

    private static CliTestSupport.Captured captured;

    @BeforeAll
    static void openCapture() throws Exception {
        captured = new CliTestSupport.Captured();
        LoggerContext context = loggerContext();
        context.reset();
        JoranConfigurator configurator = new JoranConfigurator();
        configurator.setContext(context);
        configurator.doConfigure(
                TestNopCodeCliBootstrap.class.getClassLoader().getResource("logback.xml"));
    }

    @AfterAll
    static void closeCapture() {
        try {
            destroyContainer();
        } finally {
            loggerContext().reset();
            captured.close();
        }
    }

    @BeforeEach
    void setUp() {
        support.saveProperties();
        captured.reset();
    }

    @AfterEach
    void tearDown() {
        try {
            destroyContainer();
        } finally {
            support.restoreProperties();
            captured.reset();
        }
    }

    @Test
    void containerSmokeOnH2FileDatabase() throws Exception {
        Path dbBase = tempDir.resolve("db");

        CliTestSupport.Result result = run(args("--db", dbBase.toString(), "smoke"));

        assertEquals(0, result.exitCode(), result.stderr());
        assertTrue(Files.exists(tempDir.resolve("db.mv.db")), "H2 file database must be created");
        assertEquals(1, result.stdout().lines().count(), result.stdout());
        assertTrue(result.stdout().endsWith("\n"), result.stdout());

        Map<String, Object> payload = parse(result.stdout());
        assertEquals("smoke", payload.get("command"));
        assertEquals("present", payload.get("codeIndexService"));
        assertEquals("present", payload.get("exporter"));
        assertEquals("present", payload.get("httpClient"));
        assertEquals("present", payload.get("dao"));

        assertEquals(1, countNopCodeIndexTable(dbBase));

        assertFalse(CoreConfigs.CFG_INCLUDE_CURRENT_PROJECT_RESOURCES.get());
        assertEquals("", CoreConfigs.CFG_RESOURCE_DIR_OVERRIDE_VFS.get());
        assertNull(ResourceHelper.getOverrideVFsDir());
        assertTrue(OrmConfigs.CFG_INIT_DATABASE_SCHEMA.get());
        assertFalse(NopBootConfigs.CFG_BANNER_ENABLED.get());
        assertEquals("en", ApiConfigs.CFG_APPLICATION_LOCALE.get());
    }

    @Test
    void secondRunOnSameFileDatabaseSucceeds() {
        Path dbBase = tempDir.resolve("db");

        CliTestSupport.Result first = run(args("--db", dbBase.toString(), "smoke"));
        assertEquals(0, first.exitCode(), first.stderr());

        destroyContainer();
        captured.reset();

        CliTestSupport.Result second = run(args("--db", dbBase.toString(), "smoke"));
        assertEquals(0, second.exitCode(), second.stderr());
    }

    @Test
    void memoryDatabaseSmoke() {
        CliTestSupport.Result result = run(args("--db", "mem", "smoke"));

        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals(1, result.stdout().lines().count(), result.stdout());
    }

    @Test
    void containerFailureMapsToOne() {
        CliTestSupport.Result result = run(
                args("--db", tempDir.resolve("db").toString(), "containerfail"));

        assertEquals(1, result.exitCode());
        assertEquals("", result.stdout());
        assertTrue(result.stderr().contains("code=nop.err.code.cli.test-failure"), result.stderr());
        assertTrue(result.stderr().contains("nop-code: error: "), result.stderr());
    }

    @Test
    void warnLogGoesToStderrOnly() {
        CliTestSupport.Result result = run(args("--db", tempDir.resolve("db").toString(), "warn"));

        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals("{\"command\":\"warn\"}\n", result.stdout());
        assertTrue(result.stderr().contains("nop-code-cli test warning"), result.stderr());
        assertTrue(result.stderr().contains("WARN"), result.stderr());
    }

    private CliTestSupport.Result run(String... argv) {
        int exitCode = NopCodeCliMain.run(argv, CliTestCommands.commandLine(),
                (args, task) -> new NopApplication().run(args, task));
        return new CliTestSupport.Result(exitCode, captured.out(), captured.err());
    }

    private String[] args(String... extra) {
        List<String> all = new ArrayList<>();
        all.add("--data-dir");
        all.add(tempDir.resolve("data").toString());
        all.add("--artifact-root");
        all.add(tempDir.resolve("artifacts").toString());
        all.addAll(Arrays.asList(extra));
        return all.toArray(new String[0]);
    }

    private static void destroyContainer() {
        if (CoreInitialization.isInitialized()) {
            CoreInitialization.destroy();
        }
        AppConfig.getConfigProvider().reset();
    }

    private static LoggerContext loggerContext() {
        return (LoggerContext) LoggerFactory.getILoggerFactory();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parse(String json) {
        return (Map<String, Object>) JsonTool.parse(json);
    }

    private static int countNopCodeIndexTable(Path dbBase) throws Exception {
        String url = "jdbc:h2:file:"
                + dbBase.toAbsolutePath().normalize().toString().replace('\\', '/');
        try (Connection conn = DriverManager.getConnection(url, "sa", "");
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_NAME = 'NOP_CODE_INDEX'")) {
            assertTrue(rs.next());
            return rs.getInt(1);
        }
    }
}
