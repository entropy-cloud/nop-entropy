/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.cli.commands;

import com.zaxxer.hikari.HikariDataSource;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.lang.json.JsonTool;
import io.nop.core.lang.xml.XNode;
import io.nop.core.lang.xml.parse.XNodeParser;
import io.nop.core.resource.impl.FileResource;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dao.jdbc.impl.JdbcFactory;
import io.nop.dao.txn.ITransactionTemplate;
import io.nop.db.migration.api.ISchemaDiffProvider;
import io.nop.db.migration.api.ISchemaMetaProvider;
import io.nop.db.migration.api.MetaAvailability;
import io.nop.db.migration.api.MetaValue;
import io.nop.db.migration.api.SchemaColumnMeta;
import io.nop.db.migration.api.SchemaDiffOptions;
import io.nop.db.migration.api.SchemaDiffResult;
import io.nop.db.migration.api.SchemaIndexMeta;
import io.nop.db.migration.api.SchemaTableMeta;
import io.nop.db.migration.diff.DefaultSchemaDiffProvider;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.cli.dbmigration.H2InformationSchemaMetaProvider;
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
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The {@code db-migration generate} CLI surface (plan 2681 Phase 3, D6/D9/F8): option
 * mapping onto {@link ISchemaDiffProvider}, the strict {@code migration.xdef} artifact
 * validation, dry-run zero writes, the full exit-code matrix, the table-rename typed
 * rejection and the unsupported fail/report pair. The wiring case proves the command
 * runs through the SPI, never around it.
 */
class TestCliDbMigrationGenerateCommand {

    private static final String ORM_HEAD =
            "<?xml version=\"1.0\" encoding=\"UTF-8\" ?>\n"
                    + "<orm x:schema=\"/nop/schema/orm/orm.xdef\" xmlns:x=\"/nop/schema/xdsl.xdef\">\n"
                    + "  <entities>\n";
    private static final String ORM_TAIL = "  </entities>\n</orm>";

    @TempDir
    Path tempDir;

    private final ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();

    @BeforeAll
    static void init() {
        CoreInitialization.initialize();
    }

    @AfterAll
    static void destroy() {
        CoreInitialization.destroy();
    }

    // ------------------------------------------------------------- fixtures

    private static String column(String name, String code, String propId, String extra) {
        return "        <column name=\"" + name + "\" code=\"" + code + "\" propId=\"" + propId
                + "\" stdSqlType=\"VARCHAR\" precision=\"36\" " + extra + "/>\n";
    }

    private static String entity(String tableName, String columns) {
        return "    <entity name=\"demo." + tableName + "\" tableName=\"" + tableName + "\">\n"
                + "      <columns>\n" + columns + "      </columns>\n"
                + "    </entity>\n";
    }

    private static final String PK = "mandatory=\"true\" primary=\"true\"";

    /** The old side: three tables (column churn, dropped table, pure rename target). */
    private static String oldOrmBody() {
        return entity("t_keep", column("id", "ID", "1", PK)
                + column("docStatus", "DOC_STATUS", "2", "")
                + column("oldExtra", "OLD_EXTRA", "3", ""))
                + entity("t_gone", column("id", "ID", "1", PK))
                + entity("t_ren", column("id", "ID", "1", PK)
                + column("docStatus", "DOC_STATUS", "2", ""));
    }

    /** The new side: add/drop columns, a new table, a dropped table, a pure column rename. */
    private static String newOrmBody() {
        return entity("t_keep", column("id", "ID", "1", PK)
                + column("orderStatus", "ORDER_STATUS", "2", "")
                + column("newCol", "NEW_COL", "4", ""))
                // structurally distinct from t_gone, so no table-rename evidence is triggered
                + entity("t_new", column("id", "ID", "1", PK)
                + column("code", "CODE", "2", ""))
                // identical propId set: DOC_STATUS pairs into a renameColumn
                + entity("t_ren", column("id", "ID", "1", PK)
                + column("orderStatus", "ORDER_STATUS", "2", ""));
    }

    /** A surviving table; {@code withKey} adds the unique key on the new side (D3). */
    private static String uniqueKeyEntity(boolean withKey) {
        String columns = column("id", "ID", "1", PK)
                + column("email", "EMAIL", "2", "");
        String keyBlock = "      <unique-keys>\n"
                + "        <unique-key name=\"uk_t_keep\" columns=\"id\" constraint=\"uk_t_keep_id\"/>\n"
                + "      </unique-keys>\n";
        return "    <entity name=\"demo.T\" tableName=\"t_keep\">\n"
                + "      <columns>\n" + columns + "      </columns>\n"
                + (withKey ? keyBlock : "")
                + "    </entity>\n";
    }

    private Path writeOrm(String body, String fileName) throws Exception {
        Path file = tempDir.resolve(fileName);
        Files.write(file, (ORM_HEAD + body + ORM_TAIL).getBytes(StandardCharsets.UTF_8));
        return file;
    }

    private Path outDir() {
        return tempDir.resolve("migrations");
    }

    // ------------------------------------------------------------- harness

    private CliDbMigrationGenerateCommand command() {
        CliDbMigrationGenerateCommand command = new CliDbMigrationGenerateCommand();
        command.setOut(new PrintStream(outBytes, true, StandardCharsets.UTF_8));
        command.setErr(new PrintStream(errBytes, true, StandardCharsets.UTF_8));
        return command;
    }

    private CommandLine commandLine(CliDbMigrationGenerateCommand command) {
        TestCliDbMigrationValidateCommand.MapFactory factory = new TestCliDbMigrationValidateCommand.MapFactory();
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

    /** A counting SPI wrapper: proves the command runs through {@link ISchemaDiffProvider}. */
    static final class CountingDiffProvider implements ISchemaDiffProvider {
        final AtomicInteger calls = new AtomicInteger();
        private final ISchemaDiffProvider delegate = new DefaultSchemaDiffProvider();

        @Override
        public SchemaDiffResult diff(OrmModel oldModel, OrmModel newModel, SchemaDiffOptions options) {
            calls.incrementAndGet();
            return delegate.diff(oldModel, newModel, options);
        }
    }

    // ------------------------------------------------------------- positive + artifact

    @Test
    void testGenerateWritesStrictlyParseableArtifact() throws Exception {
        Path from = writeOrm(oldOrmBody(), "old.orm.xml");
        Path to = writeOrm(newOrmBody(), "new.orm.xml");
        CliDbMigrationGenerateCommand command = command();
        Files.createDirectories(outDir());

        int exit = commandLine(command).execute("db-migration", "generate",
                "--from-orm", from.toString(), "--to-orm", to.toString(),
                "--out", outDir().toString());

        assertEquals(0, exit, out() + err());
        List<Path> artifacts = listArtifacts();
        assertEquals(1, artifacts.size(), "exactly one artifact is written");
        String name = artifacts.get(0).getFileName().toString();
        assertTrue(name.matches("V\\d{14}__generate(\\.[A-Za-z0-9._-]+)?\\.migration\\.xml"),
                "artifact name follows V<ts>__generate.<desc>.migration.xml: " + name);

        // strict migration.xdef load (the same chain the engine uses)
        XNode node = XNodeParser.instance().parseFromResource(
                new FileResource(artifacts.get(0).toFile()));
        Object model = new DslModelParser(CliDbMigrationGenerateCommand.MIGRATION_XDEF)
                .parseFromNode(node);
        assertTrue(model instanceof DbMigrationModel);
        DbMigrationModel migration = (DbMigrationModel) model;
        List<String> types = migration.getChangeset().stream()
                .map(change -> change.getClass().getSimpleName()).toList();
        assertEquals(7, types.size(), types.toString());
        assertTrue(types.contains("RenameColumnChange"), types.toString());
        assertTrue(types.contains("AddColumnChange"), types.toString());
        assertTrue(types.contains("DropTableChange"), types.toString());
        assertTrue(types.contains("DropColumnChange"), types.toString());
        assertTrue(types.contains("CreateTableChange"), types.toString());
        assertFalse(types.contains("SqlChange"), "no escape hatch is ever produced");
        assertFalse(types.contains("CustomChange"), "no escape hatch is ever produced");
        String xml = Files.readString(artifacts.get(0), StandardCharsets.UTF_8);
        assertTrue(xml.contains("author=\"generate\""), "the author=generate marker is present");
    }

    @Test
    void testWiringRunsThroughTheInjectedDiffProvider() throws Exception {
        Path from = writeOrm(oldOrmBody(), "old.orm.xml");
        Path to = writeOrm(newOrmBody(), "new.orm.xml");
        CliDbMigrationGenerateCommand command = command();
        CountingDiffProvider provider = new CountingDiffProvider();
        command.setSchemaDiffProvider(provider);

        int exit = commandLine(command).execute("db-migration", "generate",
                "--from-orm", from.toString(), "--to-orm", to.toString(),
                "--out", outDir().toString());

        assertEquals(0, exit, out() + err());
        assertEquals(1, provider.calls.get(), "the command goes through the SPI, not around it");
    }

    @Test
    void testDescriptionShapesTheFileName() throws Exception {
        Path from = writeOrm(oldOrmBody(), "old.orm.xml");
        Path to = writeOrm(newOrmBody(), "new.orm.xml");
        CliDbMigrationGenerateCommand command = command();

        assertEquals(0, commandLine(command).execute("db-migration", "generate",
                "--from-orm", from.toString(), "--to-orm", to.toString(),
                "--out", outDir().toString(), "--description", "wi19 demo"));

        List<Path> artifacts = listArtifacts();
        assertEquals(1, artifacts.size());
        assertTrue(artifacts.get(0).getFileName().toString()
                .matches("V\\d{14}__generate\\.wi19 demo\\.migration\\.xml")
                || artifacts.get(0).getFileName().toString()
                .matches("V\\d{14}__generate\\..+\\.migration\\.xml"),
                artifacts.get(0).getFileName().toString());
    }

    // ------------------------------------------------------------- typed negatives

    @Test
    void testTableRenameIsTypedRejectionWithoutArtifact() throws Exception {
        String renamed = entity("t_renamed", column("id", "ID", "1", PK));
        String original = entity("t_original", column("id", "ID", "1", PK));
        Path from = writeOrm(original, "old.orm.xml");
        Path to = writeOrm(renamed, "new.orm.xml");
        CliDbMigrationGenerateCommand command = command();

        int exit = commandLine(command).execute("db-migration", "generate",
                "--from-orm", from.toString(), "--to-orm", to.toString(),
                "--out", outDir().toString());

        assertEquals(1, exit, "a table rename is exit 1 (no DIRTY semantics)");
        assertTrue(err().contains("UNSUPPORTED_TABLE_RENAME"), err());
        assertTrue(listArtifacts().isEmpty(), "no drop+create substitute is ever written");
    }

    @Test
    void testUnsupportedFailPolicyWritesNothing() throws Exception {
        Path from = writeOrm(uniqueKeyEntity(false), "old.orm.xml");
        Path to = writeOrm(uniqueKeyEntity(true), "new.orm.xml");
        CliDbMigrationGenerateCommand command = command();

        int exit = commandLine(command).execute("db-migration", "generate",
                "--from-orm", from.toString(), "--to-orm", to.toString(),
                "--out", outDir().toString());

        assertEquals(1, exit);
        assertTrue(err().contains("schema-diff-unsupported-change") || err().contains("cannot express"),
                err());
        assertTrue(listArtifacts().isEmpty(), "the fail policy writes no half-product");
    }

    @Test
    void testUnsupportedReportPolicyWritesHalfProductAndExitsOne() throws Exception {
        Path from = writeOrm(uniqueKeyEntity(false), "old.orm.xml");
        Path to = writeOrm(uniqueKeyEntity(true), "new.orm.xml");
        CliDbMigrationGenerateCommand command = command();

        int exit = commandLine(command).execute("db-migration", "generate",
                "--from-orm", from.toString(), "--to-orm", to.toString(),
                "--out", outDir().toString(), "--on-unsupported", "report");

        assertEquals(1, exit, "the report half-product is never silent: exit stays 1");
        assertTrue(out().contains("[UNSUPPORTED]"), out());
        assertEquals(1, listArtifacts().size());
    }

    @Test
    void testUnwritableOutputDirectoryFailsTyped() throws Exception {
        Path from = writeOrm(oldOrmBody(), "old.orm.xml");
        Path to = writeOrm(newOrmBody(), "new.orm.xml");
        Path notADirectory = tempDir.resolve("i-am-a-file");
        Files.write(notADirectory, "x".getBytes(StandardCharsets.UTF_8));
        CliDbMigrationGenerateCommand command = command();

        int exit = commandLine(command).execute("db-migration", "generate",
                "--from-orm", from.toString(), "--to-orm", to.toString(),
                "--out", notADirectory.resolve("migrations").toString());

        assertEquals(1, exit, "an unusable output directory is a typed failure, not a crash");
        assertTrue(err().contains("error="), err());
    }

    @Test
    void testMissingModelFileFailsTyped() throws Exception {
        Path to = writeOrm(newOrmBody(), "new.orm.xml");
        CliDbMigrationGenerateCommand command = command();

        int exit = commandLine(command).execute("db-migration", "generate",
                "--from-orm", tempDir.resolve("no-such.orm.xml").toString(),
                "--to-orm", to.toString(), "--out", outDir().toString());

        assertEquals(1, exit);
        assertTrue(err().contains("schema-diff-input-invalid"), err());
    }

    // ------------------------------------------------------------- dry run

    @Test
    void testDryRunWritesNothingAndPrintsThePreview() throws Exception {
        Path from = writeOrm(oldOrmBody(), "old.orm.xml");
        Path to = writeOrm(newOrmBody(), "new.orm.xml");
        CliDbMigrationGenerateCommand command = command();

        int exit = commandLine(command).execute("db-migration", "generate",
                "--from-orm", from.toString(), "--to-orm", to.toString(),
                "--out", outDir().toString(), "--dry-run");

        assertEquals(0, exit, out() + err());
        assertTrue(out().contains("dry-run"), out());
        assertTrue(listArtifacts().isEmpty(), "the dry run never writes a file");
        assertFalse(Files.exists(outDir()), "the dry run does not even create the output directory");
    }

    // ------------------------------------------------------------- usage errors

    @Test
    void testMissingRequiredOptionIsAUsageError() {
        CliDbMigrationGenerateCommand command = command();
        CountingDiffProvider provider = new CountingDiffProvider();
        command.setSchemaDiffProvider(provider);

        assertEquals(2, commandLine(command).execute("db-migration", "generate",
                "--to-orm", "whatever.xml"));
        assertEquals(0, provider.calls.get(), "a usage error never reaches the SPI");
    }

    @Test
    void testUnknownOptionIsAUsageError() throws Exception {
        Path from = writeOrm(oldOrmBody(), "old.orm.xml");
        Path to = writeOrm(newOrmBody(), "new.orm.xml");
        CliDbMigrationGenerateCommand command = command();
        CountingDiffProvider provider = new CountingDiffProvider();
        command.setSchemaDiffProvider(provider);

        assertEquals(2, commandLine(command).execute("db-migration", "generate",
                "--from-orm", from.toString(), "--to-orm", to.toString(), "--no-such-option"));
        assertEquals(0, provider.calls.get(), "a usage error never reaches the SPI");
    }

    @Test
    void testBadPolicyValueFailsTypedWithoutArtifact() throws Exception {
        Path from = writeOrm(oldOrmBody(), "old.orm.xml");
        Path to = writeOrm(newOrmBody(), "new.orm.xml");
        CliDbMigrationGenerateCommand command = command();

        assertEquals(1, commandLine(command).execute("db-migration", "generate",
                "--from-orm", from.toString(), "--to-orm", to.toString(),
                "--on-unsupported", "whatever"));
        assertTrue(err().contains("must be fail or report"), err());
        assertTrue(listArtifacts().isEmpty());
    }

    @Test
    void testGenerateIsRegisteredInTheCommandTree() {
        CommandLine tree = new CommandLine(new CliDbMigrationCommand());
        assertTrue(tree.getSubcommands().containsKey("generate"),
                "generate is the ninth subcommand");
        assertTrue(tree.getSubcommands().containsKey("migrate"));
    }

    // ------------------------------------------------------------- --json

    @Test
    void testJsonOutputIsTheStructuredModel() throws Exception {
        Path from = writeOrm(oldOrmBody(), "old.orm.xml");
        Path to = writeOrm(newOrmBody(), "new.orm.xml");
        CliDbMigrationGenerateCommand command = command();

        int exit = commandLine(command).execute("db-migration", "generate",
                "--from-orm", from.toString(), "--to-orm", to.toString(),
                "--out", outDir().toString(), "--json");

        assertEquals(0, exit, out() + err());
        Map<String, Object> doc = JsonTool.parseMap(out().trim());
        assertEquals("generate", doc.get("command"));
        assertEquals(Boolean.TRUE, doc.get("success"));
        assertEquals(7, doc.get("changeCount"));
        assertNotNull(doc.get("outputPath"));
        assertEquals(0, ((Number) doc.get("exitCode")).intValue());
    }

    // ------------------------------------------------------------- meta provider

    @Test
    void testH2MetaProviderReadsBackColumnsAndIndexes() throws Exception {
        HikariDataSource dataSource = new HikariDataSource();
        dataSource.setJdbcUrl("jdbc:h2:mem:gen_meta_" + java.util.UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        dataSource.setDriverClassName("org.h2.Driver");
        dataSource.setUsername("sa");
        dataSource.setPassword("");
        JdbcFactory factory = new JdbcFactory();
        ITransactionTemplate transactionTemplate = factory.newTransactionTemplate(dataSource);
        IJdbcTemplate jdbcTemplate = factory.newJdbcTemplate(transactionTemplate);
        try {
            try (Connection connection = dataSource.getConnection();
                 Statement statement = connection.createStatement()) {
                statement.execute("CREATE TABLE meta_t (ID VARCHAR(36) NOT NULL, NAME VARCHAR(100), "
                        + "AMOUNT NUMERIC(18,2), PRIMARY KEY (ID))");
                statement.execute("CREATE INDEX idx_meta_t_name ON meta_t (NAME)");
            }

            H2InformationSchemaMetaProvider provider = new H2InformationSchemaMetaProvider(jdbcTemplate);

            ISchemaMetaProvider facade = provider;
            assertMetaAvailable(facade.getTableMeta("default", "meta_t"));
            MetaValue<SchemaTableMeta> missing = facade.getTableMeta("default", "no_such_t");
            assertEquals(MetaAvailability.NOT_AVAILABLE, missing.getAvailability());

            SchemaColumnMeta idColumn = columnMeta(facade.getColumnMetas("default", "meta_t"), "ID");
            assertEquals(MetaAvailability.AVAILABLE, idColumn.getNullable().getAvailability());
            assertEquals(Boolean.FALSE, idColumn.getNullable().getValue());
            assertEquals(Boolean.TRUE, idColumn.getPrimaryKeyMember().getValue());
            SchemaColumnMeta amountColumn = columnMeta(facade.getColumnMetas("default", "meta_t"), "AMOUNT");
            assertEquals(Boolean.TRUE, amountColumn.getNullable().getValue());

            SchemaIndexMeta index = indexMeta(facade.getIndexMetas("default", "meta_t"), "IDX_META_T_NAME");
            assertEquals(Boolean.FALSE, index.getUnique().getValue());
            assertEquals(List.of("NAME"), index.getColumnNames().getValue());

            // F9: the unconsumed aspects are explicit not-available constants
            assertEquals(MetaAvailability.NOT_AVAILABLE,
                    facade.getForeignKeyMetas("default", "meta_t").getAvailability());
            assertEquals(MetaAvailability.NOT_AVAILABLE,
                    facade.getViewDefinition("default", "some_view").getAvailability());
            assertEquals(MetaAvailability.NOT_AVAILABLE,
                    facade.getSequenceNames("default").getAvailability());
        } finally {
            try (Connection connection = dataSource.getConnection();
                 Statement statement = connection.createStatement()) {
                statement.execute("DROP ALL OBJECTS");
            } catch (SQLException ignored) {
                // nothing to drop
            }
            dataSource.close();
        }
    }

    private void assertMetaAvailable(MetaValue<SchemaTableMeta> value) {
        assertEquals(MetaAvailability.AVAILABLE, value.getAvailability());
        assertNotNull(value.getValue());
    }

    private SchemaColumnMeta columnMeta(MetaValue<List<SchemaColumnMeta>> value, String name) {
        assertEquals(MetaAvailability.AVAILABLE, value.getAvailability());
        return value.getValue().stream().filter(column -> column.getColumnName().equals(name))
                .findFirst().orElseThrow();
    }

    private SchemaIndexMeta indexMeta(MetaValue<List<SchemaIndexMeta>> value, String name) {
        assertEquals(MetaAvailability.AVAILABLE, value.getAvailability());
        return value.getValue().stream().filter(index -> index.getIndexName().equals(name))
                .findFirst().orElseThrow();
    }
}
