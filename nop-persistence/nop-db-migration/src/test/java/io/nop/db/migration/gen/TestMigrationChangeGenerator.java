package io.nop.db.migration.gen;

import io.nop.core.initialize.CoreInitialization;
import io.nop.core.lang.xml.XNode;
import io.nop.core.lang.xml.parse.XNodeParser;
import io.nop.core.resource.impl.FileResource;
import io.nop.db.migration.model.AlterColumnChange;
import io.nop.db.migration.model.AddColumnChange;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.DropColumnChange;
import io.nop.db.migration.model.RenameColumnChange;
import io.nop.xlang.xdsl.DslModelHelper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * e2e test for MigrationChangeGenerator: rename pair, pure add/drop,
 * pseudo-rename via propId change (falls back to add/drop), mid-entity
 * insertion (entity gate -> zero renames), new table -> createTable, and the
 * migration.xml round trip through the xdef parser.
 */
public class TestMigrationChangeGenerator {

    @TempDir
    Path tempDir;

    private static final String OLD_ORM = String.join("\n",
        "<?xml version=\"1.0\" encoding=\"UTF-8\" ?>",
        "<orm x:schema=\"/nop/schema/orm/orm.xdef\" xmlns:x=\"/nop/schema/xdsl.xdef\">",
        "  <entities>",
        "    <entity name=\"demo.Order\" tableName=\"gen_order\">",
        "      <columns>",
        "        <column name=\"id\" code=\"ID\" propId=\"1\" stdSqlType=\"VARCHAR\" precision=\"36\" mandatory=\"true\" primary=\"true\"/>",
        "        <column name=\"docStatus\" code=\"DOC_STATUS\" propId=\"2\" stdSqlType=\"INTEGER\"/>",
        "        <column name=\"amount\" code=\"AMOUNT\" propId=\"3\" stdSqlType=\"DOUBLE\"/>",
        "        <column name=\"typed\" code=\"TYPED\" propId=\"4\" stdSqlType=\"VARCHAR\" precision=\"100\"/>",
        "      </columns>",
        "    </entity>",
        "    <entity name=\"demo.Insert\" tableName=\"gen_insert\">",
        "      <columns>",
        "        <column name=\"id\" code=\"ID\" propId=\"1\" stdSqlType=\"VARCHAR\" precision=\"36\" mandatory=\"true\" primary=\"true\"/>",
        "        <column name=\"docStatus\" code=\"DOC_STATUS\" propId=\"2\" stdSqlType=\"INTEGER\"/>",
        "      </columns>",
        "    </entity>",
        "    <entity name=\"demo.Flag\" tableName=\"gen_flag\">",
        "      <columns>",
        "        <column name=\"id\" code=\"ID\" propId=\"1\" stdSqlType=\"VARCHAR\" precision=\"36\" mandatory=\"true\" primary=\"true\"/>",
        "        <column name=\"oldExtra\" code=\"OLD_EXTRA\" propId=\"2\" stdSqlType=\"VARCHAR\" precision=\"50\"/>",
        "      </columns>",
        "    </entity>",
        "    <entity name=\"demo.Gone\" tableName=\"gen_gone\">",
        "      <columns>",
        "        <column name=\"id\" code=\"ID\" propId=\"1\" stdSqlType=\"VARCHAR\" precision=\"36\" mandatory=\"true\" primary=\"true\"/>",
        "      </columns>",
        "    </entity>",
        "  </entities>",
        "</orm>");

    private static final String NEW_ORM = String.join("\n",
        "<?xml version=\"1.0\" encoding=\"UTF-8\" ?>",
        "<orm x:schema=\"/nop/schema/orm/orm.xdef\" xmlns:x=\"/nop/schema/xdsl.xdef\">",
        "  <entities>",
        "    <entity name=\"demo.Order\" tableName=\"gen_order\">",
        "      <columns>",
        "        <column name=\"id\" code=\"ID\" propId=\"1\" stdSqlType=\"VARCHAR\" precision=\"36\" mandatory=\"true\" primary=\"true\"/>",
        "        <column name=\"orderStatus\" code=\"ORDER_STATUS\" propId=\"2\" stdSqlType=\"INTEGER\"/>",
        "        <column name=\"amount\" code=\"AMOUNT\" propId=\"3\" stdSqlType=\"DOUBLE\"/>",
        "        <column name=\"typed\" code=\"TYPED\" propId=\"4\" stdSqlType=\"VARCHAR\" precision=\"500\"/>",
        "      </columns>",
        "    </entity>",
        "    <entity name=\"demo.Insert\" tableName=\"gen_insert\">",
        "      <columns>",
        "        <column name=\"id\" code=\"ID\" propId=\"1\" stdSqlType=\"VARCHAR\" precision=\"36\" mandatory=\"true\" primary=\"true\"/>",
        "        <column name=\"handlerId\" code=\"HANDLER_ID\" propId=\"2\" stdSqlType=\"INTEGER\"/>",
        "        <column name=\"docStatus\" code=\"DOC_STATUS\" propId=\"3\" stdSqlType=\"INTEGER\"/>",
        "      </columns>",
        "    </entity>",
        "    <entity name=\"demo.Flag\" tableName=\"gen_flag\">",
        "      <columns>",
        "        <column name=\"id\" code=\"ID\" propId=\"1\" stdSqlType=\"VARCHAR\" precision=\"36\" mandatory=\"true\" primary=\"true\"/>",
        "      </columns>",
        "    </entity>",
        "    <entity name=\"demo.New\" tableName=\"gen_new\">",
        "      <columns>",
        "        <column name=\"id\" code=\"ID\" propId=\"1\" stdSqlType=\"VARCHAR\" precision=\"36\" mandatory=\"true\" primary=\"true\"/>",
        "      </columns>",
        "    </entity>",
        "  </entities>",
        "</orm>");

    @BeforeAll
    public static void init() {
        CoreInitialization.initialize();
    }

    @AfterAll
    public static void destroy() {
        CoreInitialization.destroy();
    }

    private MigrationGenerationResult generate() throws Exception {
        Path oldFile = tempDir.resolve("old.orm.xml");
        Path newFile = tempDir.resolve("new.orm.xml");
        Files.write(oldFile, OLD_ORM.getBytes(StandardCharsets.UTF_8));
        Files.write(newFile, NEW_ORM.getBytes(StandardCharsets.UTF_8));

        MigrationChangeGenerator generator = new MigrationChangeGenerator();
        return generator.generate(generator.loadOrmModel(oldFile.toFile()),
            generator.loadOrmModel(newFile.toFile()));
    }

    @Test
    void testGenerateEntries() throws Exception {
        MigrationGenerationResult result = generate();
        List<DbChangeModel> changes = result.getChanges();

        RenameColumnChange rename = find(changes, "gen-rename-column-gen_order-DOC_STATUS-to-ORDER_STATUS",
            RenameColumnChange.class);
        assertEquals("gen_order", rename.getTableName());
        assertEquals("DOC_STATUS", rename.getColumnName());
        assertEquals("ORDER_STATUS", rename.getNewColumnName());

        // drop with propId removal: entity gate blocks, falls back to drop
        DropColumnChange drop = find(changes, "gen-drop-column-gen_flag-OLD_EXTRA", DropColumnChange.class);
        assertEquals("OLD_EXTRA", drop.getColumnName());
        // column addition renumbers parser-assigned propIds -> entity gate
        // blocks pairing, HANDLER_ID falls back to add (covered by gen_insert)
        AddColumnChange add = find(changes, "gen-add-column-gen_insert-HANDLER_ID", AddColumnChange.class);
        assertEquals("gen_insert", add.getTableName());

        // same-code precision growth -> alter
        AlterColumnChange alter = find(changes, "gen-alter-column-gen_order-TYPED", AlterColumnChange.class);
        assertEquals(500, alter.getNewSize());

        // mid-entity insertion: entity gate -> zero renames for gen_insert,
        // HANDLER_ID falls back to add
        for (DbChangeModel change : changes) {
            assertTrue(!(change instanceof RenameColumnChange)
                    || !change.getId().startsWith("gen-rename-column-gen_insert"),
                "gen_insert must produce zero renames after mid-entity insertion");
        }
        assertNotNull(findOrNull(changes, "gen-add-column-gen_insert-HANDLER_ID"));
        assertTrue(result.getReport().stream().anyMatch(line -> line.startsWith("gen_insert:")
            && line.contains("propIdSetChanged")));

        // table level
        assertNotNull(findOrNull(changes, "gen-create-table-gen_new"));
        assertNotNull(findOrNull(changes, "gen-drop-table-gen_gone"));
    }

    @Test
    void testMigrationXmlRoundTrip() throws Exception {
        MigrationGenerationResult result = generate();
        MigrationChangeGenerator generator = new MigrationChangeGenerator();
        String xml = generator.toMigrationXml(result, "1.0.1");
        assertTrue(xml.contains("renameColumn"));

        java.nio.file.Path xmlPath = java.nio.file.Files.createTempFile("gen-migration", ".migration.xml");
        java.nio.file.Files.write(xmlPath, xml.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        XNode node = XNodeParser.instance().parseFromResource(
            new io.nop.core.resource.impl.FileResource(xmlPath.toFile()));
        assertNotNull(node);
        Object model = new io.nop.xlang.xdsl.DslModelParser("/nop/schema/db-migration/migration.xdef")
            .parseFromNode(node);
        assertTrue(model instanceof DbMigrationModel);
        assertEquals(result.getChanges().size(), ((DbMigrationModel) model).getChangeset().size());
    }

    private <T extends DbChangeModel> T find(List<DbChangeModel> changes, String id, Class<T> clazz) {
        T value = findOrNull(changes, id);
        assertNotNull(value, "missing change " + id);
        return clazz.cast(value);
    }

    @SuppressWarnings("unchecked")
    private <T extends DbChangeModel> T findOrNull(List<DbChangeModel> changes, String id) {
        for (DbChangeModel change : changes) {
            if (change.getId().equals(id)) {
                return (T) change;
            }
        }
        return null;
    }
}
