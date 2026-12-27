/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.cli.commands;

import io.nop.api.core.exceptions.NopException;
import io.nop.dbtool.core.DataBaseMeta;
import io.nop.dbtool.core.discovery.jdbc.JdbcMetaDiscovery;
import io.nop.core.lang.json.JsonTool;
import io.nop.commons.util.StringHelper;
import io.nop.core.lang.xml.XNode;
import io.nop.core.lang.xml.parse.XNodeParser;
import io.nop.core.resource.impl.FileResource;
import io.nop.db.migration.api.ISchemaDiffProvider;
import io.nop.db.migration.api.SchemaDiffOptions;
import io.nop.db.migration.api.SchemaDiffResult;
import io.nop.db.migration.diff.DefaultSchemaDiffProvider;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.core.MigrationJson;
import io.nop.orm.model.OrmModel;
import io.nop.orm.model.OrmEntityModel;
import io.nop.xlang.xdsl.DslModelHelper;
import io.nop.xlang.xdsl.DslModelParser;
import picocli.CommandLine;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.concurrent.Callable;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SCHEMA_DIFF_INPUT_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SCHEMA_DIFF_UNSUPPORTED_CHANGE;

/**
 * {@code db-migration generate}: projects the difference between the baseline and the
 * target ORM models into a semantic migration file
 * {@code V<ts>__generate[.<description>].migration.xml} (plan 2681 D6, design 04 §8.2;
 * takeover mode added by plan 2686).
 *
 * <p>The baseline comes from exactly one source: {@code --from-orm} (a model file) or
 * {@code --from-db-url} (takeover: reverse-discovered from an existing H2 database via
 * nop-dbtool {@link JdbcMetaDiscovery}; H2 URLs without credentials only, VIEW entities
 * filtered out). Apart from that single discovery connection, the command never takes the
 * migration lock. The CLI only assembles and maps options (F8): the diff itself runs
 * through {@link ISchemaDiffProvider} and its nop-db-migration default implementation.
 * The generated file is validated by parsing it back through the strict
 * {@code migration.xdef} chain before the command reports success; {@code --dry-run}
 * prints the preview and writes nothing. Exit codes: {@code 0} generated (or previewed),
 * {@code 1} failure (unusable input, table rename rejection, unsupported change even in
 * report mode, artifact validation failure, unwritable output directory), {@code 2} usage
 * error. {@code 3} is not used: {@code generate} has no DIRTY semantics.</p>
 */
@CommandLine.Command(name = "generate", mixinStandardHelpOptions = true,
        description = "Generate a migration file from two ORM models (--from-orm/--to-orm) "
                + "or from an existing H2 database (--from-db-url); exit 0/1/2, 3 unused")
public class CliDbMigrationGenerateCommand extends AbstractDbMigrationCommand implements Callable<Integer> {

    /** The xdef schema of the generated artifact. */
    public static final String MIGRATION_XDEF = "/nop/schema/db-migration/migration.xdef";

    private static final DateTimeFormatter VERSION_FORMAT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    /** picocli spec: lets the typed mutual-exclusion check surface as a usage error (D5). */
    @CommandLine.Spec
    protected CommandLine.Model.CommandSpec spec;

    @CommandLine.Option(names = "--from-orm", paramLabel = "PATH",
            description = "The baseline ORM model file (mutually exclusive with --from-db-url)")
    protected String fromOrm;

    @CommandLine.Option(names = "--from-db-url", paramLabel = "JDBC_URL",
            description = "Takeover mode: reverse-discover the baseline from this JDBC URL "
                    + "(H2 URLs without credentials only; mutually exclusive with --from-orm)")
    protected String fromDbUrl;

    @CommandLine.Option(names = "--to-orm", required = true, paramLabel = "PATH",
            description = "The target ORM model file")
    protected String toOrm;

    @CommandLine.Option(names = "--out", paramLabel = "DIR",
            description = "Output directory (default: the current directory)")
    protected String outDir;

    @CommandLine.Option(names = "--dry-run", arity = "0..1", fallbackValue = "true",
            paramLabel = "true|false",
            description = "Print the preview (changes and target path) without writing any file")
    protected boolean dryRun;

    /**
     * The explicit policy for differences the migration model cannot express (D3/D6).
     * Kept as a case-insensitive token (not a picocli enum) so the documented spelling
     * {@code fail|report} works and an unknown value fails typed at run time, never as a
     * partially-initialized command.
     */
    @CommandLine.Option(names = "--on-unsupported", paramLabel = "fail|report",
            description = "Policy for differences the migration model cannot express "
                    + "(foreign key, sequence, standalone unique key): fail (default) or report")
    protected String onUnsupported;

    @CommandLine.Option(names = "--description", paramLabel = "DESC",
            description = "Short description embedded in the file name and the file header")
    protected String description;

    @CommandLine.Option(names = "--json", description = "Print the structured result as JSON")
    protected boolean json;

    /**
     * The assembled diff provider (F8): the injected instance, or the nop-db-migration
     * default implementation when the assembly provides none (tests / direct use).
     */
    public ISchemaDiffProvider diffProvider() {
        if (schemaDiffProvider == null) {
            schemaDiffProvider = new DefaultSchemaDiffProvider();
        }
        return schemaDiffProvider;
    }

    @Override
    public Integer call() {
        checkSourceOptions();
        return run(this::generate);
    }

    /**
     * D5: {@code --from-orm} and {@code --from-db-url} are mutually exclusive and one
     * of them is required. Both violations are typed usage errors (exit 2) surfaced by
     * picocli before any model work starts. The messages never echo the URL (WI20: no
     * connection detail on the CLI surface).
     */
    private void checkSourceOptions() {
        boolean hasOrm = fromOrm != null && !fromOrm.trim().isEmpty();
        boolean hasDb = fromDbUrl != null && !fromDbUrl.trim().isEmpty();
        if (hasOrm && hasDb) {
            throw new CommandLine.ParameterException(spec.commandLine(),
                    "--from-orm and --from-db-url are mutually exclusive: give exactly one "
                            + "old-model source");
        }
        if (!hasOrm && !hasDb) {
            throw new CommandLine.ParameterException(spec.commandLine(),
                    "exactly one of --from-orm or --from-db-url is required");
        }
    }

    int generate() {
        startJsonIfNeeded();

        OrmModel oldModel = fromDbUrl != null && !fromDbUrl.trim().isEmpty()
                ? discoverFromDb() : loadOrmModel(fromOrm, "--from-orm");
        OrmModel newModel = loadOrmModel(toOrm, "--to-orm");

        SchemaDiffOptions.UnsupportedPolicy policy = toUnsupportedPolicy();
        SchemaDiffOptions options = new SchemaDiffOptions(java.util.Collections.emptySet(), policy);
        SchemaDiffResult result = diffProvider().diff(oldModel, newModel, options);

        boolean unsupportedPresent = !result.getUnsupportedChanges().isEmpty();
        if (unsupportedPresent && policy == SchemaDiffOptions.UnsupportedPolicy.FAIL) {
            // defensive: the default provider already fails typed; never degrade quietly
            throw new NopException(ERR_DB_MIGRATION_SCHEMA_DIFF_UNSUPPORTED_CHANGE)
                    .param(io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_KIND, "unknown")
                    .param(ARG_DETAIL, "the diff provider returned unsupported changes under the "
                            + "fail policy instead of failing typed");
        }

        String version = LocalDateTime.now().format(VERSION_FORMAT);
        String fileName = buildFileName(version);
        Path target = resolveTarget(fileName);

        String xml = renderXml(result, version);
        if (!dryRun) {
            writeAndValidate(target, xml, result);
        }

        printResult(result, target, unsupportedPresent, version);
        // D6: the report half-product never silently passes as a full success
        return unsupportedPresent ? DbMigrationExitCodes.FAILURE : DbMigrationExitCodes.SUCCESS;
    }

    /**
     * The takeover source (plan 2686 D1/D2): reverse-discover the baseline from the given
     * H2 JDBC URL through the nop-dbtool {@link JdbcMetaDiscovery} (zero-change reuse).
     * The discovery switches are the D2 initial set
     * ({@code includeRelations(false) / includeIndexes(true) / includeUniqueKeys(false)});
     * the schema probe is pinned to {@code discover(null, "PUBLIC", null)} so the
     * INFORMATION_SCHEMA objects never leak in (Phase 1 measurement). Discovery collects
     * TABLE <em>and</em> VIEW entries, so the CLI filters the {@code tableView} entities
     * out here post-discovery (the dbtool side stays untouched, G4): an ORM model carries
     * no view list and a view change is not auto-decidable (plan 2681 known deviation).
     * An empty PUBLIC schema (no take-over-able table) fails typed.
     */
    private OrmModel discoverFromDb() {
        String url = fromDbUrl.trim();
        if (!url.startsWith("jdbc:h2:")) {
            throw new NopException(ERR_DB_MIGRATION_SCHEMA_DIFF_INPUT_INVALID)
                    .param(ARG_DETAIL, "--from-db-url supports only H2 URLs without credentials "
                            + "(jdbc:h2:...); real-database takeover runs the same option against "
                            + "the caller's own connection configuration");
        }
        try (Connection connection = DriverManager.getConnection(url)) {
            DataBaseMeta dbMeta = JdbcMetaDiscovery.forConnection(connection)
                    .includeRelations(false)
                    .includeIndexes(true)
                    .includeUniqueKeys(false)
                    .discover(null, "PUBLIC", null);
            OrmModel model = dbMeta.getOrmModel();
            List<OrmEntityModel> tables = new ArrayList<>();
            for (OrmEntityModel entity : model.getEntities()) {
                if (!entity.isTableView()) {
                    tables.add(entity);
                }
            }
            if (tables.isEmpty()) {
                throw new NopException(ERR_DB_MIGRATION_SCHEMA_DIFF_INPUT_INVALID)
                        .param(ARG_DETAIL, "the discovered database has no tables in the PUBLIC "
                                + "schema: there is no baseline to take over");
            }
            model.setEntities(tables);
            return model;
        } catch (SQLException e) {
            throw new NopException(ERR_DB_MIGRATION_SCHEMA_DIFF_INPUT_INVALID)
                    .param(ARG_DETAIL, "the takeover source could not be opened or read ("
                            + e.getMessage() + ")");
        }
    }

    private void startJsonIfNeeded() {
        if (json) {
            startJson("generate", dryRun ? "dry-run" : "generate");
        }
    }

    private SchemaDiffOptions.UnsupportedPolicy toUnsupportedPolicy() {
        if (onUnsupported == null || onUnsupported.trim().isEmpty()
                || onUnsupported.trim().equalsIgnoreCase("fail")) {
            return SchemaDiffOptions.UnsupportedPolicy.FAIL;
        }
        if (onUnsupported.trim().equalsIgnoreCase("report")) {
            return SchemaDiffOptions.UnsupportedPolicy.REPORT;
        }
        throw new NopException(ERR_DB_MIGRATION_SCHEMA_DIFF_INPUT_INVALID)
                .param(ARG_DETAIL, "--on-unsupported must be fail or report, not: " + onUnsupported);
    }

    private OrmModel loadOrmModel(String path, String optionName) {
        if (StringHelper.isEmpty(path)) {
            throw new NopException(ERR_DB_MIGRATION_SCHEMA_DIFF_INPUT_INVALID)
                    .param(ARG_DETAIL, optionName + " must name an ORM model file");
        }
        File file = new File(path);
        if (!file.isFile()) {
            throw new NopException(ERR_DB_MIGRATION_SCHEMA_DIFF_INPUT_INVALID)
                    .param(ARG_DETAIL, optionName + " does not name an existing file: " + path);
        }
        try {
            return (OrmModel) DslModelHelper.loadDslModel(new FileResource(file));
        } catch (Exception e) {
            throw new NopException(ERR_DB_MIGRATION_SCHEMA_DIFF_INPUT_INVALID)
                    .param(ARG_DETAIL, optionName + " could not be loaded as an ORM model: "
                            + path + " (" + e.getMessage() + ")");
        }
    }

    private String buildFileName(String version) {
        String desc = description == null ? "" : description.trim();
        StringBuilder name = new StringBuilder("V").append(version).append("__generate");
        if (!desc.isEmpty()) {
            name.append('.').append(desc.replaceAll("[^A-Za-z0-9._-]", "-"));
        }
        name.append(".migration.xml");
        return name.toString();
    }

    private Path resolveTarget(String fileName) {
        Path dir = outDir == null || outDir.trim().isEmpty()
                ? new File(".").toPath() : new File(outDir.trim()).toPath();
        if (!Files.isDirectory(dir)) {
            if (dryRun) {
                // the preview names the path that would be created; no directory is created
                return dir.resolve(fileName);
            }
            try {
                Files.createDirectories(dir);
            } catch (Exception e) {
                throw new NopException(ERR_DB_MIGRATION_SCHEMA_DIFF_INPUT_INVALID)
                        .param(ARG_DETAIL, "the output directory could not be created: "
                                + dir + " (" + e.getMessage() + ")");
            }
        }
        if (!dryRun && !Files.isWritable(dir)) {
            throw new NopException(ERR_DB_MIGRATION_SCHEMA_DIFF_INPUT_INVALID)
                    .param(ARG_DETAIL, "the output directory is not writable: " + dir);
        }
        return dir.resolve(fileName);
    }

    /**
     * Renders the semantic changes into the migration XML document. The header carries the
     * {@code author=generate} marker and a diff summary comment; no
     * {@code sql}/{@code customChange} escape hatch can appear here because the SPI only
     * produces semantic {@code DbChangeModel} entries.
     */
    String renderXml(SchemaDiffResult result, String version) {
        DbMigrationModel model = new DbMigrationModel();
        model.setVersion(version);
        model.setAuthor("generate");
        model.setDescription(buildHeaderDescription(result));
        model.setChangeset(new ArrayList<>(result.getChanges()));
        XNode node = DslModelHelper.dslModelToXNode(MIGRATION_XDEF, model);
        return node.xml();
    }

    private String buildHeaderDescription(SchemaDiffResult result) {
        StringBuilder text = new StringBuilder(
                "generated from ORM model diff (--from-orm/--to-orm); human review required");
        if (!result.getDiagnostics().isEmpty()) {
            text.append("; diagnostics: ").append(String.join(" | ", result.getDiagnostics()));
        }
        return text.toString();
    }

    /**
     * Writes the artifact and validates it by parsing it back through the strict
     * {@code migration.xdef} chain (the same parse path the engine uses, D6). A validation
     * failure is a typed exit-1 error; no partial artifact survives as a success.
     */
    private void writeAndValidate(Path target, String xml, SchemaDiffResult result) {
        try {
            Files.write(target, xml.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new NopException(ERR_DB_MIGRATION_SCHEMA_DIFF_INPUT_INVALID)
                    .param(ARG_DETAIL, "the migration file could not be written: "
                            + target + " (" + e.getMessage() + ")");
        }
        try {
            XNode node = XNodeParser.instance().parseFromResource(new FileResource(target.toFile()));
            Object parsed = new DslModelParser(MIGRATION_XDEF).parseFromNode(node);
            if (!(parsed instanceof DbMigrationModel)) {
                throw new NopException(ERR_DB_MIGRATION_SCHEMA_DIFF_INPUT_INVALID)
                        .param(ARG_DETAIL, "the generated file did not parse into a migration model: " + target);
            }
            DbMigrationModel parsedModel = (DbMigrationModel) parsed;
            if (parsedModel.getChangeset().size() != result.getChanges().size()) {
                throw new NopException(ERR_DB_MIGRATION_SCHEMA_DIFF_INPUT_INVALID)
                        .param(ARG_DETAIL, "the generated file lost changes during the strict parse: "
                                + target);
            }
        } catch (NopException e) {
            throw e;
        } catch (Exception e) {
            throw new NopException(ERR_DB_MIGRATION_SCHEMA_DIFF_INPUT_INVALID)
                    .param(ARG_DETAIL, "the generated file failed the strict migration.xdef parse: "
                            + target + " (" + e.getMessage() + ")");
        }
    }

    private void printResult(SchemaDiffResult result, Path target, boolean unsupportedPresent,
                             String version) {
        List<String> changeKinds = new ArrayList<>();
        for (DbChangeModel change : result.getChanges()) {
            changeKinds.add(change.getType() == null ? change.getClass().getSimpleName() : change.getType());
        }
        if (jsonOutput) {
            out.println(JsonTool.stringify(resultDoc(result, target, unsupportedPresent, version, changeKinds)));
            return;
        }
        out.println("[db-migration] generate "
                + (dryRun ? "(dry-run, no file written)" : "-> " + target));
        out.println("[db-migration]   version=" + version + " changes=" + changeKinds.size()
                + (changeKinds.isEmpty() ? "" : " kinds=" + String.join(",", changeKinds)));
        for (String diagnostic : result.getDiagnostics()) {
            out.println("[db-migration]   [DIAG] " + diagnostic);
        }
        for (SchemaDiffResult.UnsupportedChange unsupported : result.getUnsupportedChanges()) {
            out.println("[db-migration]   [UNSUPPORTED] " + unsupported.getChangeKind()
                    + " old=" + unsupported.getOldName() + " new=" + unsupported.getNewName()
                    + " : " + unsupported.getMessage());
        }
        if (unsupportedPresent) {
            err.println("[db-migration] generate: the diff contains differences the migration model "
                    + "cannot express; the file covers only the in-scope changes (exit code 1, "
                    + "the half-product is never silent)");
        }
    }

    private Map<String, Object> resultDoc(SchemaDiffResult result, Path target,
                                          boolean unsupportedPresent, String version,
                                          List<String> changeKinds) {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("schemaVersion", MigrationJson.SCHEMA_VERSION);
        doc.put("querySpace", null);
        doc.put("command", jsonCommand);
        doc.put("mode", jsonMode);
        doc.put("success", !unsupportedPresent);
        doc.put("dryRun", dryRun);
        doc.put("version", version);
        doc.put("outputPath", dryRun ? null : target.toString());
        doc.put("changeCount", changeKinds.size());
        doc.put("changeKinds", changeKinds);
        doc.put("diagnostics", new ArrayList<>(result.getDiagnostics()));
        List<Map<String, Object>> unsupported = new ArrayList<>();
        for (SchemaDiffResult.UnsupportedChange change : result.getUnsupportedChanges()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("changeKind", change.getChangeKind());
            entry.put("oldName", change.getOldName());
            entry.put("newName", change.getNewName());
            entry.put("message", change.getMessage());
            unsupported.add(entry);
        }
        doc.put("unsupportedChanges", unsupported);
        doc.put("exitCode", unsupportedPresent ? DbMigrationExitCodes.FAILURE : DbMigrationExitCodes.SUCCESS);
        return doc;
    }
}
