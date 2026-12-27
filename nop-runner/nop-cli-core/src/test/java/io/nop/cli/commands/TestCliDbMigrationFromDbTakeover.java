/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.cli.commands;

import com.zaxxer.hikari.HikariDataSource;
import io.nop.api.core.exceptions.NopException;
import io.nop.commons.type.StdSqlType;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.lang.sql.SQL;
import io.nop.core.lang.xml.XNode;
import io.nop.core.lang.xml.parse.XNodeParser;
import io.nop.core.resource.impl.FileResource;
import io.nop.dao.dialect.DialectManager;
import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dao.jdbc.impl.JdbcFactory;
import io.nop.dao.txn.ITransactionTemplate;
import io.nop.db.migration.api.ISchemaMetaProvider;
import io.nop.db.migration.api.MetaAvailability;
import io.nop.db.migration.api.MetaValue;
import io.nop.db.migration.api.SchemaColumnMeta;
import io.nop.db.migration.api.SchemaDiffAspects;
import io.nop.db.migration.api.SchemaDiffOptions;
import io.nop.db.migration.api.SchemaDiffResult;
import io.nop.db.migration.api.SchemaIndexMeta;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.core.MigrationEngine;
import io.nop.db.migration.core.MigrationResult;
import io.nop.db.migration.diff.DefaultSchemaDiffProvider;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.cli.dbmigration.H2InformationSchemaMetaProvider;
import io.nop.orm.model.OrmColumnModel;
import io.nop.orm.model.OrmEntityModel;
import io.nop.orm.model.OrmIndexColumnModel;
import io.nop.orm.model.OrmIndexModel;
import io.nop.orm.model.OrmModel;
import io.nop.xlang.xdsl.DslModelParser;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 2686 Phase 2: the {@code --from-db-url} takeover surface. The full takeover
 * round trip runs on a real H2: seed DDL (unquoted upper-case identifiers, NUMERIC
 * types, no {@code ID} column — the Phase 1 naming discipline) → {@code generate
 * --from-db-url} reverse-discovered baseline → an evolved target model (new column +
 * new table) → the generated artifact strictly parsed back through
 * {@code migration.xdef} → {@link MigrationEngine} applies it → an independent
 * {@code information_schema} projection (never a replay of the discovery) → the SAME
 * differ, aspect-filtered to the WI19 recoverable aspects
 * {@code tables / columns / nullability / indexes}, re-diffs projection vs target model
 * → ZERO differences inside the comparison scope.
 *
 * <p>The negatives pin the typed surface: the mutual exclusion of {@code --from-orm}
 * and {@code --from-db-url} (D5, usage exit 2), the empty-database typed rejection,
 * the VIEW exclusion (a view-only database is an empty baseline), the H2-only URL
 * discipline, and the WI20 sentinel — the connection URL never leaks into the command
 * output or the JSON result document.</p>
 */
class TestCliDbMigrationFromDbTakeover {

    /** The recoverable aspect list of WI19 D7 (uniqueKeys/defaults excluded). */
    static final Set<String> DRIFT_ASPECTS = new LinkedHashSet<>(Arrays.asList(
            SchemaDiffAspects.TABLES, SchemaDiffAspects.COLUMNS,
            SchemaDiffAspects.NULLABILITY, SchemaDiffAspects.INDEXES));

    private static final String ORM_HEAD =
            "<?xml version=\"1.0\" encoding=\"UTF-8\" ?>\n"
                    + "<orm x:schema=\"/nop/schema/orm/orm.xdef\" xmlns:x=\"/nop/schema/xdsl.xdef\">\n"
                    + "  <entities>\n";
    private static final String ORM_TAIL = "  </entities>\n</orm>";

    /**
     * The evolved target model: the discovered baseline (T_BASE) gains an EMAIL column;
     * T_NEW is created. Index and type spellings follow the Phase 1 discipline:
     * unquoted upper-case DDL, DECIMAL (the discovered std type of an H2 NUMERIC
     * column, also the H2 write-side allowed type), no ID column.
     */
    private static final String TARGET_ORM = ORM_HEAD
            + "    <entity name=\"takeover.T_BASE\" tableName=\"T_BASE\">\n"
            + "      <columns>\n"
            + "        <column name=\"code\" code=\"CODE\" propId=\"1\" stdSqlType=\"VARCHAR\""
            + " precision=\"36\" mandatory=\"true\" primary=\"true\"/>\n"
            + "        <column name=\"name\" code=\"NAME\" propId=\"2\" stdSqlType=\"VARCHAR\""
            + " precision=\"100\"/>\n"
            + "        <column name=\"amount\" code=\"AMOUNT\" propId=\"3\" stdSqlType=\"DECIMAL\""
            + " precision=\"18\" scale=\"2\"/>\n"
            + "        <column name=\"email\" code=\"EMAIL\" propId=\"4\" stdSqlType=\"VARCHAR\""
            + " precision=\"200\"/>\n"
            + "      </columns>\n"
            + "      <indexes>\n"
            + "        <index name=\"IDX_T_BASE_NAME\"><column name=\"name\"/></index>\n"
            + "      </indexes>\n"
            + "    </entity>\n"
            + "    <entity name=\"takeover.T_NEW\" tableName=\"T_NEW\">\n"
            + "      <columns>\n"
            + "        <column name=\"code\" code=\"CODE\" propId=\"1\" stdSqlType=\"VARCHAR\""
            + " precision=\"36\" mandatory=\"true\" primary=\"true\"/>\n"
            + "        <column name=\"title\" code=\"TITLE\" propId=\"2\" stdSqlType=\"VARCHAR\""
            + " precision=\"100\"/>\n"
            + "      </columns>\n"
            + "    </entity>\n"
            + ORM_TAIL;

    @TempDir
    Path tempDir;

    private final ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();

    private HikariDataSource dataSource;
    private String jdbcUrl;
    private IJdbcTemplate jdbcTemplate;

    @BeforeAll
    static void init() {
        CoreInitialization.initialize();
    }

    @AfterAll
    static void destroy() {
        CoreInitialization.destroy();
    }

    @AfterEach
    void tearDown() {
        if (dataSource != null) {
            dataSource.close();
            dataSource = null;
        }
    }

    // ------------------------------------------------------------- fixtures

    /** Seeds the legacy database (unquoted upper-case DDL, Phase 1 discipline). */
    private HikariDataSource seedDb(String... ddl) throws Exception {
        // the takeover URL face carries no password; the non-sensitive user rides in
        // the URL itself (H2 USER property), exactly the documented usage shape
        jdbcUrl = "jdbc:h2:mem:takeover_" + java.util.UUID.randomUUID()
                + ";DB_CLOSE_DELAY=-1;USER=sa";
        dataSource = new HikariDataSource();
        dataSource.setJdbcUrl(jdbcUrl);
        dataSource.setDriverClassName("org.h2.Driver");
        dataSource.setUsername("sa");
        dataSource.setPassword("");
        JdbcFactory factory = new JdbcFactory();
        ITransactionTemplate transactionTemplate = factory.newTransactionTemplate(dataSource);
        jdbcTemplate = factory.newJdbcTemplate(transactionTemplate);
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            for (String sql : ddl) {
                statement.execute(sql);
            }
        }
        return dataSource;
    }

    private Path writeTargetModel() throws Exception {
        Path file = tempDir.resolve("target.orm.xml");
        Files.write(file, TARGET_ORM.getBytes(StandardCharsets.UTF_8));
        return file;
    }

    private Path outDir() {
        return tempDir.resolve("migrations");
    }

    private CliDbMigrationGenerateCommand command() {
        CliDbMigrationGenerateCommand command = new CliDbMigrationGenerateCommand();
        command.setOut(new PrintStream(outBytes, true, StandardCharsets.UTF_8));
        command.setErr(new PrintStream(errBytes, true, StandardCharsets.UTF_8));
        return command;
    }

    private CommandLine commandLine(CliDbMigrationGenerateCommand command) {
        TestCliDbMigrationValidateCommand.MapFactory factory =
                new TestCliDbMigrationValidateCommand.MapFactory();
        factory.instances.put(CliDbMigrationGenerateCommand.class, command);
        return new CommandLine(new MainCommand(), factory);
    }

    private String out() {
        return outBytes.toString(StandardCharsets.UTF_8);
    }

    private String err() {
        return errBytes.toString(StandardCharsets.UTF_8);
    }

    private List<Path> listArtifacts() throws Exception {
        Path dir = outDir();
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(dir)) {
            return files.toList();
        }
    }

    // ------------------------------------------------------------- the round trip

    /**
     * The core takeover round trip: seed H2 → generate against the reverse-discovered
     * baseline → strict artifact → migrate → independent projection → aspect-filtered
     * re-diff = zero drift.
     */
    @Test
    void testTakeoverRoundTripGenerateMigrateDriftIsZeroWithinScope() throws Exception {
        seedDb(
                "CREATE TABLE T_BASE (CODE VARCHAR(36) NOT NULL, NAME VARCHAR(100), "
                        + "AMOUNT NUMERIC(18,2), PRIMARY KEY (CODE))",
                "CREATE INDEX IDX_T_BASE_NAME ON T_BASE (NAME)",
                // a view mixed into discovery must never reach the baseline (plan D2)
                "CREATE VIEW V_BASE AS SELECT CODE, NAME FROM T_BASE");
        Path target = writeTargetModel();
        Files.createDirectories(outDir());

        CountingDiffProvider provider = new CountingDiffProvider();
        CliDbMigrationGenerateCommand command = command();
        command.setSchemaDiffProvider(provider);

        // 1) takeover generate: the discovered baseline is the old model
        int exit = commandLine(command).execute("db-migration", "generate",
                "--from-db-url", jdbcUrl, "--to-orm", target.toString(),
                "--out", outDir().toString(), "--description", "takeover");
        assertEquals(0, exit, out() + err());
        assertTrue(provider.calls.get() > 0, "generate ran through the diff SPI");

        // the generated artifact exists and carries exactly the expressible evolution
        List<Path> artifacts = listArtifacts();
        assertEquals(1, artifacts.size(), "exactly one artifact is written");
        String xml = Files.readString(artifacts.get(0), StandardCharsets.UTF_8);
        assertTrue(xml.contains("<addColumn"), xml);
        assertTrue(xml.contains("<createTable"), xml);
        assertFalse(xml.contains("createView"), "the VIEW never leaks into the artifact");
        assertFalse(xml.contains("V_BASE"), "the VIEW is filtered post-discovery");

        // 2) strict migration.xdef parse-back (the same chain the engine uses)
        XNode node = XNodeParser.instance().parseFromResource(
                new FileResource(artifacts.get(0).toFile()));
        DbMigrationModel migration = assertInstanceOf(DbMigrationModel.class,
                new DslModelParser(CliDbMigrationGenerateCommand.MIGRATION_XDEF).parseFromNode(node));
        // the strict parse-back leaves the sub-type field unset (MigrationFileScanner
        // backfills it from the class); backfill the same way for the engine dispatch
        for (io.nop.db.migration.model.DbChangeModel change : migration.getChangeset()) {
            if (change.getType() == null) {
                if (change instanceof io.nop.db.migration.model.CreateTableChange) {
                    change.setType(io.nop.db.migration.api.ChangeTypes.CREATE_TABLE);
                } else if (change instanceof io.nop.db.migration.model.AddColumnChange) {
                    change.setType(io.nop.db.migration.api.ChangeTypes.ADD_COLUMN);
                } else if (change instanceof io.nop.db.migration.model.AlterColumnChange) {
                    change.setType(io.nop.db.migration.api.ChangeTypes.ALTER_COLUMN);
                }
            }
            assertNotNull(change.getType(), "change type backfilled: " + change.getId());
        }

        // 3) migrate: the engine applies the parsed-back takeover artifact onto the
        //    same seeded H2 (the WI19 in-memory journey pattern)
        IDialect dialect = DialectManager.instance().getDialect("h2");
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace("default");
        context.setInstalledBy("takeover-test");
        // takeover semantics: the seeded legacy schema exists without a ledger, so the
        // migrate step must opt in explicitly (--allow-existing), never probe around it
        context.setAllowExisting(true);
        context.setMigrations(List.of(migration));
        MigrationResult result = new MigrationEngine().migrate(context);
        assertTrue(result.isSuccess(), String.valueOf(result.getErrorMessage()));
        assertEquals(1, result.getExecutedCount());

        // 4) independent projection of the migrated database (information_schema only)
        OrmModel projection = new TakeoverSchemaProjector(jdbcTemplate,
                new H2InformationSchemaMetaProvider(jdbcTemplate)).project("default");

        // 5) aspect-filtered re-diff: ZERO differences inside the comparison scope
        OrmModel targetModel = (OrmModel) io.nop.xlang.xdsl.DslModelHelper.loadDslModel(
                new FileResource(target.toFile()));
        SchemaDiffResult drift = new DefaultSchemaDiffProvider().diff(projection, targetModel,
                new SchemaDiffOptions(DRIFT_ASPECTS, SchemaDiffOptions.UnsupportedPolicy.FAIL));
        assertTrue(drift.getChanges().isEmpty(),
                "zero drift inside the comparison scope, got " + drift.getChanges());
        assertTrue(drift.getDiagnostics().isEmpty(), drift.getDiagnostics().toString());
        assertTrue(drift.getUnsupportedChanges().isEmpty(), "no out-of-scope difference surfaced");

        // 6) stdSqlType participates explicitly (the bundled columnTypes aspect is out of
        //    the drift scope but the recoverable "类型" is not silently skipped)
        assertProjectionTypesMatch(projection, targetModel);
    }

    // ------------------------------------------------------------- negatives

    /** D5: giving both old-model sources is a typed usage error (exit 2). */
    @Test
    void testFromOrmAndFromDbUrlAreMutuallyExclusiveWithUsageExit() throws Exception {
        seedDb("CREATE TABLE T_BASE (CODE VARCHAR(36) NOT NULL, PRIMARY KEY (CODE))");
        Path target = writeTargetModel();
        Path fakeOrm = tempDir.resolve("fake.orm.xml");
        Files.write(fakeOrm, TARGET_ORM.getBytes(StandardCharsets.UTF_8));
        CliDbMigrationGenerateCommand command = command();
        CountingDiffProvider provider = new CountingDiffProvider();
        command.setSchemaDiffProvider(provider);

        // picocli prints the ParameterException on the process stderr (not the command
        // stream the harness replaces), so the usage message is asserted on System.err
        PrintStream originalErr = System.err;
        ByteArrayOutputStream processErr = new ByteArrayOutputStream();
        System.setErr(new PrintStream(processErr, true, StandardCharsets.UTF_8));

        int exit = commandLine(command).execute("db-migration", "generate",
                "--from-orm", fakeOrm.toString(), "--from-db-url", jdbcUrl,
                "--to-orm", target.toString(), "--out", outDir().toString());
        System.setErr(originalErr);

        assertEquals(DbMigrationExitCodes.USAGE, exit, "the mutual exclusion is exit 2");
        String combined = processErr.toString(StandardCharsets.UTF_8) + out() + err();
        assertTrue(combined.contains("mutually exclusive"), combined);
        assertFalse(combined.contains(jdbcUrl),
                "the URL never surfaces in the usage error (WI20 sentinel)");
        assertTrue(listArtifacts().isEmpty(), "no artifact for a usage error");
        assertEquals(0, provider.calls.get(), "a usage error never reaches the diff SPI");
    }

    /** An empty PUBLIC schema (no table to take over) fails typed, no artifact. */
    @Test
    void testEmptyDatabaseFailsTypedWithoutArtifact() throws Exception {
        seedDb(); // no DDL at all: zero user tables
        Path target = writeTargetModel();
        CliDbMigrationGenerateCommand command = command();

        int exit = commandLine(command).execute("db-migration", "generate",
                "--from-db-url", jdbcUrl, "--to-orm", target.toString(),
                "--out", outDir().toString());

        assertEquals(DbMigrationExitCodes.FAILURE, exit);
        assertTrue(err().contains("no baseline to take over"), err());
        assertFalse(err().contains(jdbcUrl), "the URL never surfaces in the error (WI20)");
        assertTrue(listArtifacts().isEmpty());
    }

    /**
     * The VIEW exclusion (D2): a database holding only a view is an empty baseline —
     * the tableView entity is filtered post-discovery, so no view ever becomes a
     * take-over-able table.
     */
    @Test
    void testViewOnlyDatabaseIsFilteredToAnEmptyBaseline() throws Exception {
        seedDb(
                "CREATE TABLE T_X (CODE VARCHAR(36) NOT NULL, PRIMARY KEY (CODE))",
                "CREATE VIEW V_X AS SELECT CODE FROM T_X",
                "DROP TABLE T_X CASCADE"); // leaves exactly the view behind
        Path target = writeTargetModel();
        CliDbMigrationGenerateCommand command = command();

        int exit = commandLine(command).execute("db-migration", "generate",
                "--from-db-url", jdbcUrl, "--to-orm", target.toString(),
                "--out", outDir().toString());

        assertEquals(DbMigrationExitCodes.FAILURE, exit);
        assertTrue(err().contains("no baseline to take over"),
                "the view is filtered and the baseline is empty: " + err());
        assertTrue(listArtifacts().isEmpty());
    }

    /** D1: the takeover URL face is H2-only and never carries credentials. */
    @Test
    void testNonH2UrlIsTypedRejected() throws Exception {
        Path target = writeTargetModel();
        CliDbMigrationGenerateCommand command = command();

        int exit = commandLine(command).execute("db-migration", "generate",
                "--from-db-url", "jdbc:postgresql://localhost/demo", "--to-orm",
                target.toString(), "--out", outDir().toString());

        assertEquals(DbMigrationExitCodes.FAILURE, exit);
        assertTrue(err().contains("only H2 URLs"), err());
        assertTrue(listArtifacts().isEmpty());
    }

    /** WI20 sentinel: the connection URL never leaks into output or the JSON document. */
    @Test
    void testConnectionUrlNeverLeaksIntoOutputOrJson() throws Exception {
        seedDb("CREATE TABLE T_BASE (CODE VARCHAR(36) NOT NULL, PRIMARY KEY (CODE))");
        Path target = writeTargetModel();
        Files.createDirectories(outDir());
        CliDbMigrationGenerateCommand command = command();

        int exit = commandLine(command).execute("db-migration", "generate",
                "--from-db-url", jdbcUrl, "--to-orm", target.toString(),
                "--out", outDir().toString(), "--json");

        assertEquals(0, exit, out() + err());
        String combined = out() + err();
        assertFalse(combined.contains(jdbcUrl), "the URL must not leak: " + combined);
        assertFalse(combined.contains("jdbc:h2"), "no connection string on the CLI surface");
        // the JSON result document is structured: it carries no connection facet at all
        io.nop.core.lang.json.JsonTool.parseMap(out().trim());
    }

    // ------------------------------------------------------------- helpers

    /** A counting SPI wrapper proving the takeover path runs through the diff SPI. */
    static final class CountingDiffProvider implements io.nop.db.migration.api.ISchemaDiffProvider {
        final AtomicInteger calls = new AtomicInteger();
        private final io.nop.db.migration.api.ISchemaDiffProvider delegate =
                new DefaultSchemaDiffProvider();

        @Override
        public SchemaDiffResult diff(OrmModel oldModel, OrmModel newModel, SchemaDiffOptions options) {
            calls.incrementAndGet();
            return delegate.diff(oldModel, newModel, options);
        }
    }

    private void assertProjectionTypesMatch(OrmModel projection, OrmModel targetModel) {
        TreeMap<String, OrmEntityModel> byTable = new TreeMap<>();
        for (OrmEntityModel entity : targetModel.getEntities()) {
            byTable.put(entity.getTableName(), entity);
        }
        for (OrmEntityModel projected : projection.getEntities()) {
            OrmEntityModel entity = byTable.get(projected.getTableName());
            assertNotNull(entity, "table " + projected.getTableName());
            TreeMap<String, OrmColumnModel> byCode = new TreeMap<>();
            for (OrmColumnModel column : entity.getColumns()) {
                byCode.put(column.getCode(), column);
            }
            for (OrmColumnModel column : projected.getColumns()) {
                OrmColumnModel expected = byCode.get(column.getCode());
                assertNotNull(expected,
                        "column " + projected.getTableName() + "." + column.getCode());
                assertEquals(expected.getStdSqlType(), column.getStdSqlType(),
                        "stdSqlType participates in the comparison: table="
                                + projected.getTableName() + " column=" + column.getCode());
            }
        }
    }

    /**
     * The independent projection for the takeover loop (the WI19 drift face, scoped to
     * this test module): reads the migrated database back through H2 information_schema
     * (never by replaying migration files or the discovery), and carries only the
     * recoverable aspects. Names keep the unquoted upper-case H2 storage case, which is
     * exactly the case the discovered baseline and the target model spell.
     */
    static final class TakeoverSchemaProjector {

        /** Engine-owned ledger tables are infrastructure, not schema content. */
        static final Set<String> LEDGER_TABLES = Set.of(
                "nop_db_migration_history", "nop_db_migration_change",
                "nop_db_migration_ledger_upgrade", "nop_db_migration_lock_lease");

        /** H2 system-generated backing indexes of primary keys. */
        static final Pattern SYSTEM_INDEX_NAME = Pattern.compile("(PRIMARY_KEY_|SYS_).*");

        private final IJdbcTemplate jdbcTemplate;
        private final ISchemaMetaProvider metaProvider;

        TakeoverSchemaProjector(IJdbcTemplate jdbcTemplate, ISchemaMetaProvider metaProvider) {
            this.jdbcTemplate = jdbcTemplate;
            this.metaProvider = metaProvider;
        }

        OrmModel project(String querySpace) {
            List<String> tableNames = readTableNames();
            OrmModel model = new OrmModel();
            List<OrmEntityModel> entities = new ArrayList<>();
            for (String tableName : tableNames) {
                if (LEDGER_TABLES.contains(tableName.toLowerCase())) {
                    continue;
                }
                entities.add(projectTable(querySpace, tableName));
            }
            model.setEntities(entities);
            return model;
        }

        private OrmEntityModel projectTable(String querySpace, String tableName) {
            MetaValue<List<SchemaColumnMeta>> columnAnswer =
                    metaProvider.getColumnMetas(querySpace, tableName);
            assertEquals(MetaAvailability.AVAILABLE, columnAnswer.getAvailability(), tableName);

            java.util.Map<String, OrmColumnModel> columnsByCode = new TreeMap<>();
            OrmEntityModel entity = new OrmEntityModel();
            entity.setName("takeover." + tableName);
            entity.setTableName(tableName);
            entity.setQuerySpace(querySpace);

            int ordinal = 1;
            for (SchemaColumnMeta column : columnAnswer.getValue()) {
                OrmColumnModel columnModel = new OrmColumnModel();
                columnModel.setName(column.getColumnName().toLowerCase());
                columnModel.setCode(column.getColumnName());
                columnModel.setPropId(ordinal++);
                StdSqlType std = column.getSqlType().getValue();
                // the discovery face and the information_schema face spell an H2
                // NUMERIC column differently (discovery: DECIMAL, meta provider:
                // NUMERIC); the comparison normalizes to the discovery spelling, the
                // same "统一大小写/统一词表" discipline as the WI19 projector
                if (std == StdSqlType.NUMERIC) {
                    std = StdSqlType.DECIMAL;
                }
                columnModel.setStdSqlType(std);
                columnModel.setMandatory(!Boolean.TRUE.equals(column.getNullable().getValue()));
                // non-recoverable aspects are deliberately NOT carried
                columnsByCode.put(columnModel.getCode(), columnModel);
            }
            entity.setColumns(new ArrayList<>(columnsByCode.values()));

            List<OrmIndexModel> indexes = new ArrayList<>();
            MetaValue<List<SchemaIndexMeta>> indexAnswer =
                    metaProvider.getIndexMetas(querySpace, tableName);
            if (indexAnswer.getAvailability() == MetaAvailability.AVAILABLE) {
                for (SchemaIndexMeta index : indexAnswer.getValue()) {
                    if (SYSTEM_INDEX_NAME.matcher(index.getIndexName()).matches()) {
                        continue;
                    }
                    OrmIndexModel indexModel = new OrmIndexModel();
                    indexModel.setName(index.getIndexName());
                    indexModel.setUnique(Boolean.TRUE.equals(index.getUnique().getValue()));
                    List<OrmIndexColumnModel> indexColumns = new ArrayList<>();
                    for (String columnName : index.getColumnNames().getValue()) {
                        OrmColumnModel columnModel = columnsByCode.get(columnName);
                        assertNotNull(columnModel,
                                "index " + index.getIndexName() + " column " + columnName);
                        OrmIndexColumnModel indexColumn = new OrmIndexColumnModel();
                        indexColumn.setColumnModel(columnModel);
                        indexColumns.add(indexColumn);
                    }
                    indexModel.setColumns(indexColumns);
                    indexes.add(indexModel);
                }
            }
            entity.setIndexes(indexes);
            return entity;
        }

        private List<String> readTableNames() {
            return jdbcTemplate.runWithConnection(new SQL("takeover projection table enumeration"),
                    connection -> {
                        try (Statement statement = connection.createStatement();
                             java.sql.ResultSet resultSet = statement.executeQuery(
                                     "SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES "
                                             + "WHERE TABLE_SCHEMA = 'PUBLIC' "
                                             + "AND TABLE_TYPE = 'BASE TABLE' ORDER BY TABLE_NAME")) {
                            List<String> names = new ArrayList<>();
                            while (resultSet.next()) {
                                names.add(resultSet.getString(1));
                            }
                            return names;
                        } catch (java.sql.SQLException e) {
                            throw new IllegalStateException(e.getMessage(), e);
                        }
                    });
        }
    }
}
