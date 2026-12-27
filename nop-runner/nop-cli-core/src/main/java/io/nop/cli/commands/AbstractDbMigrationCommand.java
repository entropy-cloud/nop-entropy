/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.cli.commands;

import io.nop.api.core.config.AppConfig;
import io.nop.api.core.exceptions.NopException;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.api.ISchemaDiffProvider;
import io.nop.db.migration.api.ISchemaMetaProvider;
import io.nop.core.lang.json.JsonTool;
import io.nop.db.migration.api.IMigrationEngine;
import io.nop.db.migration.core.MigrationJson;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.core.MigrationContextFactory;
import io.nop.db.migration.core.MigrationEntryConfig;
import io.nop.db.migration.core.MigrationRecord;
import io.nop.db.migration.core.MigrationResult;
import io.nop.db.migration.core.MigrationLockConfig;
import io.nop.orm.IOrmTemplate;
import picocli.CommandLine;

import java.io.PrintStream;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

import static io.nop.db.migration.DbMigrationErrors.ARG_CONFIG_KEY;
import static io.nop.db.migration.DbMigrationErrors.ARG_CONFIG_VALUE;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ENTRY_CONFIG_INVALID;

/**
 * Common wiring of the {@code db-migration} subcommands.
 *
 * <p>Dependencies are set by the surrounding assembly (the picocli {@code IFactory} in
 * production, the test factory in tests): a command never creates an engine, a context
 * factory or a JDBC seam itself, and never reads the global bean-container singleton.
 * {@link #migrationEngineSupplier} is the lazy seam that lets the caller resolve the
 * engine only after {@code --lock-provider} has been written to the global configuration
 * (D14).</p>
 */
public abstract class AbstractDbMigrationCommand {

    @CommandLine.Mixin
    protected DbMigrationOptions options = new DbMigrationOptions();

    protected MigrationContextFactory contextFactory;
    protected ISchemaDiffProvider schemaDiffProvider;
    protected ISchemaMetaProvider schemaMetaProvider;
    protected IJdbcTemplate jdbcTemplate;
    protected IOrmTemplate ormTemplate;
    protected IMigrationEngine migrationEngine;
    protected Supplier<IMigrationEngine> migrationEngineSupplier;

    /**
     * Applies one option value to the global configuration. NopIoC's singleton
     * {@code @InjectValue} references observe such an assignment, so an already frozen
     * lock carrier is detected instead of silently ignored.
     */
    protected BiConsumer<String, Object> configAssigner =
            (key, value) -> AppConfig.getConfigProvider().assignConfigValue(key, value);

    protected PrintStream out = System.out;
    protected PrintStream err = System.err;

    /**
     * The {@code --json} mode of the WI14 commands (plan D6/D11): when set, every
     * querySpace prints exactly one JSON document line and a failure prints the failure
     * document of M6 instead of leaving stdout without a document. The text commands
     * never set it, so their output is unchanged.
     */
    protected boolean jsonOutput;
    protected String jsonCommand;
    protected String jsonMode;
    protected java.time.ZoneId jsonZone;

    public void setContextFactory(MigrationContextFactory contextFactory) {
        this.contextFactory = contextFactory;
    }

    public MigrationContextFactory getContextFactory() {
        return contextFactory;
    }

    public void setJdbcTemplate(IJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public IJdbcTemplate getJdbcTemplate() {
        return jdbcTemplate;
    }

    public void setOrmTemplate(IOrmTemplate ormTemplate) {
        this.ormTemplate = ormTemplate;
    }

    public IOrmTemplate getOrmTemplate() {
        return ormTemplate;
    }

    public void setMigrationEngine(IMigrationEngine migrationEngine) {
        this.migrationEngine = migrationEngine;
    }

    public IMigrationEngine getMigrationEngine() {
        return migrationEngine;
    }

    /**
     * The assembled schema diff provider (plan 2681 F8). Only the {@code generate}
     * command consumes it; the field lives here so the surrounding assembly (the
     * picocli {@code IFactory}) can inject it uniformly.
     */
    public void setSchemaDiffProvider(ISchemaDiffProvider schemaDiffProvider) {
        this.schemaDiffProvider = schemaDiffProvider;
    }

    public ISchemaDiffProvider getSchemaDiffProvider() {
        return schemaDiffProvider;
    }

    /**
     * The assembled schema meta provider (plan 2681 D4/D5). No command consumes it in
     * the first version (diagnostics/rollback/repair consumption arrives with its real
     * production need); the injection seam exists so the assembly path is proven and
     * the default stays "not injected" (three-value semantics keep that explicit).
     */
    public void setSchemaMetaProvider(ISchemaMetaProvider schemaMetaProvider) {
        this.schemaMetaProvider = schemaMetaProvider;
    }

    public ISchemaMetaProvider getSchemaMetaProvider() {
        return schemaMetaProvider;
    }

    public void setMigrationEngineSupplier(Supplier<IMigrationEngine> migrationEngineSupplier) {
        this.migrationEngineSupplier = migrationEngineSupplier;
    }

    public void setConfigAssigner(BiConsumer<String, Object> configAssigner) {
        this.configAssigner = configAssigner;
    }

    public void setOut(PrintStream out) {
        this.out = out;
    }

    public void setErr(PrintStream err) {
        this.err = err;
    }

    protected MigrationEntryConfig entryConfig() {
        return contextFactory.getEntryConfig();
    }

    /**
     * Applies the entry options and checks the path switch. The command never enables the
     * migration path implicitly (D4): without {@code nop.db.migration.enabled=true} it
     * prints the required key and does nothing.
     */
    protected boolean prepare() {
        if (contextFactory == null) {
            throw new NopException(ERR_DB_MIGRATION_ENTRY_CONFIG_INVALID)
                    .param(ARG_CONFIG_KEY, "migrationContextFactory")
                    .param(ARG_CONFIG_VALUE, "null")
                    .param(ARG_DETAIL, "no context factory is available; the command must be assembled with one");
        }
        options.applyTo(entryConfig());
        if (!entryConfig().isEnabled()) {
            err.println("[db-migration] the migration path is disabled: set "
                    + MigrationEntryConfig.CONFIG_ENABLED + "=true to use the db-migration commands "
                    + "(the command never enables it implicitly)");
            return false;
        }
        return true;
    }

    /**
     * Builds the context of one querySpace through the shared Phase 2 factory and applies
     * the context-only options.
     */
    protected MigrationContext newContext(String querySpace) {
        MigrationContext context = contextFactory.create(querySpace, jdbcTemplate, ormTemplate);
        options.applyTo(context);
        return context;
    }

    /**
     * The engine of this command. The {@code --lock-provider} option is written to the
     * global configuration before the engine is first resolved; the carrier itself is
     * never passed through the context (D14).
     */
    protected IMigrationEngine engine() {
        String lockProvider = options.getLockProvider();
        if (lockProvider != null && !lockProvider.trim().isEmpty()) {
            configAssigner.accept(MigrationLockConfig.CONFIG_LOCK_PROVIDER, lockProvider);
        }
        IMigrationEngine engine = migrationEngineSupplier == null
                ? migrationEngine : migrationEngineSupplier.get();
        if (engine == null) {
            throw new NopException(ERR_DB_MIGRATION_ENTRY_CONFIG_INVALID)
                    .param(ARG_CONFIG_KEY, "migrationEngine")
                    .param(ARG_CONFIG_VALUE, "null")
                    .param(ARG_DETAIL, "no migration engine is available; the command must be assembled with one");
        }
        return engine;
    }

    /**
     * Runs the command body and maps a failure to the deterministic exit code table.
     */
    protected int run(IntSupplier action) {
        try {
            return action.getAsInt();
        } catch (NopException e) {
            printError(null, e);
            return DbMigrationExitCodes.exitCodeFor(e);
        } catch (RuntimeException e) {
            printError(null, e);
            return DbMigrationExitCodes.FAILURE;
        }
    }

    /**
     * Runs one action per querySpace in the engine order. {@code fail-fast} decides
     * whether a failure stops the remaining querySpaces; the collected exit code keeps the
     * most severe outcome (D9).
     */
    protected int runForQuerySpaces(Function<String, Integer> action) {
        int exitCode = DbMigrationExitCodes.SUCCESS;
        List<String> querySpaces = contextFactory.querySpaces();
        boolean failFast = entryConfig().isFailFast();
        for (String querySpace : querySpaces) {
            try {
                exitCode = DbMigrationExitCodes.merge(exitCode, action.apply(querySpace));
            } catch (NopException e) {
                printError(querySpace, e);
                int thrown = DbMigrationExitCodes.exitCodeFor(e);
                printJsonFailure(querySpace, thrown, e);
                exitCode = DbMigrationExitCodes.merge(exitCode, thrown);
            } catch (RuntimeException e) {
                printError(querySpace, e);
                printJsonFailure(querySpace, DbMigrationExitCodes.FAILURE,
                        e.getClass().getSimpleName(), e);
                exitCode = DbMigrationExitCodes.merge(exitCode, DbMigrationExitCodes.FAILURE);
            }
            if (exitCode != DbMigrationExitCodes.SUCCESS && failFast) {
                break;
            }
        }
        return exitCode;
    }

    /**
     * The failure document of a thrown failure (M6): the same shape as a result-type
     * failure, on stdout, one line for this querySpace. The human-readable error line
     * stays on stderr. A text command ({@code jsonOutput == false}) prints nothing here.
     */
    protected void printJsonFailure(String querySpace, int exitCode, String errorCode,
                                    String errorMessage) {
        if (!jsonOutput) {
            return;
        }
        out.println(JsonTool.stringify(failureDoc(querySpace, exitCode, errorCode, errorMessage)));
    }

    /**
     * The failure document of a result-type failure (M6): {@code success=false} with a
     * non-empty {@code errorCode} and this querySpace's exit code, the same shape as the
     * thrown-failure document. The process exit code is still merged by the caller.
     */
    /**
     * The thrown-failure document carrying the exception object itself, so the full
     * detail is preserved (the message is derived inside, not at the catch site).
     */
    protected void printJsonFailure(String querySpace, int exitCode, NopException e) {
        String errorCode = DbMigrationExitCodes.errorCodeOf(e) == null
                ? e.getClass().getSimpleName() : DbMigrationExitCodes.errorCodeOf(e);
        printJsonFailure(querySpace, exitCode, errorCode, e.getMessage());
    }

    /** The thrown-failure document for a non-typed runtime exception. */
    protected void printJsonFailure(String querySpace, int exitCode, String errorCode,
                                    RuntimeException e) {
        printJsonFailure(querySpace, exitCode, errorCode, e.getMessage());
    }

    protected void printJsonFailure(String querySpace, MigrationResult result) {
        String errorCode = result.getErrorCode();
        printJsonFailure(querySpace, DbMigrationExitCodes.FAILURE,
                errorCode == null || errorCode.isEmpty() ? "DB_MIGRATION_EXECUTION_FAILED" : errorCode,
                result.getErrorMessage());
    }

    /** The fixed failure document of M6 (LinkedHashMap key order). */
    private java.util.Map<String, Object> failureDoc(String querySpace, int exitCode,
                                                     String errorCode, String errorMessage) {
        java.util.Map<String, Object> doc = new java.util.LinkedHashMap<>();
        doc.put("schemaVersion", MigrationJson.SCHEMA_VERSION);
        doc.put("querySpace", querySpace);
        doc.put("command", jsonCommand);
        doc.put("mode", jsonMode);
        doc.put("success", false);
        doc.put("errorCode", errorCode == null || errorCode.isEmpty()
                ? "DB_MIGRATION_EXECUTION_FAILED" : errorCode);
        doc.put("errorMessage", errorMessage);
        doc.put("exitCode", exitCode);
        return doc;
    }

    /** Declares the {@code --json} mode of this invocation (plan D6/D11). */
    protected void startJson(String command, String mode) {
        this.jsonOutput = true;
        this.jsonCommand = command;
        this.jsonMode = mode;
        this.jsonZone = java.time.ZoneId.systemDefault();
    }

    protected void printResult(String querySpace, MigrationResult result, int exitCode) {
        out.println("[db-migration] querySpace=" + querySpace);
        if (result == null) {
            out.println("[db-migration] no result returned");
            return;
        }
        for (MigrationRecord record : result.getRecords()) {
            out.println("[db-migration]   version=" + record.getVersion()
                    + " state=" + record.getState()
                    + (record.isFake() ? " fake=true" : "")
                    + " success=" + record.isSuccess()
                    + " time=" + record.getExecutionTime() + "ms"
                    + (record.getErrorCode() == null ? "" : " error=" + record.getErrorCode()));
        }
        if (result.getOutOfOrderPolicy() != null) {
            // D7: the same summary for the three policies; skipped and executed versions
            // are structured fields of the result, not log text
            out.println("[db-migration] out-of-order policy="
                    + result.getOutOfOrderPolicy().getToken()
                    + " versions=" + result.getOutOfOrderVersions()
                    + " skipped=" + result.getOutOfOrderSkippedVersions()
                    + " executed=" + result.getOutOfOrderExecutedVersions());
        }
        out.println("[db-migration] executed=" + result.getExecutedCount()
                + " success=" + result.isSuccess()
                + (result.getErrorMessage() == null ? "" : " error=" + result.getErrorMessage()));
    }

    protected void printError(String querySpace, Throwable error) {
        String errorCode = DbMigrationExitCodes.errorCodeOf(error);
        StringBuilder message = new StringBuilder("[db-migration]");
        if (querySpace != null) {
            message.append(" querySpace=").append(querySpace);
        }
        message.append(" error=")
                .append(errorCode == null ? error.getClass().getSimpleName() : errorCode);
        if (error.getMessage() != null) {
            message.append(": ").append(error.getMessage());
        }
        err.println(message);
    }
}
