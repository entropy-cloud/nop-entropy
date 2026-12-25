package io.nop.db.migration.diff;

import io.nop.api.core.exceptions.NopException;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.resource.impl.FileResource;
import io.nop.db.migration.api.SchemaDiffAspects;
import io.nop.db.migration.api.SchemaDiffOptions;
import io.nop.db.migration.api.SchemaDiffResult;
import io.nop.db.migration.model.AddColumnChange;
import io.nop.db.migration.model.AlterColumnChange;
import io.nop.db.migration.model.CreateIndexChange;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DropColumnChange;
import io.nop.db.migration.model.DropIndexChange;
import io.nop.db.migration.model.DropTableChange;
import io.nop.db.migration.model.RenameColumnChange;
import io.nop.db.migration.model.SqlChange;
import io.nop.db.migration.model.CustomChange;
import io.nop.orm.model.OrmModel;
import io.nop.xlang.xdsl.DslModelHelper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SCHEMA_DIFF_INPUT_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SCHEMA_DIFF_TABLE_RENAME;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SCHEMA_DIFF_UNSUPPORTED_CHANGE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Semantic diff tests for {@link DefaultSchemaDiffProvider}: one positive case per
 * automatic change kind, column rename positive + undecidable negative, table rename
 * UNSUPPORTED_TABLE_RENAME negative (D9, no drop+create), unsupported fail/report both
 * paths, querySpace mismatch negative, and aspect-filter scoping (plan 2681 Phase 2).
 */
public class TestDefaultSchemaDiffProvider {

    @TempDir
    Path tempDir;

    @BeforeAll
    public static void init() {
        CoreInitialization.initialize();
    }

    @AfterAll
    public static void destroy() {
        CoreInitialization.destroy();
    }

    private static final String HEAD =
        "<?xml version=\"1.0\" encoding=\"UTF-8\" ?>\n"
            + "<orm x:schema=\"/nop/schema/orm/orm.xdef\" xmlns:x=\"/nop/schema/xdsl.xdef\">\n";
    private static final String TAIL = "</orm>";

    private static String entity(String tableName, String columns) {
        return "    <entity name=\"demo." + tableName + "\" tableName=\"" + tableName + "\">\n"
            + "      <columns>\n" + columns + "      </columns>\n"
            + "    </entity>\n";
    }

    private static String col(String code, String propId, String type, String extra) {
        return "        <column name=\"" + code.toLowerCase().replace("_", "") + "\" code=\"" + code
            + "\" propId=\"" + propId + "\" stdSqlType=\"" + type + "\" " + extra + "/>\n";
    }

    private SchemaDiffResult diffOf(String oldOrmBody, String newOrmBody, SchemaDiffOptions options)
            throws Exception {
        OrmModel oldModel = load(oldOrmBody, "old.orm.xml");
        OrmModel newModel = load(newOrmBody, "new.orm.xml");
        return new DefaultSchemaDiffProvider().diff(oldModel, newModel, options);
    }

    private OrmModel load(String body, String fileName) throws Exception {
        Path file = tempDir.resolve(System.nanoTime() + "-" + fileName);
        Files.write(file, (HEAD + "<entities>\n" + body + "</entities>\n" + TAIL)
            .getBytes(StandardCharsets.UTF_8));
        return (OrmModel) DslModelHelper.loadDslModel(new FileResource(file.toFile()));
    }

    // ---------------------------------------------------------------- positives

    @Test
    public void testCreateTablePositive() throws Exception {
        SchemaDiffResult result = diffOf(
            entity("t_old", col("ID", "1", "VARCHAR", "precision=\"36\" mandatory=\"true\" primary=\"true\"")),
            entity("t_old", col("ID", "1", "VARCHAR", "precision=\"36\" mandatory=\"true\" primary=\"true\""))
                + entity("t_new", col("ID", "1", "VARCHAR", "precision=\"36\" mandatory=\"true\" primary=\"true\"")),
            SchemaDiffOptions.defaultOptions());

        assertEquals(1, result.getChanges().size());
        CreateTableChange change = (CreateTableChange) result.getChanges().get(0);
        assertEquals("t_new", change.getName());
        assertEquals(1, change.getColumns().size());
        assertNotNull(change.getColumns().get(0).getType());
    }

    @Test
    public void testCreateTableEmbedsInlineUniqueKey() throws Exception {
        String entity = "    <entity name=\"demo.T\" tableName=\"t_new\">\n"
            + "      <columns>\n"
            + "        <column name=\"id\" code=\"ID\" propId=\"1\" stdSqlType=\"VARCHAR\" precision=\"36\" mandatory=\"true\" primary=\"true\"/>\n"
            + "        <column name=\"email\" code=\"EMAIL\" propId=\"2\" stdSqlType=\"VARCHAR\" precision=\"100\"/>\n"
            + "      </columns>\n"
            + "      <unique-keys>\n"
            + "        <unique-key name=\"uk_email\" columns=\"email\" constraint=\"uk_t_new_email\"/>\n"
            + "      </unique-keys>\n"
            + "    </entity>\n";
        SchemaDiffResult result = diffOf(
            entity("t_old", col("ID", "1", "VARCHAR", "precision=\"36\" mandatory=\"true\" primary=\"true\"")),
            entity, SchemaDiffOptions.defaultOptions());

        CreateTableChange change = (CreateTableChange) result.getChanges().get(0);
        assertNotNull(change.getUniqueConstraint());
        assertEquals("uk_t_new_email", change.getUniqueConstraint().getName());
        assertEquals(Collections.singleton("EMAIL"), change.getUniqueConstraint().getColumnNames());
    }

    @Test
    public void testDropTablePositive() throws Exception {
        SchemaDiffResult result = diffOf(
            entity("t_old", col("ID", "1", "VARCHAR", "precision=\"36\" mandatory=\"true\" primary=\"true\""))
                + entity("t_gone", col("ID", "1", "VARCHAR", "precision=\"36\" mandatory=\"true\" primary=\"true\"")),
            entity("t_old", col("ID", "1", "VARCHAR", "precision=\"36\" mandatory=\"true\" primary=\"true\"")),
            SchemaDiffOptions.defaultOptions());

        assertEquals(1, result.getChanges().size());
        DropTableChange change = (DropTableChange) result.getChanges().get(0);
        assertEquals("t_gone", change.getName());
    }

    @Test
    public void testAddColumnPositive() throws Exception {
        String oldCols = col("ID", "1", "VARCHAR", "precision=\"36\" mandatory=\"true\" primary=\"true\"");
        String newCols = oldCols + col("EXTRA", "3", "VARCHAR", "precision=\"50\"");
        SchemaDiffResult result = diffOf(entity("t", oldCols), entity("t", newCols),
            SchemaDiffOptions.defaultOptions());

        assertEquals(1, result.getChanges().size());
        AddColumnChange change = (AddColumnChange) result.getChanges().get(0);
        assertEquals("t", change.getTableName());
        assertEquals("EXTRA", change.getColumns().get(0).getName());
    }

    @Test
    public void testDropColumnPositive() throws Exception {
        String oldCols = col("ID", "1", "VARCHAR", "precision=\"36\" mandatory=\"true\" primary=\"true\"")
            + col("OLD", "2", "VARCHAR", "precision=\"10\"");
        String newCols = col("ID", "1", "VARCHAR", "precision=\"36\" mandatory=\"true\" primary=\"true\"");
        SchemaDiffResult result = diffOf(entity("t", oldCols), entity("t", newCols),
            SchemaDiffOptions.defaultOptions());

        assertEquals(1, result.getChanges().size());
        DropColumnChange change = (DropColumnChange) result.getChanges().get(0);
        assertEquals("OLD", change.getColumnName());
    }

    @Test
    public void testAlterColumnPositive() throws Exception {
        String oldCols = col("ID", "1", "VARCHAR", "precision=\"36\" mandatory=\"true\" primary=\"true\"")
            + col("AMOUNT", "2", "DOUBLE", "");
        String newCols = col("ID", "1", "VARCHAR", "precision=\"36\" mandatory=\"true\" primary=\"true\"")
            + col("AMOUNT", "2", "DOUBLE", "mandatory=\"true\"");
        SchemaDiffResult result = diffOf(entity("t", oldCols), entity("t", newCols),
            SchemaDiffOptions.defaultOptions());

        assertEquals(1, result.getChanges().size());
        AlterColumnChange change = (AlterColumnChange) result.getChanges().get(0);
        assertEquals(Boolean.FALSE, change.getNewNullable());
    }

    @Test
    public void testAlterColumnTypeChangeCarriesDefinition() throws Exception {
        String oldCols = col("ID", "1", "VARCHAR", "precision=\"36\" mandatory=\"true\" primary=\"true\"")
            + col("TYPED", "2", "VARCHAR", "precision=\"100\"");
        String newCols = col("ID", "1", "VARCHAR", "precision=\"36\" mandatory=\"true\" primary=\"true\"")
            + col("TYPED", "2", "VARCHAR", "precision=\"500\"");
        SchemaDiffResult result = diffOf(entity("t", oldCols), entity("t", newCols),
            SchemaDiffOptions.defaultOptions());

        AlterColumnChange change = (AlterColumnChange) result.getChanges().get(0);
        assertEquals(500, change.getNewSize());
    }

    @Test
    public void testRenameColumnPositive() throws Exception {
        String oldCols = col("ID", "1", "VARCHAR", "precision=\"36\" mandatory=\"true\" primary=\"true\"")
            + col("DOC_STATUS", "2", "INTEGER", "");
        String newCols = col("ID", "1", "VARCHAR", "precision=\"36\" mandatory=\"true\" primary=\"true\"")
            + col("ORDER_STATUS", "2", "INTEGER", "");
        SchemaDiffResult result = diffOf(entity("t", oldCols), entity("t", newCols),
            SchemaDiffOptions.defaultOptions());

        assertEquals(1, result.getChanges().size());
        RenameColumnChange change = (RenameColumnChange) result.getChanges().get(0);
        assertEquals("DOC_STATUS", change.getColumnName());
        assertEquals("ORDER_STATUS", change.getNewColumnName());
    }

    @Test
    public void testUndecidableRenameFallsBackToAddDropWithDiagnostics() throws Exception {
        // propId renumbering disables pairing: the new name falls back to add+drop
        // and the propIdSetChanged flag must surface as a diagnostic (never silent)
        String oldCols = col("ID", "1", "VARCHAR", "precision=\"36\" mandatory=\"true\" primary=\"true\"")
            + col("OLD", "2", "VARCHAR", "precision=\"10\"");
        String newCols = col("ID", "1", "VARCHAR", "precision=\"36\" mandatory=\"true\" primary=\"true\"")
            + col("NEW", "5", "VARCHAR", "precision=\"10\"");
        SchemaDiffResult result = diffOf(entity("t", oldCols), entity("t", newCols),
            SchemaDiffOptions.defaultOptions());

        List<String> kinds = changeClassNames(result.getChanges());
        assertTrue(kinds.contains("AddColumnChange"));
        assertTrue(kinds.contains("DropColumnChange"));
        assertFalse(kinds.contains("RenameColumnChange"));
        assertTrue(result.getDiagnostics().stream()
            .anyMatch(d -> d.contains("propIdSetChanged")));
    }

    @Test
    public void testCreateIndexPositive() throws Exception {
        String oldEntity = entity("t", col("ID", "1", "VARCHAR", "precision=\"36\" mandatory=\"true\" primary=\"true\""));
        String newEntity = "    <entity name=\"demo.T\" tableName=\"t\">\n"
            + "      <columns>\n"
            + "        <column name=\"id\" code=\"ID\" propId=\"1\" stdSqlType=\"VARCHAR\" precision=\"36\" mandatory=\"true\" primary=\"true\"/>\n"
            + "        <column name=\"code\" code=\"CODE\" propId=\"2\" stdSqlType=\"VARCHAR\" precision=\"20\"/>\n"
            + "      </columns>\n"
            + "      <indexes>\n"
            + "        <index name=\"idx_t_code\" unique=\"false\">\n"
            + "          <column name=\"code\"/>\n"
            + "        </index>\n"
            + "      </indexes>\n"
            + "    </entity>\n";
        SchemaDiffResult result = diffOf(oldEntity, newEntity, SchemaDiffOptions.defaultOptions());

        // the index column CODE is also a new column: addColumn + createIndex
        assertEquals(2, result.getChanges().size());
        CreateIndexChange change = (CreateIndexChange) changeOfClass(result.getChanges(), CreateIndexChange.class);
        assertEquals("idx_t_code", change.getName());
        assertEquals("t", change.getTableName());
        assertFalse(change.isUnique());
        assertEquals(Collections.singleton("CODE"), change.getColumnNames());
    }

    @Test
    public void testDropIndexPositive() throws Exception {
        String oldEntity = "    <entity name=\"demo.T\" tableName=\"t\">\n"
            + "      <columns>\n"
            + "        <column name=\"id\" code=\"ID\" propId=\"1\" stdSqlType=\"VARCHAR\" precision=\"36\" mandatory=\"true\" primary=\"true\"/>\n"
            + "        <column name=\"code\" code=\"CODE\" propId=\"2\" stdSqlType=\"VARCHAR\" precision=\"20\"/>\n"
            + "      </columns>\n"
            + "      <indexes>\n"
            + "        <index name=\"idx_t_code\" unique=\"false\">\n"
            + "          <column name=\"code\"/>\n"
            + "        </index>\n"
            + "      </indexes>\n"
            + "    </entity>\n";
        String newEntity = entity("t",
            col("ID", "1", "VARCHAR", "precision=\"36\" mandatory=\"true\" primary=\"true\"")
                + col("CODE", "2", "VARCHAR", "precision=\"20\""));
        SchemaDiffResult result = diffOf(oldEntity, newEntity, SchemaDiffOptions.defaultOptions());

        assertEquals(1, result.getChanges().size());
        DropIndexChange change = (DropIndexChange) result.getChanges().get(0);
        assertEquals("idx_t_code", change.getName());
    }

    @Test
    public void testUniqueKeyChangeOnSurvivingTableIsUnsupported() throws Exception {
        String oldCols = col("ID", "1", "VARCHAR", "precision=\"36\" mandatory=\"true\" primary=\"true\"")
            + col("EMAIL", "2", "VARCHAR", "precision=\"100\"");
        String oldEntity = "    <entity name=\"demo.T\" tableName=\"t\">\n"
            + "      <columns>\n"
            + "        <column name=\"id\" code=\"ID\" propId=\"1\" stdSqlType=\"VARCHAR\" precision=\"36\" mandatory=\"true\" primary=\"true\"/>\n"
            + "        <column name=\"email\" code=\"EMAIL\" propId=\"2\" stdSqlType=\"VARCHAR\" precision=\"100\"/>\n"
            + "      </columns>\n"
            + "    </entity>\n";
        String newEntity = "    <entity name=\"demo.T\" tableName=\"t\">\n"
            + "      <columns>\n"
            + "        <column name=\"id\" code=\"ID\" propId=\"1\" stdSqlType=\"VARCHAR\" precision=\"36\" mandatory=\"true\" primary=\"true\"/>\n"
            + "        <column name=\"email\" code=\"EMAIL\" propId=\"2\" stdSqlType=\"VARCHAR\" precision=\"100\"/>\n"
            + "      </columns>\n"
            + "      <unique-keys>\n"
            + "        <unique-key name=\"uk_email\" columns=\"email\"/>\n"
            + "      </unique-keys>\n"
            + "    </entity>\n";

        // fail policy (default): typed rejection, no changes
        NopException fail = capture(() -> diffOf(oldEntity, newEntity,
            SchemaDiffOptions.defaultOptions()));
        assertNotNull(fail);
        assertEquals(ERR_DB_MIGRATION_SCHEMA_DIFF_UNSUPPORTED_CHANGE.getErrorCode(), fail.getErrorCode());
        assertEquals("uniqueKey", fail.getParams().get("changeKind"));

        // report policy: explicit unsupported entry, no silent drop
        SchemaDiffResult reported = diffOf(oldEntity, newEntity, new SchemaDiffOptions(
            Collections.emptySet(), SchemaDiffOptions.UnsupportedPolicy.REPORT));
        assertEquals(0, reported.getChanges().size());
        assertEquals(1, reported.getUnsupportedChanges().size());
        assertEquals("uniqueKey", reported.getUnsupportedChanges().get(0).getChangeKind());
        assertEquals("t", reported.getUnsupportedChanges().get(0).getOldName());
    }

    // ---------------------------------------------------------------- D9 rename

    @Test
    public void testTableRenameIsTypedRejectionWithoutDropCreate() throws Exception {
        String cols = col("ID", "1", "VARCHAR", "precision=\"36\" mandatory=\"true\" primary=\"true\"")
            + col("STATUS", "2", "INTEGER", "");
        NopException fail = capture(() -> throwOrDiff(cols));
        assertNotNull(fail);
        assertEquals(ERR_DB_MIGRATION_SCHEMA_DIFF_TABLE_RENAME.getErrorCode(), fail.getErrorCode());
        assertEquals("t_old", fail.getParams().get("oldTableName"));
        assertEquals("t_new", fail.getParams().get("newTableName"));
    }

    private String throwOrDiff(String cols) throws Exception {
        SchemaDiffResult r = diffOf(entity("t_old", cols), entity("t_new", cols),
            SchemaDiffOptions.defaultOptions());
        throw new AssertionError("expected typed failure, got " + r.getChanges());
    }

    // ---------------------------------------------------------------- input validation

    @Test
    public void testQuerySpaceMismatchFailsTyped() throws Exception {
        String cols = col("ID", "1", "VARCHAR", "precision=\"36\" mandatory=\"true\" primary=\"true\"");
        String oldBody = "    <entity name=\"demo.T\" tableName=\"t\" querySpace=\"q1\">\n"
            + "      <columns>\n" + cols + "      </columns>\n    </entity>\n";
        String newBody = "    <entity name=\"demo.T\" tableName=\"t\" querySpace=\"q2\">\n"
            + "      <columns>\n" + cols + "      </columns>\n    </entity>\n";
        NopException fail = capture(() -> diffOf(oldBody, newBody, SchemaDiffOptions.defaultOptions()));
        assertNotNull(fail);
        assertEquals(ERR_DB_MIGRATION_SCHEMA_DIFF_INPUT_INVALID.getErrorCode(), fail.getErrorCode());
        assertTrue(String.valueOf(fail.getParams().get("detail")).contains("querySpace"));
    }

    @Test
    public void testUnknownAspectFailsTyped() throws Exception {
        String cols = col("ID", "1", "VARCHAR", "precision=\"36\" mandatory=\"true\" primary=\"true\"");
        String newBody = entity("t", cols + col("EXTRA", "3", "VARCHAR", "precision=\"10\""));
        NopException fail = capture(() -> diffOf(entity("t", cols), newBody,
            new SchemaDiffOptions(Collections.singleton("nope"), null)));
        assertNotNull(fail);
        assertEquals(ERR_DB_MIGRATION_SCHEMA_DIFF_INPUT_INVALID.getErrorCode(), fail.getErrorCode());
        assertTrue(String.valueOf(fail.getParams().get("detail")).contains("nope"));
    }

    // ---------------------------------------------------------------- aspect filter

    @Test
    public void testAspectFilterLimitsComparisonScope() throws Exception {
        String oldCols = col("ID", "1", "VARCHAR", "precision=\"36\" mandatory=\"true\" primary=\"true\"")
            + col("TYPED", "2", "VARCHAR", "precision=\"100\"");
        String newCols = col("ID", "1", "VARCHAR", "precision=\"36\" mandatory=\"true\" primary=\"true\"")
            + col("TYPED", "2", "VARCHAR", "precision=\"500\"");
        String oldBody = entity("t", oldCols) + entity("t_gone", col("ID", "1", "VARCHAR",
            "precision=\"36\" mandatory=\"true\" primary=\"true\""));

        // only columns+columnTypes aspects: table-level drop is out of scope,
        // the precision change is in scope
        SchemaDiffResult columnsOnly = diffOf(oldBody, entity("t", newCols),
            new SchemaDiffOptions(Set.of(SchemaDiffAspects.COLUMNS, SchemaDiffAspects.COLUMN_TYPES), null));
        List<String> kinds = changeClassNames(columnsOnly.getChanges());
        assertEquals(1, kinds.size());
        assertEquals("AlterColumnChange", kinds.get(0));

        // only tables aspect: column change is out of scope, dropTable is in scope
        SchemaDiffResult tablesOnly = diffOf(oldBody, entity("t", newCols),
            new SchemaDiffOptions(Collections.singleton(SchemaDiffAspects.TABLES), null));
        List<String> tableKinds = changeClassNames(tablesOnly.getChanges());
        assertEquals(1, tableKinds.size());
        assertEquals("DropTableChange", tableKinds.get(0));
    }

    @Test
    public void testNoEscapeHatchChangesEverProduced() throws Exception {
        // a model pair with many kinds of differences must still never carry
        // sql / customChange changes (hard constraint of plan 2681)
        String oldCols = col("ID", "1", "VARCHAR", "precision=\"36\" mandatory=\"true\" primary=\"true\"")
            + col("OLD", "2", "VARCHAR", "precision=\"10\"");
        String newCols = col("ID", "1", "VARCHAR", "precision=\"36\" mandatory=\"true\" primary=\"true\"")
            + col("NEW", "2", "INTEGER", "") + col("EXTRA", "3", "DOUBLE", "");
        SchemaDiffResult result = diffOf(entity("t", oldCols) + entity("t_gone", oldCols),
            entity("t", newCols) + entity("t_new", newCols),
            new SchemaDiffOptions(Collections.emptySet(), SchemaDiffOptions.UnsupportedPolicy.REPORT));

        for (DbChangeModel change : result.getChanges()) {
            assertFalse(change instanceof SqlChange);
            assertFalse(change instanceof CustomChange);
        }
    }

    // ---------------------------------------------------------------- helpers

    private static List<String> changeClassNames(List<DbChangeModel> changes) {
        List<String> names = new java.util.ArrayList<>();
        for (DbChangeModel change : changes) {
            names.add(change.getClass().getSimpleName());
        }
        return names;
    }

    private static DbChangeModel changeOfClass(List<DbChangeModel> changes, Class<?> type) {
        for (DbChangeModel change : changes) {
            if (type.isInstance(change)) {
                return change;
            }
        }
        return null;
    }

    private io.nop.api.core.exceptions.NopException capture(Runnable2 action) throws Exception {
        try {
            action.run();
            return null;
        } catch (io.nop.api.core.exceptions.NopException e) {
            return e;
        }
    }

    private interface Runnable2 {
        void run() throws Exception;
    }
}
