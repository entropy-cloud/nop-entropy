package io.nop.ai.toolkit.tools;

import io.nop.ai.toolkit.api.IToolExecuteContext;
import io.nop.ai.toolkit.executor.ToolExecuteContext;
import io.nop.ai.toolkit.fs.LocalToolFileSystem;
import io.nop.ai.toolkit.model.AiToolCall;
import io.nop.ai.toolkit.model.AiToolCallResult;
import io.nop.commons.concurrent.executor.SyncThreadPoolExecutor;
import io.nop.core.lang.json.JsonTool;
import io.nop.core.lang.xml.XNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end coverage for the jq tool's file mode: JSON/YAML input, structured
 * update with a single-output guard, dryRun preview, atomic write and backup.
 */
public class TestJqFileUpdateToolEndToEnd {

    @TempDir
    File tempDir;

    private final JqToolExecutor executor = new JqToolExecutor();

    private IToolExecuteContext newContext() {
        return ToolExecuteContext.builder()
                .workDir(tempDir)
                .fileSystem(new LocalToolFileSystem(tempDir))
                .executor(SyncThreadPoolExecutor.INSTANCE)
                .build();
    }

    private String read(File file) throws Exception {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    private AiToolCall call(String expression, String path, boolean write, boolean dryRun,
                            boolean backup, String inputFormat, String outputFormat) {
        XNode node = XNode.make("jq");
        node.setAttr("id", "1");
        node.setAttr("path", path);
        if (write) node.setAttr("write", "true");
        if (dryRun) node.setAttr("dryRun", "true");
        if (backup) node.setAttr("backup", "true");
        if (inputFormat != null) node.setAttr("inputFormat", inputFormat);
        if (outputFormat != null) node.setAttr("outputFormat", outputFormat);
        node.makeChild("expression").setContentValue(expression);
        return AiToolCall.fromNode(node);
    }

    private AiToolCallResult run(AiToolCall call) {
        return executor.executeAsync(call, newContext()).toCompletableFuture().join();
    }

    @Test
    public void testReadJsonFileWithoutWrite() throws Exception {
        File file = new File(tempDir, "cfg.json");
        Files.writeString(file.toPath(), "{\"a\":1}", StandardCharsets.UTF_8);

        AiToolCallResult result = run(call(".a", "cfg.json", false, false, false, null, null));

        assertEquals("success", result.getStatus());
        assertTrue(result.getOutput().getBody().contains("1"));
        assertEquals("{\"a\":1}", read(file), "read-only call must not modify the file");
    }

    @Test
    public void testReadYamlFile() throws Exception {
        File file = new File(tempDir, "cfg.yaml");
        Files.writeString(file.toPath(), "store:\n  items:\n  - name: a\n", StandardCharsets.UTF_8);

        AiToolCallResult result = run(call(".store.items[0].name", "cfg.yaml", false, false, false, null, null));

        assertEquals("success", result.getStatus());
        assertTrue(result.getOutput().getBody().contains("a"));
    }

    @Test
    public void testWriteBackJsonFile() throws Exception {
        File file = new File(tempDir, "cfg.json");
        Files.writeString(file.toPath(), "{\"a\":1}", StandardCharsets.UTF_8);

        AiToolCallResult result = run(call(".a = 2", "cfg.json", true, false, false, null, null));

        assertEquals("success", result.getStatus());
        Map<String, Object> parsed = (Map<String, Object>) JsonTool.parse(read(file));
        assertEquals(2, ((Number) parsed.get("a")).intValue());
    }

    @Test
    public void testWriteBackYamlFile() throws Exception {
        File file = new File(tempDir, "cfg.yaml");
        Files.writeString(file.toPath(), "a: 1\n", StandardCharsets.UTF_8);

        AiToolCallResult result = run(call(".a = 2", "cfg.yaml", true, false, false, null, null));

        assertEquals("success", result.getStatus());
        Map<String, Object> parsed = (Map<String, Object>) JsonTool.parseYaml(null, read(file));
        assertEquals(2, ((Number) parsed.get("a")).intValue());
    }

    @Test
    public void testDryRunReturnsPreviewWithoutWriting() throws Exception {
        File file = new File(tempDir, "cfg.json");
        String original = "{\"a\":1}";
        Files.writeString(file.toPath(), original, StandardCharsets.UTF_8);

        AiToolCallResult result = run(call(".a = 2", "cfg.json", false, true, false, null, null));

        assertEquals("success", result.getStatus());
        assertTrue(result.getOutput().getBody().contains("2"));
        assertEquals(original, read(file), "dryRun must leave the file untouched");
    }

    @Test
    public void testZeroOutputRefusesWriteAndPreservesFile() throws Exception {
        File file = new File(tempDir, "cfg.json");
        String original = "{\"a\":1}";
        Files.writeString(file.toPath(), original, StandardCharsets.UTF_8);

        AiToolCallResult result = run(call("empty", "cfg.json", true, false, false, null, null));

        assertEquals("failure", result.getStatus());
        assertTrue(result.getError().getBody().contains("no output"));
        assertEquals(original, read(file));
    }

    @Test
    public void testMultipleOutputsRefuseWriteAndPreserveFile() throws Exception {
        File file = new File(tempDir, "cfg.json");
        String original = "{\"a\":1,\"b\":2}";
        Files.writeString(file.toPath(), original, StandardCharsets.UTF_8);

        AiToolCallResult result = run(call(".a, .b", "cfg.json", true, false, false, null, null));

        assertEquals("failure", result.getStatus());
        assertTrue(result.getError().getBody().contains("multiple documents"));
        assertEquals(original, read(file));
    }

    @Test
    public void testInvalidExplicitFormatFails() throws Exception {
        File file = new File(tempDir, "cfg.json");
        String original = "{\"a\":1}";
        Files.writeString(file.toPath(), original, StandardCharsets.UTF_8);

        AiToolCallResult result = run(call(".a = 2", "cfg.json", true, false, false, "toml", null));

        assertEquals("failure", result.getStatus());
        assertEquals(original, read(file));
    }

    @Test
    public void testBackupCopiesOriginalBeforeWrite() throws Exception {
        File file = new File(tempDir, "cfg.json");
        String original = "{\"a\":1}";
        Files.writeString(file.toPath(), original, StandardCharsets.UTF_8);

        AiToolCallResult result = run(call(".a = 2", "cfg.json", true, false, true, null, null));

        assertEquals("success", result.getStatus());
        assertEquals(original, read(new File(tempDir, "cfg.json.bak")));
    }

    @Test
    public void testWriteWithoutPathFails() {
        XNode node = XNode.make("jq");
        node.setAttr("id", "1");
        node.setAttr("write", "true");
        node.makeChild("expression").setContentValue(".");
        node.makeChild("data").setContentValue("{\"a\":1}");

        AiToolCallResult result = run(AiToolCall.fromNode(node));

        assertEquals("failure", result.getStatus());
        assertTrue(result.getError().getBody().contains("require a path"));
    }
}
