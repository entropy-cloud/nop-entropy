package io.nop.code.cli;

import io.nop.api.core.exceptions.ErrorCode;
import io.nop.api.core.exceptions.NopException;
import picocli.CommandLine.ParseResult;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;

import static io.nop.code.cli.NopCodeCliErrors.ERR_CLI_ARTIFACT_ROOT_NOT_WRITABLE;
import static io.nop.code.cli.NopCodeCliErrors.ERR_CLI_DATA_DIR_NOT_WRITABLE;
import static io.nop.code.cli.NopCodeCliErrors.ERR_CLI_DB_URL_CONTAINS_SECRET;
import static io.nop.code.cli.NopCodeCliErrors.ERR_CLI_INVALID_DB_SPEC;
import static io.nop.code.cli.NopCodeCliErrors.ERR_CLI_INVALID_PATH;

/**
 * The three global options that must be resolved before the container starts, plus the
 * stdout/stderr diagnostic switch. See {@code nop-code-cli-design.md} §3.2.
 */
final class BootstrapOptions {
    static final String OPT_DB = "--db";
    static final String OPT_DATA_DIR = "--data-dir";
    static final String OPT_ARTIFACT_ROOT = "--artifact-root";
    static final String OPT_STACKTRACE = "--stacktrace";

    static final String SYS_DATASOURCE_URL = "nop.datasource.jdbc-url";
    static final String SYS_DATASOURCE_DRIVER = "nop.datasource.driver-class-name";
    static final String SYS_DATA_DIR = "nop.code.cli.data-dir";
    static final String SYS_ARTIFACT_ROOT = "nop.code.export.artifact-root";

    static final String H2_DRIVER = "org.h2.Driver";
    static final String MYSQL_DRIVER = "com.mysql.cj.jdbc.Driver";
    static final String MEM_DB_URL = "jdbc:h2:mem:nop-code-cli;DB_CLOSE_DELAY=-1";

    private static final String JDBC_PREFIX = "jdbc:";
    private static final String JDBC_H2_PREFIX = "jdbc:h2:";
    private static final String JDBC_MYSQL_PREFIX = "jdbc:mysql:";
    private static final Set<String> SECRET_PARAM_NAMES =
            Set.of("user", "username", "password", "passwd", "pwd");

    private final String dbArg;
    private final String dataDirArg;
    private final String artifactRootArg;
    private final boolean stacktrace;

    private Path dataDir;
    private Path artifactRoot;
    private String jdbcUrl;
    private String driverClassName;

    BootstrapOptions(String dbArg, String dataDirArg, String artifactRootArg, boolean stacktrace) {
        this.dbArg = dbArg;
        this.dataDirArg = dataDirArg;
        this.artifactRootArg = artifactRootArg;
        this.stacktrace = stacktrace;
    }

    static BootstrapOptions read(ParseResult parse) {
        return new BootstrapOptions(parse.matchedOptionValue(OPT_DB, null),
                parse.matchedOptionValue(OPT_DATA_DIR, null),
                parse.matchedOptionValue(OPT_ARTIFACT_ROOT, null),
                parse.hasMatchedOption(OPT_STACKTRACE));
    }

    boolean isStacktrace() {
        return stacktrace;
    }

    Path getDataDir() {
        return dataDir;
    }

    Path getArtifactRoot() {
        return artifactRoot;
    }

    String getJdbcUrl() {
        return jdbcUrl;
    }

    String getDriverClassName() {
        return driverClassName;
    }

    /**
     * argv input validation: path normalization plus {@code --db} syntax and credential rejection.
     * Environment side effects are left to {@link #apply()}.
     */
    void validate() {
        dataDir = toAbsolutePath(dataDirArg != null ? dataDirArg : defaultDataDir());
        artifactRoot = toAbsolutePath(
                artifactRootArg != null ? artifactRootArg : dataDir.resolve("artifacts").toString());
        resolveDataSource();
    }

    /**
     * Environment side: create/check the directories, then publish the resolved values as system
     * properties before {@code CoreInitialization.initialize()} reads the config chain.
     */
    void apply() {
        ensureWritableDir(dataDir, ERR_CLI_DATA_DIR_NOT_WRITABLE);
        ensureWritableDir(artifactRoot, ERR_CLI_ARTIFACT_ROOT_NOT_WRITABLE);

        System.setProperty(SYS_DATASOURCE_URL, jdbcUrl);
        System.setProperty(SYS_DATASOURCE_DRIVER, driverClassName);
        System.setProperty(SYS_DATA_DIR, dataDir.toString());
        System.setProperty(SYS_ARTIFACT_ROOT, artifactRoot.toString());
    }

    private void resolveDataSource() {
        if (dbArg == null) {
            jdbcUrl = h2FileUrl(dataDir.resolve("db"));
            driverClassName = H2_DRIVER;
            return;
        }

        if ("mem".equals(dbArg)) {
            jdbcUrl = MEM_DB_URL;
            driverClassName = H2_DRIVER;
            return;
        }

        if (dbArg.startsWith(JDBC_PREFIX)) {
            if (dbArg.startsWith(JDBC_H2_PREFIX)) {
                checkNoSecret(dbArg, true);
                jdbcUrl = dbArg;
                driverClassName = H2_DRIVER;
            } else if (dbArg.startsWith(JDBC_MYSQL_PREFIX)) {
                checkNoSecret(dbArg, true);
                jdbcUrl = dbArg;
                driverClassName = MYSQL_DRIVER;
            } else {
                throw new NopException(ERR_CLI_INVALID_DB_SPEC);
            }
            return;
        }

        // Any other value is an H2 file path. H2 also accepts ;KEY=VALUE after the path, so the
        // credential scan covers the path form too; '@' stays a legal file-name character here.
        checkNoSecret(dbArg, false);
        jdbcUrl = h2FileUrl(toAbsolutePath(dbArg));
        driverClassName = H2_DRIVER;
    }

    private static void checkNoSecret(String value, boolean jdbcUrl) {
        if (jdbcUrl) {
            int idx = value.indexOf("//");
            if (idx >= 0) {
                int start = idx + 2;
                int end = value.length();
                for (int i = start; i < value.length(); i++) {
                    char c = value.charAt(i);
                    if (c == '/' || c == '?' || c == ';' || c == '&') {
                        end = i;
                        break;
                    }
                }
                if (value.substring(start, end).indexOf('@') >= 0) {
                    throw new NopException(ERR_CLI_DB_URL_CONTAINS_SECRET);
                }
            }
        }

        for (String part : value.split("[;?&]")) {
            int eq = part.indexOf('=');
            if (eq < 0) {
                continue;
            }
            String key = part.substring(0, eq).trim().toLowerCase(Locale.ROOT);
            if (SECRET_PARAM_NAMES.contains(key)) {
                throw new NopException(ERR_CLI_DB_URL_CONTAINS_SECRET);
            }
        }
    }

    private static String h2FileUrl(Path path) {
        return h2FileUrl(path, h2MajorVersion());
    }

    /**
     * AUTO_COMPACT recovers MVStore pages left by failed/retried indexing batches;
     * without it a large live index can grow unbounded on disk. The setting is an
     * H2 1.x connection property: H2 2.x rejects it at connect time with
     * "Unsupported connection setting AUTO_COMPACT" (observed on 2.4.240), so it is
     * appended only when the on-classpath driver reports major version 1. A driver
     * that cannot report a version gets no setting; an H2 1.x user can still pass an
     * explicit --db URL.
     */
    static String h2FileUrl(Path path, int h2MajorVersion) {
        StringBuilder url = new StringBuilder("jdbc:h2:file:").append(path.toString().replace('\\', '/'));
        if (h2MajorVersion == 1) {
            url.append(";AUTO_COMPACT=20000");
        }
        return url.toString();
    }

    private static int h2MajorVersion() {
        try {
            Object version = Class.forName("org.h2.engine.Constants").getField("VERSION_MAJOR").get(null);
            return (version instanceof Number) ? ((Number) version).intValue() : 0;
        } catch (ReflectiveOperationException | LinkageError e) {
            return 0;
        }
    }

    private static Path toAbsolutePath(String raw) {
        try {
            return Path.of(raw).toAbsolutePath().normalize();
        } catch (InvalidPathException e) {
            // 非法路径字符（Windows <>:"|?* 等）：转单行诊断，维持「usage 错误 = 退出码 2」契约
            throw new NopException(NopCodeCliErrors.ERR_CLI_INVALID_PATH, e).param("path", raw);
        }
    }

    private static String defaultDataDir() {
        return Path.of(System.getProperty("user.home", "."), ".nop-code").toString();
    }

    private static void ensureWritableDir(Path dir, ErrorCode errorCode) {
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            throw new NopException(errorCode, e).param("path", dir);
        }
        if (!Files.isDirectory(dir) || !Files.isWritable(dir)) {
            throw new NopException(errorCode).param("path", dir);
        }
    }
}
