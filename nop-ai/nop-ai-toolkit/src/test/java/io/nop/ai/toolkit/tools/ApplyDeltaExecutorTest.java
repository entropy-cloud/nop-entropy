package io.nop.ai.toolkit.tools;

import io.nop.ai.toolkit.api.IToolExecuteContext;
import io.nop.ai.toolkit.fs.*;
import io.nop.ai.toolkit.model.AiToolCall;
import io.nop.ai.toolkit.model.AiToolCallResult;
import io.nop.api.core.util.ICancelToken;
import io.nop.commons.concurrent.executor.IThreadPoolExecutor;
import io.nop.commons.concurrent.executor.SyncThreadPoolExecutor;
import io.nop.core.lang.json.JsonTool;
import io.nop.core.CoreConstants;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.lang.xml.XNode;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

public class ApplyDeltaExecutorTest {
    private static final String XDEF_PATH = "/nop/schema/apply-delta-test.xdef";

    private ApplyDeltaExecutor executor;
    private MockFileSystem mockFs;

    @BeforeAll
    static void initCore() {
        CoreInitialization.initializeTo(CoreConstants.INITIALIZER_PRIORITY_REGISTER_COMPONENT);
    }

    @AfterAll
    static void destroyCore() {
        CoreInitialization.destroy();
    }

    @BeforeEach
    void setUp() {
        executor = new ApplyDeltaExecutor();
        mockFs = new MockFileSystem();
    }

    @Test
    void testToolName() {
        assertEquals("apply-delta", executor.getToolName());
    }

    @Test
    void testExecuteWithoutFileSystem() {
        AiToolCall call = createCall("/test.xml");
        AiToolCallResult result = executor.executeAsync(call, new MockContext(null)).toCompletableFuture().join();
        assertEquals("failure", result.getStatus());
        assertTrue(result.getError().getBody().contains("File system not available"));
    }

    @Test
    void testExecuteWithEmptyPath() {
        AiToolCall call = createCall("");
        AiToolCallResult result = executor.executeAsync(call, new MockContext(mockFs)).toCompletableFuture().join();
        assertEquals("failure", result.getStatus());
        assertTrue(result.getError().getBody().contains("Path is required"));
    }

    @Test
    void testFileNotExists() {
        AiToolCall call = createCall("/nonexistent.xml");
        AiToolCallResult result = executor.executeAsync(call, new MockContext(mockFs)).toCompletableFuture().join();
        assertEquals("failure", result.getStatus());
        assertTrue(result.getError().getBody().contains("does not exist"));
    }

    @Test
    void testExecuteWithoutDelta() {
        mockFs.setContent("/test.xml", "<root/>");
        XNode node = XNode.make("apply-delta");
        node.setAttr("id", "1");
        node.setAttr("path", "/test.xml");
        AiToolCall call = AiToolCall.fromNode(node);
        AiToolCallResult result = executor.executeAsync(call, new MockContext(mockFs)).toCompletableFuture().join();
        assertEquals("failure", result.getStatus());
        assertTrue(result.getError().getBody().contains("deltaContent or deltaPath is required"));
    }

    @Test
    void testApplyDeltaWithContent() {
        mockFs.setContent("/test.xml", "<root><item>old</item></root>");
        XNode node = XNode.make("apply-delta");
        node.setAttr("id", "1");
        node.setAttr("path", "/test.xml");
        XNode deltaContent = node.makeChild("deltaContent");
        XNode delta = deltaContent.makeChild("root");
        delta.setAttr("x:override", "merge");
        XNode item = delta.makeChild("item");
        item.setContentValue("new");
        AiToolCall call = AiToolCall.fromNode(node);
        AiToolCallResult result = executor.executeAsync(call, new MockContext(mockFs)).toCompletableFuture().join();
        assertEquals("success", result.getStatus());
    }

    @Test
    void testCodecRoundTripKeepsXOverrideInJsonAndYaml() {
        XNode node = XNode.make("cfg");
        node.setAttr("title", "old");
        node.setAttr("x:override", "merge");

        String json = ApplyDeltaFormatCodec.serialize(node, "json");
        XNode reJson = ApplyDeltaFormatCodec.parse(json, "json");
        assertEquals("old", reJson.attrText("title"));
        Map<String, Object> jsonAgain = (Map<String, Object>) JsonTool.parseNonStrict(null,
                ApplyDeltaFormatCodec.serialize(reJson, "json"));
        assertEquals("old", jsonAgain.get("title"), "JSON 往返应保持属性");
        assertEquals("merge", jsonAgain.get("x:override"), "x:override 应作为普通键保留");

        String yaml = ApplyDeltaFormatCodec.serialize(node, "yaml");
        assertFalse(yaml.contains("@loc="), "YAML 输出不得含 @loc= 污染: " + yaml);
        XNode reYaml = ApplyDeltaFormatCodec.parse(yaml, "yaml");
        assertEquals("old", reYaml.attrText("title"));
        assertEquals("merge", reYaml.attrText("x:override"));
    }

    @Test
    void testCodecResolveFormat() {
        assertEquals("xml", ApplyDeltaFormatCodec.resolveFormat(null, "/a.xml"));
        assertEquals("json", ApplyDeltaFormatCodec.resolveFormat(null, "/a.json"));
        assertEquals("json", ApplyDeltaFormatCodec.resolveFormat(null, "/a.json5"));
        assertEquals("yaml", ApplyDeltaFormatCodec.resolveFormat(null, "/a.yaml"));
        assertEquals("yaml", ApplyDeltaFormatCodec.resolveFormat(null, "/a.yml"));
        assertEquals("xml", ApplyDeltaFormatCodec.resolveFormat(null, "/a.unknown"));
        assertEquals("xml", ApplyDeltaFormatCodec.resolveFormat(null, "/a"));
        assertEquals("yaml", ApplyDeltaFormatCodec.resolveFormat("yaml", "/a.xml"));
        try {
            ApplyDeltaFormatCodec.resolveFormat("toml", "/a.json");
            fail("非法 format 必须抛错");
        } catch (IllegalArgumentException e) {
            assertTrue(e.toString().contains("Unsupported format: toml"));
        }
    }

    @Test
    void testExplicitJsonFormatOverridesSuffix() {
        mockFs.setContent("/test.xml", "{\"type\":\"cfg\",\"enabled\":false}");
        AiToolCall call = callWithDelta("/test.xml", "json", delta("cfg", "enabled", "true"));
        AiToolCallResult result = execute(call);
        assertEquals("success", result.getStatus());
        Map<String, Object> parsed = (Map<String, Object>) JsonTool.parseNonStrict(null, mockFs.getContent("/test.xml"));
        // XNode 属性统一按字符串承载，紧凑编码回写后值为字符串
        assertEquals("true", parsed.get("enabled"));
    }

    @Test
    void testJsonSuffixFallback() {
        mockFs.setContent("/test.json", "{\"type\":\"cfg\",\"title\":\"old\"}");
        AiToolCallResult result = execute(callWithDelta("/test.json", null, delta("cfg", "title", "new")));
        assertEquals("success", result.getStatus());
        Map<String, Object> parsed = (Map<String, Object>) JsonTool.parseNonStrict(null, mockFs.getContent("/test.json"));
        assertEquals("new", parsed.get("title"));
    }

    @Test
    void testJson5SuffixFallback() {
        mockFs.setContent("/test.json5", "{\"type\":\"cfg\",\"title\":\"old\"}");
        AiToolCallResult result = execute(callWithDelta("/test.json5", null, delta("cfg", "title", "new")));
        assertEquals("success", result.getStatus());
        Map<String, Object> parsed = (Map<String, Object>) JsonTool.parseNonStrict(null, mockFs.getContent("/test.json5"));
        assertEquals("new", parsed.get("title"));
    }

    @Test
    void testYamlSuffixFallback() {
        mockFs.setContent("/test.yaml", "type: cfg\ntitle: old\n");
        AiToolCallResult result = execute(callWithDelta("/test.yaml", null, delta("cfg", "title", "new")));
        assertEquals("success", result.getStatus());
        Map<String, Object> parsed = (Map<String, Object>) JsonTool.parseYaml(null, mockFs.getContent("/test.yaml"));
        assertEquals("new", parsed.get("title"));
    }

    @Test
    void testYmlSuffixFallback() {
        mockFs.setContent("/test.yml", "type: cfg\ntitle: old\n");
        AiToolCallResult result = execute(callWithDelta("/test.yml", null, delta("cfg", "title", "new")));
        assertEquals("success", result.getStatus());
        Map<String, Object> parsed = (Map<String, Object>) JsonTool.parseYaml(null, mockFs.getContent("/test.yml"));
        assertEquals("new", parsed.get("title"));
    }

    @Test
    void testXmlSuffixFallback() {
        mockFs.setContent("/test.xml", "<cfg title=\"old\"/>");
        AiToolCallResult result = execute(callWithDelta("/test.xml", null, delta("cfg", "title", "new")));
        assertEquals("success", result.getStatus());
        assertTrue(mockFs.getContent("/test.xml").contains("title=\"new\""));
    }

    @Test
    void testUnknownSuffixDefaultsToXml() {
        mockFs.setContent("/test.unknown", "<cfg title=\"old\"/>");
        AiToolCallResult result = execute(callWithDelta("/test.unknown", null, delta("cfg", "title", "new")));
        assertEquals("success", result.getStatus());
        assertTrue(mockFs.getContent("/test.unknown").contains("<cfg"), "未知后缀保持 XML 历史默认");
        assertTrue(mockFs.getContent("/test.unknown").contains("title=\"new\""));
    }

    @Test
    void testInvalidFormatFailsWithoutWriting() {
        mockFs.setContent("/test.json", "{\"type\":\"cfg\",\"title\":\"old\"}");
        AiToolCallResult result = execute(callWithDelta("/test.json", "toml", delta("cfg", "title", "new")));
        assertEquals("failure", result.getStatus());
        assertTrue(result.getError().getBody().contains("Unsupported format: toml"));
        assertEquals("{\"type\":\"cfg\",\"title\":\"old\"}", mockFs.getContent("/test.json"));
    }

    @Test
    void testDeltaPathJson() {
        mockFs.setContent("/test.json", "{\"type\":\"cfg\",\"title\":\"old\"}");
        mockFs.setContent("/delta.json", "{\"type\":\"cfg\",\"title\":\"new\"}");
        XNode node = XNode.make("apply-delta");
        node.setAttr("id", "1");
        node.setAttr("path", "/test.json");
        node.setAttr("deltaPath", "/delta.json");
        AiToolCallResult result = execute(AiToolCall.fromNode(node));
        assertEquals("success", result.getStatus());
        Map<String, Object> parsed = (Map<String, Object>) JsonTool.parseNonStrict(null, mockFs.getContent("/test.json"));
        assertEquals("new", parsed.get("title"));
    }

    @Test
    void testDeltaPathYaml() {
        mockFs.setContent("/test.yaml", "type: cfg\ntitle: old\n");
        mockFs.setContent("/delta.yml", "type: cfg\ntitle: new\n");
        XNode node = XNode.make("apply-delta");
        node.setAttr("id", "1");
        node.setAttr("path", "/test.yaml");
        node.setAttr("deltaPath", "/delta.yml");
        AiToolCallResult result = execute(AiToolCall.fromNode(node));
        assertEquals("success", result.getStatus());
        Map<String, Object> parsed = (Map<String, Object>) JsonTool.parseYaml(null, mockFs.getContent("/test.yaml"));
        assertEquals("new", parsed.get("title"));
    }

    @Test
    void testXOverridePreservedInJsonOutput() {
        mockFs.setContent("/test.json", "{\"type\":\"cfg\",\"title\":\"old\"}");
        AiToolCallResult result = execute(callWithDelta("/test.json", null, delta("cfg", "title", "new")));
        assertEquals("success", result.getStatus());
        Map<String, Object> parsed = (Map<String, Object>) JsonTool.parseNonStrict(null, mockFs.getContent("/test.json"));
        assertEquals("merge", parsed.get("x:override"));
    }

    @Test
    void testXOverridePreservedInYamlOutput() {
        mockFs.setContent("/test.yaml", "type: cfg\ntitle: old\n");
        AiToolCallResult result = execute(callWithDelta("/test.yaml", null, delta("cfg", "title", "new")));
        assertEquals("success", result.getStatus());
        String yaml = mockFs.getContent("/test.yaml");
        assertFalse(yaml.contains("@loc="), "YAML 输出不得含 @loc= 污染: " + yaml);
        Map<String, Object> parsed = (Map<String, Object>) JsonTool.parseYaml(null, yaml);
        assertEquals("merge", parsed.get("x:override"));
    }

    private AiToolCallResult execute(AiToolCall call) {
        return executor.executeAsync(call, new MockContext(mockFs)).toCompletableFuture().join();
    }

    @Test
    void testNativeJsonMergePreservesScalarTypes() {
        // 无 x:schema：走 JsonMerger 原生 Map 链路，布尔/数字不被字符串化
        mockFs.setContent("/typed.json", "{\"enabled\":false,\"count\":1}");
        mockFs.setContent("/typed-delta.json", "{\"enabled\":true,\"count\":2}");

        XNode node = XNode.make("apply-delta");
        node.setAttr("id", "1");
        node.setAttr("path", "/typed.json");
        node.setAttr("deltaPath", "/typed-delta.json");
        AiToolCallResult result = execute(AiToolCall.fromNode(node));

        assertEquals("success", result.getStatus());
        Map<String, Object> parsed = (Map<String, Object>) JsonTool.parseNonStrict(null, mockFs.getContent("/typed.json"));
        assertEquals(Boolean.TRUE, parsed.get("enabled"));
        assertEquals(2, ((Number) parsed.get("count")).intValue());
    }

    @Test
    void testSchemaBasedMergePreservesXNamespace() {
        // 显式 x:schema：走 schema-aware DeltaMerger，且 x:override/x:schema 不被丢掉
        mockFs.setContent("/dsl.json", "{\"x:schema\":\"/nop/schema/apply-delta-test.xdef\","
                + "\"name\":\"old\",\"description\":\"d\"}");
        mockFs.setContent("/dsl-delta.json", "{\"x:override\":\"merge\",\"name\":\"new\"}");

        XNode node = XNode.make("apply-delta");
        node.setAttr("id", "1");
        node.setAttr("path", "/dsl.json");
        node.setAttr("deltaPath", "/dsl-delta.json");
        AiToolCallResult result = execute(AiToolCall.fromNode(node));

        assertEquals("success", result.getStatus(),
                result.getError() == null ? "" : result.getError().getBody());
        Map<String, Object> parsed = (Map<String, Object>) JsonTool.parseNonStrict(null, mockFs.getContent("/dsl.json"));
        assertEquals("new", parsed.get("name"));
        assertEquals("d", parsed.get("description"));
        // 基于 XDef 的保真序列化：x:* 命名空间属性完整保留
        assertEquals("merge", parsed.get("x:override"));
        assertEquals(XDEF_PATH, parsed.get("x:schema"));
    }

    private AiToolCall callWithDelta(String path, String format, XNode delta) {
        XNode node = XNode.make("apply-delta");
        node.setAttr("id", "1");
        node.setAttr("path", path);
        if (format != null)
            node.setAttr("format", format);
        XNode deltaContent = node.makeChild("deltaContent");
        deltaContent.appendChild(delta);
        return AiToolCall.fromNode(node);
    }

    private XNode delta(String tag, String attr, String value) {
        XNode node = XNode.make(tag);
        node.setAttr(attr, value);
        return node;
    }

    private AiToolCall createCall(String path) {
        XNode node = XNode.make("apply-delta");
        node.setAttr("id", "1");
        node.setAttr("path", path);
        return AiToolCall.fromNode(node);
    }

    static class MockContext implements IToolExecuteContext {
        private final IToolFileSystem fs;
        MockContext(IToolFileSystem fs) { this.fs = fs; }
        @Override public File getWorkDir() { return new File("."); }
        @Override public Map<String, String> getEnvs() { return Map.of(); }
        @Override public long getExpireAt() { return Long.MAX_VALUE; }
        @Override public ICancelToken getCancelToken() { return null; }
        @Override public IToolFileSystem getFileSystem() { return fs; }
        @Override public IThreadPoolExecutor getExecutor() { return SyncThreadPoolExecutor.INSTANCE; }
    }

    static class MockFileSystem implements IToolFileSystem {
        private final Map<String, String> files = new HashMap<>();

        void setContent(String path, String content) { files.put(path, content); }
        String getContent(String path) { return files.get(path); }

        @Override public String normalizePath(String path) { return path; }
        @Override public boolean isPathAllowed(String path) { return true; }
        @Override public boolean exists(String path) { return files.containsKey(path); }
        @Override public boolean isFile(String path) { return files.containsKey(path); }
        @Override public boolean isDirectory(String path) { return false; }
        @Override public TextResult readText(String path, int maxChars) { return new TextResult(path, files.getOrDefault(path, ""), false); }
        @Override public LineResult readLines(String path, int fromLine, int toLine, int maxLineLength) { return null; }
        @Override public int countLines(String path, int maxLines) { return 0; }
        @Override public void writeText(String path, String content, boolean append) { files.put(path, content); }
        @Override public List<FileInfo> listDirectory(String dirPath, int depth, int maxCount) { return List.of(); }
        @Override public void mkdirs(String path) {}
        @Override public void delete(String path, boolean recursive, boolean force) { files.remove(path); }
        @Override public void move(String fromPath, String toPath, boolean overwrite) {}
        @Override public void copy(String fromPath, String toPath, boolean recursive, boolean overwrite) {}
        @Override public List<FileInfo> glob(String pattern, String directory, boolean recursive, int maxDepth, int maxResults) { return List.of(); }
        @Override public List<SearchMatch> grep(String pattern, String searchDir, boolean recursive, boolean ignoreCase, int maxMatchesPerFile, int maxFiles, int maxDepth) { return List.of(); }
    }
}
