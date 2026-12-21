package io.nop.cli.commands;

import io.nop.core.initialize.CoreInitialization;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class TestCliGenMigrationCommand {

    private static final String OLD_ORM = String.join("\n",
        "<?xml version=\"1.0\" encoding=\"UTF-8\" ?>",
        "<orm x:schema=\"/nop/schema/orm/orm.xdef\" xmlns:x=\"/nop/schema/xdsl.xdef\">",
        "  <entities>",
        "    <entity name=\"demo.Item\" tableName=\"cli_item\">",
        "      <columns>",
        "        <column name=\"id\" code=\"ID\" propId=\"1\" stdSqlType=\"VARCHAR\" precision=\"36\" mandatory=\"true\" primary=\"true\"/>",
        "        <column name=\"itemName\" code=\"ITEM_NAME\" propId=\"2\" stdSqlType=\"VARCHAR\" precision=\"100\"/>",
        "      </columns>",
        "    </entity>",
        "  </entities>",
        "</orm>");

    private static final String NEW_ORM = String.join("\n",
        "<?xml version=\"1.0\" encoding=\"UTF-8\" ?>",
        "<orm x:schema=\"/nop/schema/orm/orm.xdef\" xmlns:x=\"/nop/schema/xdsl.xdef\">",
        "  <entities>",
        "    <entity name=\"demo.Item\" tableName=\"cli_item\">",
        "      <columns>",
        "        <column name=\"id\" code=\"ID\" propId=\"1\" stdSqlType=\"VARCHAR\" precision=\"36\" mandatory=\"true\" primary=\"true\"/>",
        "        <column name=\"name\" code=\"NAME\" propId=\"2\" stdSqlType=\"VARCHAR\" precision=\"100\"/>",
        "      </columns>",
        "    </entity>",
        "  </entities>",
        "</orm>");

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

    private Path writeModel(String name, String content) throws Exception {
        Path file = tempDir.resolve(name);
        Files.write(file, content.getBytes(StandardCharsets.UTF_8));
        return file;
    }

    @Test
    void testRegisteredInMainCommand() {
        CommandLine commandLine = new CommandLine(new MainCommand());
        assertNotNull(commandLine.getSubcommands().get("gen-migration"),
            "gen-migration must be discoverable as a nop-cli subcommand");
    }

    @Test
    void testMissingRequiredOptionFailsClosed() {
        CommandLine commandLine = new CommandLine(new CliGenMigrationCommand());
        int exitCode = commandLine.execute();
        assertEquals(2, exitCode, "missing --old/--new must fail with usage error");
    }

    @Test
    void testWritesMigrationXml() throws Exception {
        Path oldFile = writeModel("old.orm.xml", OLD_ORM);
        Path newFile = writeModel("new.orm.xml", NEW_ORM);
        Path outFile = tempDir.resolve("V1.0.1__gen.migration.xml");

        CliGenMigrationCommand command = new CliGenMigrationCommand();
        command.oldOrmFile = oldFile.toFile();
        command.newOrmFile = newFile.toFile();
        command.outputFile = outFile.toFile();
        command.version = "1.0.1";

        Integer exitCode = command.call();
        assertEquals(0, exitCode);

        String xml = Files.readString(outFile, StandardCharsets.UTF_8);
        assertTrue(xml.contains("renameColumn"), xml);
        assertTrue(xml.contains("ITEM_NAME"), xml);
        assertTrue(xml.contains("NAME"), xml);
    }
}
