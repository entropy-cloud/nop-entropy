package io.nop.code.service;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.util.FutureHelper;
import io.nop.autotest.junit.JunitAutoTestCase;
import io.nop.code.api.dto.ExportOptions;
import io.nop.code.api.dto.ExportResultDTO;
import io.nop.code.api.dto.ExportStatsDTO;
import io.nop.code.service.api.IResourceDependencyIndexService;
import io.nop.code.service.graph.ICodeIndexExporter;
import io.nop.code.service.impl.graph.CodeIndexExporter;
import io.nop.core.lang.json.JsonTool;
import io.nop.graphql.core.IGraphQLExecutionContext;
import io.nop.graphql.core.ast.GraphQLOperationType;
import io.nop.graphql.core.engine.IGraphQLEngine;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 导出的 exporter 级契约测试矩阵（C1–C12），钉死 {@code ai-dev/design/nop-code/index-export-design.md}
 * 的公开契约。
 *
 * <p>规则编号与 owner doc 章节：
 * C1 版本面一致（§3.1/§3.5）；C2 单 JSON 根形状（§3.2）；C3 集合枚举与选项（§3.1/§3.3）；
 * C4 resourceDependencies 契约（§3.3）；C5 split manifest 与 stats（§3.1/§3.2）；
 * C6 NDJSON 行格式（§3.2/§3.3）；C7 跨形态一致（§3.2）；C8 确定性（§3.1）；
 * C9 空集合（§3.2）；C10 debug 字段集（§3.3）；C11 升级棘轮（§3.5）；C12 GraphQL 入口接线（§3.4）。
 *
 * <p>期望值一律是硬编码字面量 oracle（集合名/顺序、根与 manifest 键集、行白名单、版本字面量 1），
 * 不从 {@code CodeIndexExporter.ALL_COLLECTIONS} 或 {@code FORMAT_VERSION} 推导。
 * 唯一例外是 C11 棘轮：它刻意把生产常量与字面量对拍，以便常量变化时必红。
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestCodeIndexExportContract extends JunitAutoTestCase {

    @Inject
    IGraphQLEngine graphQLEngine;

    @Inject
    ICodeIndexExporter exporter;

    @Inject
    IResourceDependencyIndexService resourceDependencyIndexService;

    private static final String TEST_PROJECT_PATH =
            Paths.get("src/test/resources/test-project/src/main/java").toString();
    private static final String RESDEP_FIXTURE_DIR =
            Paths.get("src/test/resources/resdep-models").toAbsolutePath().normalize().toString();

    /** 本测试类独占的 artifact 根（相对模块目录，落 target/ 并在每例后清理）。 */
    private static final String ARTIFACT_ROOT = "target/wi10-export-contract";
    private static final long ISOLATED_SINGLE_JSON_MAX_BYTES = 256L * 1024 * 1024;

    // ===== 字面量 oracle（owner doc §3.2/§3.5；不得引用生产常量） =====

    private static final int CURRENT_FORMAT_VERSION = 1;
    private static final String FORMAT_NAME = "nop-code-export";

    private static final List<String> COLLECTIONS = List.of(
            "files", "symbols", "calls", "inheritances", "annotationUsages", "usages",
            "dependencies", "semanticEdges", "routes", "flows", "dataFlows", "unresolvedRefs",
            "resourceDependencies");

    private static final Set<String> META_KEYS = Set.of("format", "formatVersion", "indexId");
    private static final Set<String> MANIFEST_KEYS =
            Set.of("format", "formatVersion", "indexId", "collections");

    /**
     * 能力裁剪集（硬编码，逐项理由）：
     * <ul>
     *   <li>{@code symbols.usageCount}：{@code _NopCodeSymbol} 未生成 {@code getUsageCount()}
     *   （{@code nop-code/model/nop-code.orm.xml} 中 {@code USAGE_COUNT} 列
     *   {@code notGenCode="true"}），{@code CodeIndexExporter} 反射检测后跳过；
     *   实体未来生成该列属加性变化，不升版本（owner doc §3.3/§3.5）。</li>
     * </ul>
     */
    private static final Set<String> CAPABILITY_TRIMMED_SYMBOL_FIELDS = Set.of("usageCount");

    private static final Map<String, Set<String>> DEFAULT_ROW_FIELDS = defaultRowFields();
    private static final Map<String, Set<String>> DEBUG_EXTRA_FIELDS = debugExtraFields();

    private String savedArtifactRoot;
    private long savedSingleJsonMaxBytes;

    // ===== 单例配置隔离 =====

    @BeforeEach
    void isolateSingletonConfig() {
        // CodeIndexExporter 是单例 bean，且同 JVM 其他测试类（如 TestCodeIndexExporterE2E）会改它的
        // artifactRoot/singleJsonMaxBytes 而不恢复：每例显式设置并从快照恢复，避免“单独跑绿、整类跑红”。
        savedArtifactRoot = (String) readExporterField("artifactRoot");
        savedSingleJsonMaxBytes = (Long) readExporterField("singleJsonMaxBytes");
        bean().setArtifactRoot(ARTIFACT_ROOT);
        bean().setSingleJsonMaxBytes(ISOLATED_SINGLE_JSON_MAX_BYTES);
    }

    @AfterEach
    void restoreSingletonConfigAndCleanArtifacts() throws IOException {
        bean().setArtifactRoot(savedArtifactRoot);
        bean().setSingleJsonMaxBytes(savedSingleJsonMaxBytes);
        deleteRecursively(Paths.get(ARTIFACT_ROOT));
    }

    private Object readExporterField(String name) {
        try {
            Field field = CodeIndexExporter.class.getDeclaredField(name);
            field.setAccessible(true);
            return field.get(bean());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("CodeIndexExporter field not readable: " + name, e);
        }
    }

    private CodeIndexExporter bean() {
        return (CodeIndexExporter) exporter;
    }

    // ===== C1 版本面一致 =====

    @Test
    void c1_versionFacesAgree() throws IOException {
        String indexId = "contract-c1";
        indexTestProject(indexId);

        ExportResultDTO single = exporter.exportIndex(indexId, options("symbols"));
        Map<String, Object> root = parse(single.getSingleJson());
        assertEquals(CURRENT_FORMAT_VERSION, single.getFormatVersion(),
                "C1 owner doc §3.1/§3.5: ExportResultDTO.formatVersion");
        assertEquals(CURRENT_FORMAT_VERSION, intValue(root.get("formatVersion")),
                "C1 owner doc §3.2: single JSON root formatVersion");
        assertEquals(FORMAT_NAME, root.get("format"),
                "C1 owner doc §3.2: single JSON root format");

        ExportOptions splitOptions = options("symbols");
        splitOptions.setSplit(true);
        ExportResultDTO split = exporter.exportIndex(indexId, splitOptions);
        Map<String, Object> manifest = readManifest(split);
        assertEquals(CURRENT_FORMAT_VERSION, intValue(manifest.get("formatVersion")),
                "C1 owner doc §3.2: manifest formatVersion");
        assertEquals(FORMAT_NAME, manifest.get("format"),
                "C1 owner doc §3.2: manifest format");
        assertEquals(1, intValue(root.get("formatVersion")),
                "C1 owner doc §3.5: current documented version is the literal 1");
    }

    // ===== C2 单 JSON 根形状 =====

    @Test
    void c2_singleJsonRootShape() {
        String indexId = "contract-c2";
        indexTestProject(indexId);

        ExportResultDTO result = exporter.exportIndex(indexId, new ExportOptions());
        Map<String, Object> root = parse(result.getSingleJson());

        Set<String> expectedKeys = new LinkedHashSet<>(META_KEYS);
        expectedKeys.addAll(COLLECTIONS);
        assertEquals(expectedKeys, root.keySet(),
                "C2 owner doc §3.2: root key set = meta keys U 13 collections");

        List<String> expectedOrder = new ArrayList<>(List.of("format", "formatVersion", "indexId"));
        expectedOrder.addAll(COLLECTIONS);
        assertEquals(expectedOrder, new ArrayList<>(root.keySet()),
                "C2 owner doc §3.2: collections in canonical order");

        assertEquals(indexId, root.get("indexId"), "C2 owner doc §3.2: indexId echoed verbatim");
        for (String collection : COLLECTIONS) {
            assertTrue(root.get(collection) instanceof List,
                    "C2 owner doc §3.2: collection value must be an array: " + collection);
        }
        for (String absent : List.of("exportedAt", "projectRoot", "stats", "totalMs")) {
            assertFalse(root.containsKey(absent),
                    "C2 owner doc §3.2: payload root must not contain " + absent);
        }

        // 逆序请求：根键顺序仍为规范顺序，且只出现被请求集合。
        ExportResultDTO subset = exporter.exportIndex(indexId, options("symbols", "files"));
        Map<String, Object> subsetRoot = parse(subset.getSingleJson());
        assertEquals(List.of("format", "formatVersion", "indexId", "files", "symbols"),
                new ArrayList<>(subsetRoot.keySet()),
                "C2 owner doc §3.2: request order does not affect canonical key order");
    }

    // ===== C3 集合枚举与选项 =====

    @Test
    void c3_collectionEnumerationAndOptions() {
        String indexId = "contract-c3";
        indexTestProject(indexId);

        ExportResultDTO all = exporter.exportIndex(indexId, options(COLLECTIONS.toArray(new String[0])));
        Map<String, Object> root = parse(all.getSingleJson());
        for (String collection : COLLECTIONS) {
            assertTrue(root.containsKey(collection),
                    "C3 owner doc §3.3: documented collection must be requestable: " + collection);
        }

        NopException unknown = assertThrows(NopException.class,
                () -> exporter.exportIndex(indexId, options("notACollection")));
        assertEquals("nop.err.code.export-unknown-collection", unknown.getErrorCode(),
                "C3 owner doc §3.3: unknown collection uses NopCodeErrors code");

        ExportOptions noSemanticEdges = options("semanticEdges");
        noSemanticEdges.setIncludeSemanticEdges(false);
        Map<String, Object> noSemanticRoot = parse(exporter.exportIndex(indexId, noSemanticEdges).getSingleJson());
        assertFalse(noSemanticRoot.containsKey("semanticEdges"),
                "C3 owner doc §3.1: includeSemanticEdges=false omits the key entirely");
        assertEquals(META_KEYS, noSemanticRoot.keySet(),
                "C3 owner doc §3.1: only meta keys remain when the requested collection is skipped");
    }

    // ===== C4 resourceDependencies 契约 =====

    @Test
    void c4_resourceDependenciesContract() throws IOException {
        String indexId = "contract-c4";
        indexTestProject(indexId);
        int edges = resourceDependencyIndexService.indexResourceDependencies(indexId, RESDEP_FIXTURE_DIR);
        assertTrue(edges > 0, "C4 owner doc §3.3: resource dependency fixture must produce non-empty edges");

        Map<String, Object> root = parse(exporter.exportIndex(indexId, new ExportOptions()).getSingleJson());
        assertTrue(root.containsKey("resourceDependencies"),
                "C4 owner doc §3.2: default export includes resourceDependencies");
        List<Map<String, Object>> rows = rows(root, "resourceDependencies");
        assertFalse(rows.isEmpty(), "C4 owner doc §3.3: resourceDependencies rows must be non-empty");
        for (Map<String, Object> row : rows) {
            assertEquals(expectedRowFields("resourceDependencies", false), row.keySet(),
                    "C4 owner doc §3.3: resourceDependencies row key set");
        }

        ExportOptions splitOptions = options("resourceDependencies");
        splitOptions.setSplit(true);
        ExportResultDTO split = exporter.exportIndex(indexId, splitOptions);
        Map<String, Object> manifest = readManifest(split);
        Map<String, Object> collections = manifestCollections(manifest);
        assertTrue(collections.containsKey("resourceDependencies"),
                "C4 owner doc §3.2: manifest contains resourceDependencies");
        Map<String, Object> info = asMap(collections.get("resourceDependencies"));
        assertEquals("resourceDependencies.ndjson", info.get("file"),
                "C4 owner doc §3.2: NDJSON file naming");
        Path ndjson = artifactDir(split).resolve("resourceDependencies.ndjson");
        assertTrue(Files.exists(ndjson), "C4 owner doc §3.2: resourceDependencies NDJSON exists");
        assertEquals(intValue(info.get("rows")), readNdjson(ndjson).size(),
                "C4 owner doc §3.2: manifest rows equals NDJSON line count");
        assertTrue(intValue(info.get("rows")) > 0,
                "C4 owner doc §3.2: manifest rows for resourceDependencies must be non-empty");
    }

    // ===== C5 split manifest 与 stats =====

    @Test
    void c5_splitManifestAndStats() throws IOException {
        String indexId = "contract-c5";
        indexTestProject(indexId);

        ExportOptions splitOptions = options("symbols", "files");
        splitOptions.setSplit(true);
        ExportResultDTO split = exporter.exportIndex(indexId, splitOptions);
        Map<String, Object> manifest = readManifest(split);
        assertEquals(MANIFEST_KEYS, manifest.keySet(),
                "C5 owner doc §3.2: manifest top-level key set");
        Map<String, Object> collections = manifestCollections(manifest);
        assertEquals(Set.of("symbols", "files"), collections.keySet(),
                "C5 owner doc §3.2: manifest collections = exported collections");
        for (Map.Entry<String, Object> entry : collections.entrySet()) {
            Map<String, Object> info = asMap(entry.getValue());
            assertEquals(Set.of("file", "rows"), info.keySet(),
                    "C5 owner doc §3.2: collection info key set");
            assertEquals(entry.getKey() + ".ndjson", info.get("file"),
                    "C5 owner doc §3.2: NDJSON file naming");
            Path ndjson = artifactDir(split).resolve((String) info.get("file"));
            assertTrue(Files.exists(ndjson), "C5 owner doc §3.2: NDJSON file exists: " + ndjson);
            assertEquals(intValue(info.get("rows")), readNdjson(ndjson).size(),
                    "C5 owner doc §3.2: manifest rows equals non-empty NDJSON line count");
        }
        for (String absent : List.of("stats", "totalMs", "exportedAt", "timestamp")) {
            assertFalse(manifest.containsKey(absent),
                    "C5 owner doc §3.2: manifest must not contain " + absent);
        }

        Path dir = artifactDir(split);
        assertTrue(dir.normalize().startsWith(Paths.get(ARTIFACT_ROOT)),
                "C5 owner doc §3.1: artifactDir under configured artifact root");
        assertTrue(dir.getFileName().toString().startsWith(indexId + "-"),
                "C5 owner doc §3.1: artifact dir basename is <indexId>-<epochMillis>");

        ExportStatsDTO stats = split.getStats();
        assertNotNull(stats, "C5 owner doc §3.1: stats populated");
        for (Map.Entry<String, Object> entry : collections.entrySet()) {
            Map<String, Object> info = asMap(entry.getValue());
            assertEquals(intValue(info.get("rows")),
                    stats.getRowCount().get(entry.getKey()).intValue(),
                    "C5 owner doc §3.1: stats.rowCount matches manifest rows");
            assertEquals(info.get("file"), stats.getFiles().get(entry.getKey()),
                    "C5 owner doc §3.1: stats.files matches manifest file");
        }

        ExportResultDTO single = exporter.exportIndex(indexId, options("symbols"));
        ExportStatsDTO singleStats = single.getStats();
        assertNotNull(singleStats, "C5 owner doc §3.1: single JSON stats present");
        assertTrue(singleStats.getTotalMs() >= 0, "C5 owner doc §3.1: totalMs always filled");
        assertTrue(singleStats.getRowCount().isEmpty(),
                "C5 owner doc §3.1: rowCount only meaningful in split mode");
        assertTrue(singleStats.getFiles().isEmpty(),
                "C5 owner doc §3.1: files only meaningful in split mode");
    }

    // ===== C6 NDJSON 行格式 =====

    @Test
    void c6_ndjsonLineFormat() throws IOException {
        String indexId = "contract-c6";
        indexTestProject(indexId);

        ExportOptions splitOptions = new ExportOptions();
        splitOptions.setSplit(true);
        ExportResultDTO split = exporter.exportIndex(indexId, splitOptions);
        Map<String, Object> manifest = readManifest(split);
        Map<String, Object> collections = manifestCollections(manifest);
        assertEquals(new LinkedHashSet<>(COLLECTIONS), new LinkedHashSet<>(collections.keySet()),
                "C6 owner doc §3.2: default split exports all 13 collections");

        for (String collection : COLLECTIONS) {
            Map<String, Object> info = asMap(collections.get(collection));
            Path file = artifactDir(split).resolve((String) info.get("file"));
            assertTrue(Files.exists(file), "C6 owner doc §3.2: NDJSON file exists: " + collection);

            // 以 UTF-8 读取成功即证明文件是合法 UTF-8（非法字节会抛 MalformedInputException）。
            String text = Files.readString(file, StandardCharsets.UTF_8);
            if (!text.isEmpty()) {
                assertTrue(text.endsWith("\n"),
                        "C6 owner doc §3.2: non-empty NDJSON ends with LF: " + collection);
            }
            List<Map<String, Object>> rows = readNdjson(file);
            assertEquals(intValue(info.get("rows")), rows.size(),
                    "C6 owner doc §3.2: line count equals manifest rows: " + collection);
            Set<String> expected = expectedRowFields(collection, false);
            for (Map<String, Object> row : rows) {
                assertEquals(expected, row.keySet(),
                        "C6 owner doc §3.3: row key set = whitelist - capability trim: " + collection);
            }
        }
    }

    // ===== C7 跨形态一致 =====

    @Test
    void c7_crossFormConsistency() throws IOException {
        String indexId = "contract-c7";
        indexTestProject(indexId);
        String[] requested = {"files", "symbols", "calls", "dependencies"};

        Map<String, Object> singleRoot = parse(
                exporter.exportIndex(indexId, options(requested)).getSingleJson());
        ExportOptions splitOptions = options(requested);
        splitOptions.setSplit(true);
        ExportResultDTO split = exporter.exportIndex(indexId, splitOptions);
        Map<String, Object> manifest = readManifest(split);
        Map<String, Object> manifestCollections = manifestCollections(manifest);

        for (String collection : requested) {
            assertEquals(rows(singleRoot, collection),
                    readNdjson(artifactDir(split).resolve((String) asMap(
                            manifestCollections.get(collection)).get("file"))),
                    "C7 owner doc §3.2: split rows equal single JSON rows (order + content): " + collection);
        }
        Set<String> rootCollections = new LinkedHashSet<>(singleRoot.keySet());
        rootCollections.removeAll(META_KEYS);
        assertEquals(rootCollections, manifestCollections.keySet(),
                "C7 owner doc §3.2: manifest collection set equals root collection set");
    }

    // ===== C8 确定性 =====

    @Test
    void c8_determinism() throws IOException {
        String indexId = "contract-c8";
        indexTestProject(indexId);

        ExportOptions splitOptions = options("symbols", "dependencies");
        splitOptions.setSplit(true);
        ExportResultDTO first = exporter.exportIndex(indexId, splitOptions);
        ExportResultDTO second = exporter.exportIndex(indexId, splitOptions);

        // 目录名含时间戳，不参与比较；manifest 与每个 NDJSON 的内容必须字节级一致。
        byte[] firstManifest = Files.readAllBytes(artifactDir(first).resolve("manifest.json"));
        byte[] secondManifest = Files.readAllBytes(artifactDir(second).resolve("manifest.json"));
        assertTrue(Arrays.equals(firstManifest, secondManifest),
                "C8 owner doc §3.1: manifest byte-identical across two split exports");
        for (String collection : List.of("symbols", "dependencies")) {
            byte[] firstRows = Files.readAllBytes(artifactDir(first).resolve(collection + ".ndjson"));
            byte[] secondRows = Files.readAllBytes(artifactDir(second).resolve(collection + ".ndjson"));
            assertTrue(Arrays.equals(firstRows, secondRows),
                    "C8 owner doc §3.1: NDJSON byte-identical across two split exports: " + collection);
        }

        String firstJson = exporter.exportIndex(indexId, options("symbols")).getSingleJson();
        String secondJson = exporter.exportIndex(indexId, options("symbols")).getSingleJson();
        assertEquals(firstJson, secondJson,
                "C8 owner doc §3.1: single JSON byte-identical across two exports");
    }

    // ===== C9 空集合 =====

    @Test
    void c9_emptyCollections() throws IOException {
        String indexId = "contract-c9-empty";
        ExportResultDTO single = exporter.exportIndex(indexId, new ExportOptions());
        Map<String, Object> root = parse(single.getSingleJson());
        for (String collection : COLLECTIONS) {
            List<Map<String, Object>> rows = rows(root, collection);
            assertTrue(rows.isEmpty(),
                    "C9 owner doc §3.2: empty index yields [] for " + collection);
        }

        ExportOptions splitOptions = new ExportOptions();
        splitOptions.setSplit(true);
        ExportResultDTO split = exporter.exportIndex(indexId, splitOptions);
        Map<String, Object> collections = manifestCollections(readManifest(split));
        assertEquals(new LinkedHashSet<>(COLLECTIONS), new LinkedHashSet<>(collections.keySet()),
                "C9 owner doc §3.2: empty split still lists all collections");
        for (String collection : COLLECTIONS) {
            Map<String, Object> info = asMap(collections.get(collection));
            assertEquals(0, intValue(info.get("rows")),
                    "C9 owner doc §3.2: empty collection rows=0: " + collection);
            Path file = artifactDir(split).resolve((String) info.get("file"));
            assertTrue(Files.exists(file), "C9 owner doc §3.2: empty NDJSON file written: " + collection);
            assertEquals(0L, Files.size(file),
                    "C9 owner doc §3.2: empty NDJSON file has zero bytes: " + collection);
        }
    }

    // ===== C10 debug 字段集 =====

    @Test
    void c10_debugFieldSet() {
        String indexId = "contract-c10";
        indexTestProject(indexId);

        Map<String, Object> plainRoot = parse(exporter.exportIndex(indexId, options("symbols", "files", "dependencies")).getSingleJson());
        ExportOptions debugOptions = options("symbols", "files", "dependencies");
        debugOptions.setDebug(true);
        Map<String, Object> debugRoot = parse(exporter.exportIndex(indexId, debugOptions).getSingleJson());

        for (String collection : List.of("symbols", "files")) {
            for (Map<String, Object> row : rows(plainRoot, collection)) {
                assertEquals(expectedRowFields(collection, false), row.keySet(),
                        "C10 owner doc §3.3: debug=false row key set: " + collection);
            }
            for (Map<String, Object> row : rows(debugRoot, collection)) {
                assertEquals(expectedRowFields(collection, true), row.keySet(),
                        "C10 owner doc §3.3: debug=true row key set: " + collection);
            }
        }
        // 无 debug 字段的集合：debug 前后键集不变。
        assertEquals(rows(plainRoot, "dependencies"), rows(debugRoot, "dependencies"),
                "C10 owner doc §3.3: collections without debug fields are unchanged");
    }

    // ===== C11 升级棘轮 =====

    @Test
    void c11_contractRatchet() {
        // 棘轮：刻意引用生产常量做对拍（不是从它们推导期望值）。任何集合新增/删除/改名、
        // 版本变化或裁剪集变化都会让本用例变红，迫使同时更新 owner doc 与版本裁定。
        assertEquals(CURRENT_FORMAT_VERSION, ICodeIndexExporter.FORMAT_VERSION,
                "C11 owner doc §3.5: FORMAT_VERSION changed - update owner doc and version decision");
        assertEquals(COLLECTIONS, new ArrayList<>(CodeIndexExporter.ALL_COLLECTIONS),
                "C11 owner doc §3.2: collection list changed - update owner doc and tests");
        assertEquals(Set.of("usageCount"), CAPABILITY_TRIMMED_SYMBOL_FIELDS,
                "C11 owner doc §3.3: capability trim set changed - update owner doc and tests");
        assertEquals(META_KEYS, Set.of("format", "formatVersion", "indexId"),
                "C11 owner doc §3.2: root meta keys changed");
        assertEquals(MANIFEST_KEYS, Set.of("format", "formatVersion", "indexId", "collections"),
                "C11 owner doc §3.2: manifest keys changed");
        assertEquals(COLLECTIONS.size(), DEFAULT_ROW_FIELDS.size(),
                "C11 owner doc §3.3: row whitelist must cover all 13 collections");
    }

    // ===== C12 GraphQL 入口接线 =====

    @Test
    @SuppressWarnings("unchecked")
    void c12_graphqlEntryWiring() {
        String indexId = "contract-c12";
        indexTestProject(indexId);

        Map<String, Object> data = new HashMap<>();
        data.put("indexId", indexId);
        ApiResponse<?> resp = rpc("NopCodeIndex__exportIndex", GraphQLOperationType.query, data);
        assertTrue(resp.isOk(), "C12 owner doc §3.4: exportIndex query should succeed: " + resp.getMsg());

        Map<String, Object> result = (Map<String, Object>) resp.getData();
        assertEquals(CURRENT_FORMAT_VERSION, intValue(result.get("formatVersion")),
                "C12 owner doc §3.4: DTO formatVersion through GraphQL");
        Map<String, Object> root = parse((String) result.get("singleJson"));
        Set<String> expectedKeys = new LinkedHashSet<>(META_KEYS);
        expectedKeys.addAll(COLLECTIONS);
        assertEquals(expectedKeys, root.keySet(),
                "C12 owner doc §3.4: default GraphQL options export all 13 collections "
                        + "(BizModel -> ICodeIndexService -> ICodeIndexExporter wiring)");
    }

    // ===== 辅助 =====

    private ApiResponse<?> rpc(String operation, GraphQLOperationType type, Map<String, Object> data) {
        ApiRequest<Map<String, Object>> request = new ApiRequest<>();
        request.setData(data);
        IGraphQLExecutionContext ctx = graphQLEngine.newRpcContext(type, operation, request);
        return FutureHelper.syncGet(graphQLEngine.executeRpcAsync(ctx));
    }

    private void indexTestProject(String indexId) {
        Map<String, Object> data = new HashMap<>();
        data.put("indexId", indexId);
        data.put("directoryPath", TEST_PROJECT_PATH);
        data.put("filePattern", "**/*.java");
        ApiResponse<?> resp = rpc("NopCodeIndex__indexDirectory", GraphQLOperationType.mutation, data);
        assertTrue(resp.isOk(), "Indexing should succeed: " + resp.getMsg());
    }

    private static ExportOptions options(String... collections) {
        ExportOptions options = new ExportOptions();
        options.setCollections(Arrays.asList(collections));
        return options;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parse(String json) {
        return (Map<String, Object>) JsonTool.parse(json);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(Map<String, Object> root, String collection) {
        Object value = root.get(collection);
        assertNotNull(value, "collection must be present: " + collection);
        return (List<Map<String, Object>>) value;
    }

    private static Map<String, Object> manifestCollections(Map<String, Object> manifest) {
        return asMap(manifest.get("collections"));
    }

    private static Path artifactDir(ExportResultDTO result) {
        assertNotNull(result.getArtifactDir(), "split export must populate artifactDir");
        return Paths.get(result.getArtifactDir());
    }

    private static Map<String, Object> readManifest(ExportResultDTO result) throws IOException {
        return parse(Files.readString(artifactDir(result).resolve("manifest.json"), StandardCharsets.UTF_8));
    }

    /**
     * 读取 NDJSON 并同时校验行格式：UTF-8、无空行、文件以 LF 结尾。返回每个非空行的 JSON 对象。
     */
    private static List<Map<String, Object>> readNdjson(Path file) throws IOException {
        String text = Files.readString(file, StandardCharsets.UTF_8);
        List<Map<String, Object>> out = new ArrayList<>();
        if (text.isEmpty()) {
            return out;
        }
        assertTrue(text.endsWith("\n"), "NDJSON must end with LF: " + file);
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length - 1; i++) {
            assertFalse(lines[i].isEmpty(), "NDJSON must not contain blank lines: " + file);
            out.add(parse(lines[i]));
        }
        return out;
    }

    private static int intValue(Object value) {
        return ((Number) value).intValue();
    }

    private static Set<String> expectedRowFields(String collection, boolean debug) {
        Set<String> expected = new LinkedHashSet<>(DEFAULT_ROW_FIELDS.get(collection));
        if (debug) {
            expected.addAll(DEBUG_EXTRA_FIELDS.getOrDefault(collection, Set.of()));
        }
        if ("symbols".equals(collection)) {
            expected.removeAll(CAPABILITY_TRIMMED_SYMBOL_FIELDS);
        }
        return expected;
    }

    private static Map<String, Set<String>> defaultRowFields() {
        Map<String, Set<String>> map = new LinkedHashMap<>();
        map.put("files", set("id", "filePath", "language", "lineCount", "fileHash", "packageName"));
        map.put("symbols", set("id", "symbolId", "indexId", "symbolKey", "keyVersion", "kind", "name",
                "qualifiedName", "accessModifier", "deprecated", "documentation", "line", "column",
                "endLine", "endColumn", "parentId", "declaringSymbolId", "superClassName", "signature",
                "returnType", "fieldType", "filePath", "language", "isExported", "isAsync",
                "typeParameters", "usageCount"));
        map.put("calls", set("id", "callerId", "calleeId", "fileId", "line", "column", "callType",
                "provenance", "confidence"));
        map.put("inheritances", set("id", "subTypeId", "superTypeId", "superTypeQualifiedName",
                "relationType", "provenance"));
        map.put("annotationUsages", set("id", "annotationTypeId", "annotationTypeQualifiedName",
                "annotatedSymbolId", "attributes", "line", "column", "provenance"));
        map.put("usages", set("id", "kind", "symbolId", "fileId", "enclosingSymbolId", "line",
                "column", "provenance"));
        map.put("dependencies", set("id", "sourceFilePath", "targetFilePath", "importStatement", "resolved"));
        map.put("resourceDependencies", set("id", "fromPath", "toPath", "edgeType", "deltaLayer",
                "layerPriority", "moduleId", "resolved", "heuristic", "extractorId"));
        map.put("semanticEdges", set("id", "sourceSymbolId", "targetSymbolId", "directed",
                "relationType", "confidence", "confidenceScore", "rationale", "extractorId", "provenance"));
        map.put("routes", set("httpMethod", "routePath", "handlerSymbolId", "handlerQualifiedName"));
        map.put("flows", set("id", "name", "entryPointId", "depth", "symbolCount", "fileSpread",
                "externalScore", "securityScore", "testGap", "depthScore", "overallScore"));
        map.put("dataFlows", set("id", "enclosingSymbolId", "varName", "defSiteKind", "defSymbolId",
                "defLine", "defColumn", "useSymbolId", "useLine", "useColumn", "flowKind", "provenance"));
        map.put("unresolvedRefs", set("id", "fromSymbolId", "referenceName", "referenceKind", "line",
                "column", "candidates", "status", "resolvedTargetId"));
        return map;
    }

    private static Map<String, Set<String>> debugExtraFields() {
        Map<String, Set<String>> map = new LinkedHashMap<>();
        map.put("files", set("sourceCode", "imports", "lastModified", "fileSize"));
        map.put("symbols", set("modifiers", "rawReturnType", "rawFieldType", "extData"));
        return map;
    }

    private static Set<String> set(String... names) {
        return new LinkedHashSet<>(Arrays.asList(names));
    }

    private static void deleteRecursively(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(dir)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }
}
