package io.nop.cli.commands;

import io.nop.core.lang.json.JsonTool;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class TestCliJqCommand {

    @TempDir
    Path tempDir;

    @Test
    void testRegisteredInMainCommand() {
        MainCommand main = new MainCommand();
        CommandLine cmd = new CommandLine(main);
        String help = cmd.getUsageMessage().replaceAll("\\s+", " ");
        assertTrue(help.contains("jq"), "jq should appear in help output");
    }

    @Test
    void testCommandInstantiation() {
        CliJqCommand cmd = new CliJqCommand();
        assertNotNull(cmd);
        assertNull(cmd.expression);
        assertNull(cmd.inputFile);
    }

    @Test
    void testCommandLineParsing() {
        MainCommand main = new MainCommand();
        CommandLine cmd = new CommandLine(main);
        cmd.parseArgs("jq", ".");
        // If parsing succeeds without exception, the subcommand is registered
        assertTrue(true);
    }

    private Path write(String name, String content) throws Exception {
        Path path = tempDir.resolve(name);
        Files.writeString(path, content);
        return path;
    }

    private int execute(String... args) {
        return new CommandLine(new CliJqCommand()).execute(args);
    }

    @Test
    @SuppressWarnings("unchecked")
    void testWriteBackYamlFile() throws Exception {
        String original = "a:\n  b: 1\n";
        Path file = write("config.yaml", original);

        int exit = execute(".a.b = 2", "-i", file.toString(), "-w");
        assertEquals(0, exit);

        String updated = Files.readString(file);
        Map<String, Object> parsed = (Map<String, Object>) JsonTool.parseYaml(null, updated);
        Map<String, Object> a = (Map<String, Object>) parsed.get("a");
        assertEquals(2, ((Number) a.get("b")).intValue());
        assertTrue(updated.contains("b: 2"), "YAML write-back should keep the YAML format: " + updated);
        assertFalse(updated.contains("2.0"), "integers must not become doubles: " + updated);
    }

    @Test
    void testOutputFile() throws Exception {
        String original = "{\"a\":1}";
        Path input = write("data.json", original);
        Path output = tempDir.resolve("out.json");

        int exit = execute(".a = 2", "-i", input.toString(), "-o", output.toString());
        assertEquals(0, exit);
        assertTrue(Files.exists(output));
        assertTrue(Files.readString(output).contains("\"a\":2"));
        assertEquals(original, Files.readString(input), "-o must not touch the input file");
    }

    @Test
    void testDryRunLeavesTargetUntouched() throws Exception {
        String original = "a: 1\n";
        Path file = write("dry.yaml", original);

        PrintStream originalOut = System.out;
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        int exit;
        try {
            System.setOut(new PrintStream(buffer, true, StandardCharsets.UTF_8));
            exit = execute(".a = 2", "-i", file.toString(), "-w", "--dry-run");
        } finally {
            System.setOut(originalOut);
        }

        assertEquals(0, exit);
        assertEquals(original, Files.readString(file), "dryRun must not write the file");
        String preview = buffer.toString(StandardCharsets.UTF_8);
        assertTrue(preview.contains("a: 2"), "dryRun should print the preview: " + preview);
    }

    @Test
    void testZeroOutputRefusesWrite() throws Exception {
        String original = "{\"a\":1}";
        Path file = write("empty.json", original);

        int exit = execute("empty", "-i", file.toString(), "-w");
        assertEquals(4, exit);
        assertEquals(original, Files.readString(file));
    }

    @Test
    void testMultipleOutputsRefuseWrite() throws Exception {
        String original = "{\"a\":1,\"b\":2}";
        Path file = write("multi.json", original);

        int exit = execute(".a, .b", "-i", file.toString(), "-w");
        assertEquals(5, exit);
        assertEquals(original, Files.readString(file));
    }

    @Test
    void testOutputAndWriteAreMutuallyExclusive() throws Exception {
        String original = "{\"a\":1}";
        Path file = write("exclusive.json", original);
        Path output = tempDir.resolve("exclusive-out.json");

        int exit = execute(".", "-i", file.toString(), "-o", output.toString(), "-w");
        assertEquals(CommandLine.ExitCode.USAGE, exit);
        assertFalse(Files.exists(output));
        assertEquals(original, Files.readString(file));
    }

    @Test
    void testBackupCreatedBeforeWrite() throws Exception {
        String original = "a: 1\n";
        Path file = write("backup.yaml", original);

        int exit = execute(".a = 2", "-i", file.toString(), "-w", "--backup");
        assertEquals(0, exit);

        Path bak = tempDir.resolve("backup.yaml.bak");
        assertTrue(Files.exists(bak));
        assertEquals(original, Files.readString(bak));
        assertTrue(Files.readString(file).contains("a: 2"));
    }

    @Test
    void testCompileErrorExitCode() throws Exception {
        Path file = write("bad-expr.json", "{\"a\":1}");
        assertEquals(3, execute(". |", "-i", file.toString(), "-w"));
        assertEquals("{\"a\":1}", Files.readString(file));
    }

    @Test
    void testNonStrictJsonFileWithCommentsAndTrailingComma() throws Exception {
        // historical CLI behavior: JSON files are parsed non-strictly
        Path file = write("loose.json", "{a:1, // comment\n b:2,}");
        assertEquals(0, execute(".a", "-i", file.toString()));
    }

    @Test
    void testBackupWithNewOutputFileSucceeds() throws Exception {
        Path input = write("src.json", "{\"a\":1}");
        Path output = tempDir.resolve("new-out.json");

        assertEquals(0, execute(".a = 2", "-i", input.toString(), "-o", output.toString(), "--backup"));

        assertTrue(Files.exists(output));
        assertTrue(Files.readString(output).contains("\"a\":2"));
        assertFalse(Files.exists(tempDir.resolve("new-out.json.bak")));
    }

    @Test
    void testBareDryRunKeepsReadOnlyExitCode() throws Exception {
        Path file = write("query.json", "{\"a\":1,\"b\":2}");
        // no -o/-w: a bare --dry-run is a query and must not enforce single output
        assertEquals(0, execute(".a, .b", "-i", file.toString(), "--dry-run"));
        assertEquals("{\"a\":1,\"b\":2}", Files.readString(file));
    }
}
