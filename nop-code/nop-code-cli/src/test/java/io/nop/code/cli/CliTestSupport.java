package io.nop.code.cli;

import io.nop.api.core.config.AppConfig;
import picocli.CommandLine;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

final class CliTestSupport {
    static final String[] MANAGED_PROPERTIES = {
            BootstrapOptions.SYS_DATASOURCE_URL,
            BootstrapOptions.SYS_DATASOURCE_DRIVER,
            BootstrapOptions.SYS_DATA_DIR,
            BootstrapOptions.SYS_ARTIFACT_ROOT,
            "nop.datasource.username",
            "nop.datasource.password",
            "nop.core.resource.include-current-project-resources",
            "nop.core.resource.dir-override-vfs",
            "nop.orm.init-database-schema",
            "nop.banner.enabled",
            "nop.application.locale"
    };

    private final Map<String, String> savedProperties = new LinkedHashMap<>();

    void saveProperties() {
        savedProperties.clear();
        for (String name : MANAGED_PROPERTIES) {
            savedProperties.put(name, System.getProperty(name));
        }
    }

    void restoreProperties() {
        for (Map.Entry<String, String> entry : savedProperties.entrySet()) {
            if (entry.getValue() == null) {
                System.clearProperty(entry.getKey());
            } else {
                System.setProperty(entry.getKey(), entry.getValue());
            }
        }
        savedProperties.clear();
        AppConfig.getConfigProvider().reset();
    }

    static Result run(String... argv) {
        return run(CliTestCommands::commandLine, (args, task) -> task.getAsInt(), argv);
    }

    static Result run(java.util.function.Supplier<CommandLine> cmdSupplier,
                      NopCodeCliMain.BootRunner bootRunner, String... argv) {
        try (Captured captured = new Captured()) {
            // Build the CommandLine after the capture is installed: picocli snapshots
            // System.out/err at construction time.
            int exitCode = NopCodeCliMain.run(argv, cmdSupplier.get(), bootRunner);
            return new Result(exitCode, captured.out(), captured.err());
        }
    }

    static final class Captured implements AutoCloseable {
        private final PrintStream oldOut = System.out;
        private final PrintStream oldErr = System.err;
        private final ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
        private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();

        Captured() {
            System.setOut(new PrintStream(outBytes, true, StandardCharsets.UTF_8));
            System.setErr(new PrintStream(errBytes, true, StandardCharsets.UTF_8));
        }

        String out() {
            return outBytes.toString(StandardCharsets.UTF_8);
        }

        String err() {
            return errBytes.toString(StandardCharsets.UTF_8);
        }

        void reset() {
            outBytes.reset();
            errBytes.reset();
        }

        @Override
        public void close() {
            System.setOut(oldOut);
            System.setErr(oldErr);
        }
    }

    record Result(int exitCode, String stdout, String stderr) {
    }
}
