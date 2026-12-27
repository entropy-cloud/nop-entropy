/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.core.lang.sql.SQL;
import io.nop.core.lang.xml.parse.XNodeParser;
import io.nop.core.resource.impl.FileResource;
import io.nop.dataset.IDataRow;
import io.nop.dataset.IDataSet;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.api.GuardEvaluationContext;
import io.nop.db.migration.api.GuardOutcome;
import io.nop.db.migration.api.GuardResult;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.SchemaDiffAspects;
import io.nop.db.migration.api.SchemaDiffOptions;
import io.nop.db.migration.api.SchemaDiffResult;
import io.nop.db.migration.diff.CountingSchemaDiffProvider;
import io.nop.db.migration.diff.CountingSchemaMetaProvider;
import io.nop.db.migration.diff.DefaultSchemaDiffProvider;
import io.nop.db.migration.diff.H2InformationSchemaMetaProvider;
import io.nop.db.migration.diff.H2SchemaProjector;
import io.nop.db.migration.model.CustomChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.DropColumnChange;
import io.nop.db.migration.model.SqlChange;
import io.nop.orm.model.OrmColumnModel;
import io.nop.orm.model.OrmEntityModel;
import io.nop.orm.model.OrmIndexColumnModel;
import io.nop.orm.model.OrmIndexModel;
import io.nop.orm.model.OrmModel;
import io.nop.xlang.xdsl.DslModelHelper;
import io.nop.xlang.xdsl.DslModelParser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SCHEMA_DIFF_UNSUPPORTED_CHANGE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 4 (plan 2681 D7/F2): the drift-checker closed loop — the repeatable carrier of
 * the roadmap exit "端到端脚本可复现". Every journey runs on a real H2.
 *
 * <p>Chain: ORM model files → {@code ISchemaDiffProvider} semantic diff → generated
 * {@code V<ts>__generate.migration.xml} artifact written to disk and strictly parsed
 * back through {@code migration.xdef} (the same parse chain the engine and the CLI
 * command use) → {@link MigrationEngine} applies the parsed-back migration →
 * {@link H2SchemaProjector} reads the post-migration state back independently from
 * {@code information_schema} (never by replaying the migration files) → the SAME
 * differ, aspect-filtered to the recoverable aspects
 * {@code tables / columns / nullability / indexes}, re-diffs projection vs final model
 * → assert ZERO differences inside the comparison scope.</p>
 *
 * <p>The engine consumes the strictly parsed-back model (the {@code contextOf}
 * journey pattern of {@code TestWi13EndToEndJourney}): the module's test VFS mount
 * resolves into the source tree, so runtime-written migration directories are not
 * visible to {@code MigrationFileScanner}; the file itself is still validated by the
 * strict parse-back, and the parse-back must carry the same version, author and
 * changeset as the generated model.</p>
 *
 * <p>Out-of-scope aspects are proven NOT compared: the projection deliberately carries
 * no default values, no comments, no precision/scale, no PK membership flags, and the
 * drift aspect set excludes {@code defaults}, {@code uniqueKeys} and
 * {@code columnTypes} (bundled with precision/scale); the final model DOES carry
 * defaults / precision / PK flags, so a non-empty diff would mean they leaked into the
 * comparison. stdSqlType (the "类型" of the D7 recoverable list) is asserted explicitly
 * per column because the bundled {@code columnTypes} aspect cannot be scoped down.</p>
 */
class TestWi19DriftClosedLoop extends AbstractMigrationTestCase {

    private static final String QS = "default";

    private static final String XDEF = "/nop/schema/db-migration/migration.xdef";

    /**
     * The recoverable aspect list of D7. {@code columnTypes} (which bundles
     * precision/scale, explicitly non-comparable per D7) is excluded; stdSqlType
     * participation is asserted explicitly in {@link #assertProjectionTypesMatch}.
     */
    static final Set<String> DRIFT_ASPECTS = new LinkedHashSet<>(Arrays.asList(
            SchemaDiffAspects.TABLES, SchemaDiffAspects.COLUMNS,
            SchemaDiffAspects.NULLABILITY, SchemaDiffAspects.INDEXES));

    private static final String HEAD =
            "<?xml version=\"1.0\" encoding=\"UTF-8\" ?>\n"
                    + "<orm x:schema=\"/nop/schema/orm/orm.xdef\" xmlns:x=\"/nop/schema/xdsl.xdef\">\n"
                    + "  <entities>\n";
    private static final String TAIL = "  </entities>\n</orm>";

    /** The legacy table every model keeps (it is seeded directly into the old H2). */
    private static final String ENTITY_BASE =
            "    <entity name=\"demo.t_base\" tableName=\"t_base\">\n"
                    + "      <columns>\n"
                    + "        <column name=\"id\" code=\"ID\" propId=\"1\" stdSqlType=\"INTEGER\""
                    + " mandatory=\"true\" primary=\"true\"/>\n"
                    + "        <column name=\"name\" code=\"NAME\" propId=\"2\" stdSqlType=\"VARCHAR\""
                    + " precision=\"100\"/>\n"
                    + "      </columns>\n"
                    + "    </entity>\n";

    private static final String ENTITY_A_V1 =
            "    <entity name=\"demo.t_a\" tableName=\"t_a\">\n"
                    + "      <columns>\n"
                    + "        <column name=\"id\" code=\"ID\" propId=\"1\" stdSqlType=\"INTEGER\""
                    + " mandatory=\"true\" primary=\"true\"/>\n"
                    + "        <column name=\"name\" code=\"NAME\" propId=\"2\" stdSqlType=\"VARCHAR\""
                    + " precision=\"100\"/>\n"
                    + "      </columns>\n"
                    + "    </entity>\n";

    private static final String ENTITY_A_V2 =
            "    <entity name=\"demo.t_a\" tableName=\"t_a\">\n"
                    + "      <columns>\n"
                    + "        <column name=\"id\" code=\"ID\" propId=\"1\" stdSqlType=\"INTEGER\""
                    + " mandatory=\"true\" primary=\"true\"/>\n"
                    + "        <column name=\"name\" code=\"NAME\" propId=\"2\" stdSqlType=\"VARCHAR\""
                    + " precision=\"100\"/>\n"
                    + "        <column name=\"email\" code=\"EMAIL\" propId=\"3\" stdSqlType=\"VARCHAR\""
                    + " precision=\"200\" defaultValue=\"anon\"/>\n"
                    + "      </columns>\n"
                    + "      <indexes>\n"
                    + "        <index name=\"idx_t_a_name\"><column name=\"name\"/></index>\n"
                    + "        <index name=\"idx_t_a_email\"><column name=\"email\"/></index>\n"
                    + "      </indexes>\n"
                    + "    </entity>\n";

    private static final String ENTITY_A_V3_WITH_UK =
            "    <entity name=\"demo.t_a\" tableName=\"t_a\">\n"
                    + "      <columns>\n"
                    + "        <column name=\"id\" code=\"ID\" propId=\"1\" stdSqlType=\"INTEGER\""
                    + " mandatory=\"true\" primary=\"true\"/>\n"
                    + "        <column name=\"name\" code=\"NAME\" propId=\"2\" stdSqlType=\"VARCHAR\""
                    + " precision=\"100\"/>\n"
                    + "      </columns>\n"
                    + "      <indexes>\n"
                    + "        <index name=\"idx_t_a_name\"><column name=\"name\"/></index>\n"
                    + "      </indexes>\n"
                    + "      <unique-keys>\n"
                    + "        <unique-key name=\"uk_t_a_name\" columns=\"name\""
                    + " constraint=\"uk_t_a_name\"/>\n"
                    + "      </unique-keys>\n"
                    + "    </entity>\n";

    private static final String ENTITY_B_V2 =
            "    <entity name=\"demo.t_b\" tableName=\"t_b\">\n"
                    + "      <columns>\n"
                    + "        <column name=\"id\" code=\"ID\" propId=\"1\" stdSqlType=\"INTEGER\""
                    + " mandatory=\"true\" primary=\"true\"/>\n"
                    + "        <column name=\"label\" code=\"LABEL\" propId=\"2\" stdSqlType=\"VARCHAR\""
                    + " precision=\"50\" mandatory=\"true\"/>\n"
                    + "      </columns>\n"
                    + "    </entity>\n";

    @TempDir
    Path tempDir;

    private CountingSchemaDiffProvider diffProvider;
    private CountingSchemaMetaProvider metaProvider;
    private H2SchemaProjector projector;
    private Path artifactDir;
    private long versionSeed;
    private Path lastArtifact;

    @BeforeEach
    @Override
    protected void setUp() throws Exception {
        super.setUp();
        diffProvider = new CountingSchemaDiffProvider(new DefaultSchemaDiffProvider());
        metaProvider = new CountingSchemaMetaProvider(new H2InformationSchemaMetaProvider(jdbcTemplate));
        projector = new H2SchemaProjector(jdbcTemplate, metaProvider);

        // the "old database" of the journey: a legacy table no migration ever created
        executeSql("CREATE TABLE t_base (ID INTEGER NOT NULL, NAME VARCHAR(100))");

        artifactDir = tempDir.resolve("migrations");
        Files.createDirectories(artifactDir);
        versionSeed = System.currentTimeMillis() % 100_000_000L * 100;
    }

    /**
     * The main anti-hollow chain: model files → generate → migrate → independent
     * information_schema projection → aspect-filtered re-diff = zero inside the scope.
     */
    @Test
    void testClosedLoopGenerateMigrateReDiffIsZeroWithinScope() throws Exception {
        Path model0 = writeModel("model0.orm.xml", HEAD + ENTITY_BASE + TAIL);
        Path modelA = writeModel("model_a.orm.xml", HEAD + ENTITY_BASE + ENTITY_A_V1 + TAIL);
        Path modelB = writeModel("model_b.orm.xml", HEAD + ENTITY_BASE + ENTITY_A_V2 + ENTITY_B_V2 + TAIL);

        int callsBefore = diffProvider.getCalls();

        // 1) generate V1: baseline -> model A, applied onto the old H2
        List<DbChangeModel> v1Changes = generateArtifact(model0, modelA, "init_a");
        assertEquals(0, countEscapeHatches(v1Changes), "generate never produces sql/customChange");
        MigrationResult r1 = migrateGenerated();
        assertEquals(1, r1.getExecutedCount());
        assertTrue(tableExists("t_a"));

        // 2) generate V2: model A -> model B (addColumn + createIndex + createTable)
        List<DbChangeModel> v2Changes = generateArtifact(modelA, modelB, "a_to_b");
        List<String> v2Kinds = kindsOf(v2Changes);
        assertEquals(4, v2Kinds.size(), "v2 kinds " + v2Kinds);
        assertTrue(v2Kinds.contains(ChangeTypes.CREATE_TABLE));
        assertTrue(v2Kinds.contains(ChangeTypes.ADD_COLUMN));
        assertEquals(2, java.util.Collections.frequency(v2Kinds, ChangeTypes.CREATE_INDEX),
                "both new indexes are generated for the surviving table: " + v2Kinds);
        assertEquals(0, countEscapeHatches(v2Changes), "generate never produces sql/customChange");
        MigrationResult r2 = migrateGenerated();
        assertEquals(1, r2.getExecutedCount(), "the second file alone is executed");
        assertTrue(tableExists("t_b"));
        assertTrue(columnExists("t_a", "EMAIL"));

        // 3) independent projection of the migrated database
        OrmModel projection = projector.project(QS);
        assertTrue(diffProvider.getCalls() > callsBefore, "generate ran through the diff SPI");
        assertTrue(metaProvider.getColumnCalls() >= 3, "projection consumed ISchemaMetaProvider columns");
        assertTrue(metaProvider.getIndexCalls() >= 1, "projection consumed ISchemaMetaProvider indexes");

        // 4) out-of-scope aspects are not carried by the projection but ARE present on
        //    the final model; if they leaked into the comparison, step 5 could not be zero
        assertProjectionCarriesOnlyRecoverableAspects(projection);
        assertFinalModelCarriesOutOfScopeAspects(modelB);

        // 5) aspect-filtered re-diff: zero differences inside the comparison scope
        SchemaDiffResult drift = driftDiff(projection, modelB);
        assertTrue(drift.getChanges().isEmpty(),
                "zero drift inside the comparison scope, got " + describe(drift.getChanges()));
        assertTrue(drift.getDiagnostics().isEmpty(),
                "no rename/pairing diagnostics either: " + drift.getDiagnostics());
        assertTrue(drift.getUnsupportedChanges().isEmpty(),
                "no out-of-scope difference surfaced");

        // 6) stdSqlType (the D7 recoverable "类型") participates: asserted explicitly
        //    because the bundled columnTypes aspect cannot be scoped down
        assertProjectionTypesMatch(projection, modelB);

        // 7) the scope declaration itself is the register of what was compared
        assertTrue(SchemaDiffAspects.KNOWN_ASPECTS.containsAll(DRIFT_ASPECTS));
        assertFalse(DRIFT_ASPECTS.contains(SchemaDiffAspects.DEFAULTS));
        assertFalse(DRIFT_ASPECTS.contains(SchemaDiffAspects.UNIQUE_KEYS));
        assertFalse(DRIFT_ASPECTS.contains(SchemaDiffAspects.COLUMN_TYPES));
    }

    /** Drop negative (D7/F7): the generated dropColumn keeps the constraint guard visible. */
    @Test
    void testDropColumnArtifactKeepsGuardVisible() throws Exception {
        Path model0 = writeModel("model0.orm.xml", HEAD + ENTITY_BASE + TAIL);
        Path modelA = writeModel("model_a.orm.xml", HEAD + ENTITY_BASE + ENTITY_A_V1 + TAIL);
        Path modelB = writeModel("model_b.orm.xml", HEAD + ENTITY_BASE + ENTITY_A_V2 + ENTITY_B_V2 + TAIL);
        Path modelC = writeModel("model_c.orm.xml", HEAD + ENTITY_BASE + ENTITY_A_V1 + ENTITY_B_V2 + TAIL);

        generateArtifact(model0, modelA, "init_a");
        migrateGenerated();
        generateArtifact(modelA, modelB, "to_b");
        migrateGenerated();

        // model C deletes the email column: generate must contain dropColumn (+ dropIndex)
        List<DbChangeModel> v3Changes = generateArtifact(modelB, modelC, "drop_email");
        assertTrue(kindsOf(v3Changes).contains(ChangeTypes.DROP_COLUMN),
                "the artifact contains dropColumn, got " + kindsOf(v3Changes));
        DbChangeModel dropColumn = changeOf(v3Changes, ChangeTypes.DROP_COLUMN);
        assertEquals("EMAIL", ((DropColumnChange) dropColumn).getColumnName());

        // guard BEFORE the apply: the column exists, the drop is still needed
        GuardOutcome before = evaluateGuard(dropColumn);
        assertEquals(GuardResult.UNSATISFIED, before.getResult(),
                "an existing column still needs the drop: the guard refuses to assume");

        MigrationResult r3 = migrateGenerated();
        assertTrue(r3.isSuccess());
        assertFalse(columnExists("t_a", "EMAIL"), "the drop really executed");

        // guard AFTER the apply: a replayed drop is satisfied -> the drop never re-fires
        GuardOutcome after = evaluateGuard(dropColumn);
        assertEquals(GuardResult.SATISFIED, after.getResult(),
                "the applied drop is idempotent-by-guard: constraint preservation, not blind re-drop");

        // the closed loop still holds for the post-drop state
        OrmModel projection = projector.project(QS);
        SchemaDiffResult drift = driftDiff(projection, modelC);
        assertTrue(drift.getChanges().isEmpty(), describe(drift.getChanges()));
        assertTrue(drift.getDiagnostics().isEmpty());
    }

    /** Over-boundary negative: a unique-key change on a surviving table fails typed, no artifact. */
    @Test
    void testOverBoundaryUniqueKeyChangeFailsTypedWithoutArtifact() throws Exception {
        Path modelC = writeModel("model_c.orm.xml", HEAD + ENTITY_BASE + ENTITY_A_V1 + ENTITY_B_V2 + TAIL);
        Path modelD = writeModel("model_d.orm.xml",
                HEAD + ENTITY_BASE + ENTITY_A_V3_WITH_UK + ENTITY_B_V2 + TAIL);

        NopException rejected = assertThrows(NopException.class,
                () -> generateArtifact(modelC, modelD, "unique_key"));
        assertEquals(ERR_DB_MIGRATION_SCHEMA_DIFF_UNSUPPORTED_CHANGE.getErrorCode(),
                rejected.getErrorCode());

        // the fail policy leaves no half-product on disk
        String[] leftovers = artifactDir.toFile().list((dir, name) -> name.endsWith(".migration.xml"));
        assertNotNull(leftovers);
        assertEquals(0, leftovers.length,
                "no artifact for the rejected diff, found " + Arrays.toString(leftovers));
    }

    /**
     * Independence (D7): the projection is a function of the live database only.
     * Rewriting the migration file content does not change the projection and the
     * aspect-filtered re-diff stays zero.
     */
    @Test
    void testProjectionIsIndependentOfMigrationFileContent() throws Exception {
        Path model0 = writeModel("model0.orm.xml", HEAD + ENTITY_BASE + TAIL);
        Path modelA = writeModel("model_a.orm.xml", HEAD + ENTITY_BASE + ENTITY_A_V1 + TAIL);
        Path modelB = writeModel("model_b.orm.xml", HEAD + ENTITY_BASE + ENTITY_A_V2 + ENTITY_B_V2 + TAIL);

        generateArtifact(model0, modelA, "init_a");
        migrateGenerated();
        generateArtifact(modelA, modelB, "loop");
        migrateGenerated();
        String fingerprintBefore = fingerprint(projector.project(QS));

        // tamper: rewrite the migration file so a naive file-replay would build another schema
        byte[] original = Files.readAllBytes(lastArtifact);
        String tampered = new String(original, StandardCharsets.UTF_8)
                .replace("t_b", "t_should_not_exist");
        assertFalse(tampered.equals(new String(original, StandardCharsets.UTF_8)));
        Files.write(lastArtifact, tampered.getBytes(StandardCharsets.UTF_8));

        OrmModel afterTamper = projector.project(QS);
        assertEquals(fingerprintBefore, fingerprint(afterTamper),
                "the projection reads the database, not the migration files");

        SchemaDiffResult drift = driftDiff(afterTamper, modelB);
        assertTrue(drift.getChanges().isEmpty(), describe(drift.getChanges()));
        assertTrue(drift.getDiagnostics().isEmpty());
    }

    // ------------------------------------------------------------- helpers

    /**
     * The generate surface (D6 semantics, as assembled by the CLI command): SPI diff →
     * migration model → {@code V<ts>__generate.migration.xml} artifact on disk → strict
     * {@code migration.xdef} parse-back assertion. Returns the in-memory typed changes
     * for kind-level assertions.
     */
    private List<DbChangeModel> generateArtifact(Path fromOrm, Path toOrm, String description)
            throws Exception {
        OrmModel oldModel = loadModel(fromOrm);
        OrmModel newModel = loadModel(toOrm);
        SchemaDiffResult result = diffProvider.diff(oldModel, newModel,
                new SchemaDiffOptions(java.util.Collections.emptySet(),
                        SchemaDiffOptions.UnsupportedPolicy.FAIL));
        assertTrue(result.getUnsupportedChanges().isEmpty());

        String version = String.valueOf(++versionSeed);
        DbMigrationModel model = new DbMigrationModel();
        model.setVersion(version);
        model.setAuthor("generate");
        model.setDescription("generated " + description + "; human review required");
        model.setChangeset(new ArrayList<>(result.getChanges()));
        lastGeneratedModel = model;

        String xml = DslModelHelper.dslModelToXNode(XDEF, model).xml();
        lastArtifact = artifactDir.resolve("V" + version + "__generate.migration.xml");
        Files.write(lastArtifact, xml.getBytes(StandardCharsets.UTF_8));

        // strict parse-back through the same xdef chain the engine uses (D6):
        // the file is valid, the author marker survives, no change is lost
        Object parsed = new DslModelParser(XDEF).parseFromNode(
                XNodeParser.instance().parseFromResource(new FileResource(lastArtifact.toFile())));
        DbMigrationModel parsedModel = assertInstanceOf(DbMigrationModel.class, parsed);
        assertEquals(version, parsedModel.getVersion());
        assertEquals("generate", parsedModel.getAuthor());
        assertEquals(model.getChangeset().size(), parsedModel.getChangeset().size(),
                "the strict parse-back lost no change");
        return model.getChangeset();
    }

    /** The engine applies the latest generated migration (in-memory journey pattern). */
    private MigrationResult migrateGenerated() {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace(QS);
        context.setInstalledBy("drift-test");
        List<DbMigrationModel> migrations = new ArrayList<>();
        migrations.add(lastGeneratedModel);
        context.setMigrations(migrations);
        return new MigrationEngine().migrate(context);
    }

    private DbMigrationModel lastGeneratedModel;

    /** The drift check: the SAME provider, restricted to the recoverable aspect list. */
    private SchemaDiffResult driftDiff(OrmModel projection, Path finalModelFile) throws Exception {
        return diffProvider.diff(projection, loadModel(finalModelFile),
                new SchemaDiffOptions(DRIFT_ASPECTS, SchemaDiffOptions.UnsupportedPolicy.FAIL));
    }

    private GuardOutcome evaluateGuard(DbChangeModel change) {
        IMigrationChangeHandler handler = new MigrationEngine().getHandlerRegistry().get(change.getType());
        assertNotNull(handler, change.getType());
        return MigrationGuardEvaluator.evaluate(handler, change,
                new GuardEvaluationContext(jdbcTemplate, QS, "guard-probe", change.getId(), "any"));
    }

    private void assertProjectionCarriesOnlyRecoverableAspects(OrmModel projection) {
        for (OrmEntityModel entity : projection.getEntities()) {
            for (OrmColumnModel column : entity.getColumns()) {
                assertNull(column.getDefaultValue(), "the projection never carries default values");
                assertNull(column.getPrecision(), "the projection never carries precision");
                assertNull(column.getScale(), "the projection never carries scale");
                assertFalse(column.isPrimary(), "the projection never carries PK membership");
            }
        }
    }

    private void assertFinalModelCarriesOutOfScopeAspects(Path modelB) throws Exception {
        OrmModel model = loadModel(modelB);
        boolean sawPrimary = false;
        boolean sawDefault = false;
        boolean sawPrecision = false;
        for (OrmEntityModel entity : model.getEntities()) {
            for (OrmColumnModel column : entity.getColumns()) {
                sawPrimary |= column.isPrimary();
                sawDefault |= column.getDefaultValue() != null;
                sawPrecision |= column.getPrecision() != null;
            }
        }
        assertTrue(sawPrimary && sawDefault && sawPrecision,
                "the final model does carry out-of-scope aspects (default/precision/PK): "
                        + "the zero drift diff therefore proves they were not compared");
    }

    private void assertProjectionTypesMatch(OrmModel projection, Path finalModelFile) throws Exception {
        OrmModel model = loadModel(finalModelFile);
        TreeMap<String, OrmEntityModel> byTable = new TreeMap<>();
        for (OrmEntityModel entity : model.getEntities()) {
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
                assertNotNull(expected, "column " + projected.getTableName() + "." + column.getCode());
                assertEquals(expected.getStdSqlType(), column.getStdSqlType(),
                        "stdSqlType participates in the comparison (D7 recoverable aspect)");
            }
        }
    }

    private String fingerprint(OrmModel model) {
        StringBuilder text = new StringBuilder();
        TreeMap<String, OrmEntityModel> byTable = new TreeMap<>();
        for (OrmEntityModel entity : model.getEntities()) {
            byTable.put(entity.getTableName(), entity);
        }
        for (Map.Entry<String, OrmEntityModel> entry : byTable.entrySet()) {
            text.append(entry.getKey()).append(':');
            TreeMap<String, OrmColumnModel> byCode = new TreeMap<>();
            for (OrmColumnModel column : entry.getValue().getColumns()) {
                byCode.put(column.getCode(), column);
            }
            for (OrmColumnModel column : byCode.values()) {
                text.append(column.getCode()).append('/')
                        .append(column.getStdSqlType()).append('/')
                        .append(column.isMandatory()).append(';');
            }
            TreeMap<String, OrmIndexModel> byIndex = new TreeMap<>();
            List<OrmIndexModel> indexes = entry.getValue().getIndexes();
            if (indexes != null) {
                for (OrmIndexModel index : indexes) {
                    byIndex.put(index.getName(), index);
                }
            }
            for (OrmIndexModel index : byIndex.values()) {
                text.append(index.getName()).append('(').append(index.getUnique()).append(')');
                if (index.getColumns() != null) {
                    for (OrmIndexColumnModel col : index.getColumns()) {
                        text.append(col.getColumnCode()).append(',');
                    }
                }
                text.append(';');
            }
            text.append('\n');
        }
        return text.toString();
    }

    private Path writeModel(String fileName, String content) throws Exception {
        Path file = tempDir.resolve(fileName);
        Files.write(file, content.getBytes(StandardCharsets.UTF_8));
        return file;
    }

    private OrmModel loadModel(Path file) {
        return (OrmModel) DslModelHelper.loadDslModel(new FileResource(file.toFile()));
    }

    private static List<String> kindsOf(List<DbChangeModel> changes) {
        List<String> kinds = new ArrayList<>();
        for (DbChangeModel change : changes) {
            kinds.add(change.getType());
        }
        return kinds;
    }

    private static int countEscapeHatches(List<DbChangeModel> changes) {
        int count = 0;
        for (DbChangeModel change : changes) {
            if (change instanceof SqlChange || change instanceof CustomChange) {
                count++;
            }
        }
        return count;
    }

    private static DbChangeModel changeOf(List<DbChangeModel> changes, String type) {
        for (DbChangeModel change : changes) {
            if (type.equals(change.getType())) {
                return change;
            }
        }
        return null;
    }

    private static String describe(List<DbChangeModel> changes) {
        return "unexpected changes " + kindsOf(changes);
    }


    private boolean columnExists(String tableName, String columnName) {
        return jdbcTemplate.executeQuery(SQL.begin().querySpace(QS)
                        .sql("SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_NAME = '"
                                + tableName.toUpperCase() + "' AND COLUMN_NAME = '"
                                + columnName.toUpperCase() + "'").end(),
                (IDataSet dataSet) -> {
                    for (IDataRow row : dataSet) {
                        if (row.getInt(0) > 0) {
                            return true;
                        }
                    }
                    return false;
                });
    }
}
