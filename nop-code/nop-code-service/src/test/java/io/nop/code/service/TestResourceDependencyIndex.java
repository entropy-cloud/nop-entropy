package io.nop.code.service;

import io.nop.api.core.beans.FilterBeans;
import io.nop.api.core.beans.query.QueryBean;
import io.nop.code.dao.entity.NopCodeIndex;
import io.nop.code.dao.entity.NopResourceDependency;
import io.nop.code.api.dto.ExportOptions;
import io.nop.code.api.dto.ExportResultDTO;
import io.nop.code.service.graph.ICodeIndexExporter;
import io.nop.code.service.api.ICodeIndexService;
import io.nop.code.service.api.IResourceDependencyIndexService;
import io.nop.code.service.impl.ResourceDependencyIndexService;
import io.nop.dao.api.IDaoProvider;
import io.nop.dao.api.IEntityDao;
import io.nop.autotest.junit.JunitAutoTestCase;
import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI1 资源依赖索引单元测试（plan 2610 Phase 2）：
 * 断言 (a) 依赖集被消费为边且非空（接线验证）；(b) deltaLayer/layerPriority 映射正确（静态映射单测）；
 * (c) 损坏模型 → self-edge（resolved=false, extractorId=load-failure），遍历不中断；
 * (d) 不可解析引用 → resolved=false 边存在（诚实信封）。
 *
 * 遍历走物理目录（与 CodeIndexService.indexDirectory 既有测试同一模式；
 * 测试 VFS 的 classpath 挂载目录不支持 depthIterator 枚举）。
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestResourceDependencyIndex extends JunitAutoTestCase {

    private static final String INDEX_ID = "test-res-dep-index";
    private static final String VFS_BASE_PATH = "/resdep-models/base.xmeta";

    @Inject
    IResourceDependencyIndexService resourceDependencyIndexService;

    @Inject
    IDaoProvider daoProvider;

    @Inject
    ICodeIndexService codeIndexService;

    @Inject
    ICodeIndexExporter codeIndexExporter;

    private String fixtureDir() {
        return Path.of("src/test/resources/resdep-models").toAbsolutePath().normalize().toString();
    }

    private void ensureIndexEntity() {
        IEntityDao<NopCodeIndex> dao = daoProvider.daoFor(NopCodeIndex.class);
        if (dao.getEntityById(INDEX_ID) == null) {
            NopCodeIndex index = new NopCodeIndex();
            index.setId(INDEX_ID);
            index.setName(INDEX_ID);
            index.setRootPath(fixtureDir());
            index.setLanguage("MIXED");
            index.setStatus("INDEXING");
            dao.saveEntity(index);
        }
    }

    private List<NopResourceDependency> findEdges(String field, String value) {
        QueryBean query = new QueryBean();
        query.addFilter(FilterBeans.eq("indexId", INDEX_ID));
        query.addFilter(FilterBeans.eq(field, value));
        return daoProvider.daoFor(NopResourceDependency.class).findAllByQuery(query);
    }

    private boolean endsWith(NopResourceDependency e, String field, String suffix) {
        String v = "fromPath".equals(field) ? e.getFromPath() : e.getToPath();
        return v != null && v.endsWith(suffix);
    }

    @Test
    public void testResourceDependencyIndexing() {
        ensureIndexEntity();

        int edgeCount = resourceDependencyIndexService.indexResourceDependencies(INDEX_ID, fixtureDir());
        assertTrue(edgeCount > 0, "依赖集应被消费为非空边集合（接线验证），实际 edgeCount=" + edgeCount);

        List<NopResourceDependency> all = daoProvider.daoFor(NopResourceDependency.class)
                .findAllByQuery(new QueryBean().addFilter(FilterBeans.eq("indexId", INDEX_ID)));

        // (a) child 相对 x:extends base → LOADER_REF 边，resolved=true
        assertTrue(all.stream().anyMatch(e ->
                        endsWith(e, "fromPath", "child.xmeta")
                                && endsWith(e, "toPath", "base.xmeta")
                                && "LOADER_REF".equals(e.getEdgeType())
                                && Boolean.TRUE.equals(e.getResolved())),
                "应存在 child→base 的 LOADER_REF resolved 边，实际全部边: " + dumpEdges(all));

        // (c)(d) 损坏模型：x:extends 指向不存在资源 → 加载失败 → self-edge resolved=false（诚实信封）
        assertTrue(all.stream().anyMatch(e ->
                        endsWith(e, "fromPath", "broken.xmeta")
                                && endsWith(e, "toPath", "broken.xmeta")
                                && Boolean.FALSE.equals(e.getResolved())
                                && "load-failure".equals(e.getExtractorId())),
                "应存在 broken 的 self-edge（resolved=false, extractorId=load-failure），实际: " + dumpEdges(all));

        // 所有边 deltaLayer 属性非空（非 Delta 资源记 base）
        assertTrue(all.stream().allMatch(e -> e.getDeltaLayer() != null && !e.getDeltaLayer().isEmpty()));

        // 增量重建：变更 child → 其出边先删后重建，仍指向 base
        String childPath = all.stream().filter(e -> endsWith(e, "fromPath", "child.xmeta"))
                .findFirst().orElseThrow().getFromPath();
        int rebuilt = resourceDependencyIndexService.rebuildEdgesForChangedPaths(INDEX_ID, List.of(childPath));
        assertTrue(rebuilt > 0, "增量重建应重新产出 child 的出边");
        assertTrue(daoProvider.daoFor(NopResourceDependency.class)
                        .findAllByQuery(new QueryBean().addFilter(FilterBeans.eq("indexId", INDEX_ID)))
                        .stream().anyMatch(e -> endsWith(e, "fromPath", "child.xmeta")
                                && endsWith(e, "toPath", "base.xmeta") && Boolean.TRUE.equals(e.getResolved())),
                "重建后 child→base 边应存在");
    }

    private String dumpEdges(List<NopResourceDependency> edges) {
        return edges.stream()
                .map(e -> e.getFromPath() + " -> " + e.getToPath()
                        + " [" + e.getEdgeType() + "/" + e.getDeltaLayer() + "/resolved=" + e.getResolved() + "]")
                .toList().toString();
    }

    @Test
    public void testDeltaLayerExtraction() {
        assertEquals(null, ResourceDependencyIndexService.extractDeltaLayer("/nop/test/resdep/base.beans.xml"));
        assertEquals("L001", ResourceDependencyIndexService.extractDeltaLayer("/_delta/L001/nop/test/x.beans.xml"));
        assertEquals("dev", ResourceDependencyIndexService.extractDeltaLayer("/_delta/dev/a/b.orm.xml"));
    }

    @Test
    public void testLayerPriorityMapping() {
        // L\d+ 层按数字升序在前，非 L 层按字典序其后，Base = 最大层序 + 1
        Map<String, Integer> priorities = ResourceDependencyIndexService.buildLayerPriorities(
                Set.of("L002", "L010", "L001", "dev"));
        assertEquals(1, priorities.get("L001"));
        assertEquals(2, priorities.get("L002"));
        assertEquals(3, priorities.get("L010"));
        assertEquals(4, priorities.get("dev"));
        assertEquals(5, priorities.get("base"));

        // 无 Delta 层时 Base 层序为 1
        Map<String, Integer> onlyBase = ResourceDependencyIndexService.buildLayerPriorities(Set.of());
        assertEquals(1, onlyBase.get("base"));
    }

    @Test
    public void testModuleIdResolution() {
        assertEquals("nop", ResourceDependencyIndexService.resolveModuleId("/nop/test/resdep/base.beans.xml"));
        // WI12/plan 2635：file: URI 先剥离 scheme，分区键对文件系统根索引同样成立
        assertEquals("nop", ResourceDependencyIndexService.resolveModuleId("file:/nop/test/resdep/base.beans.xml"));
        assertEquals(null, ResourceDependencyIndexService.resolveModuleId("/root.xml"));
        assertEquals(null, ResourceDependencyIndexService.resolveModuleId("relative/path.xml"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testDeleteIndexCleansResourceDependencies() {
        ensureIndexEntity();
        int edgeCount = resourceDependencyIndexService.indexResourceDependencies(INDEX_ID, fixtureDir());
        assertTrue(edgeCount > 0);

        codeIndexService.deleteIndex(INDEX_ID);

        assertTrue(daoProvider.daoFor(NopResourceDependency.class)
                .findAllByQuery(new QueryBean().addFilter(FilterBeans.eq("indexId", INDEX_ID))).isEmpty(),
                "deleteIndex 后资源依赖边应清空（12→13 实体生命周期契约）");
        assertTrue(daoProvider.daoFor(NopCodeIndex.class).getEntityById(INDEX_ID) == null);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testExportIndexContainsResourceDependencies() {
        ensureIndexEntity();
        resourceDependencyIndexService.indexResourceDependencies(INDEX_ID, fixtureDir());

        ExportOptions options = new ExportOptions();
        options.setCollections(java.util.Arrays.asList("resourceDependencies"));
        ExportResultDTO result = codeIndexExporter.exportIndex(INDEX_ID, options);
        assertNotNull(result.getSingleJson());

        Map<String, Object> root = (Map<String, Object>) io.nop.core.lang.json.JsonTool.parse(result.getSingleJson());
        List<Map<String, Object>> rows = (List<Map<String, Object>>) root.get("resourceDependencies");
        assertFalse(rows == null || rows.isEmpty(), "exportIndex 应导出 resourceDependencies 集合");
        assertTrue(rows.stream().anyMatch(r ->
                String.valueOf(r.get("fromPath")).endsWith("child.xmeta")
                        && String.valueOf(r.get("toPath")).endsWith("base.xmeta")
                        && "LOADER_REF".equals(r.get("edgeType"))),
                "导出行应含 child→base 边，实际: " + rows);
    }

    @Test
    public void testRebuildReverseDependencyOnToPathChange() {
        ensureIndexEntity();
        resourceDependencyIndexService.indexResourceDependencies(INDEX_ID, fixtureDir());

        IEntityDao<NopResourceDependency> dao = daoProvider.daoFor(NopResourceDependency.class);
        // child→base 的边住在 child 的行上：变更 base（toPath 命中）必须触发 child 出边的删除+重建
        List<NopResourceDependency> all = dao.findAllByQuery(new QueryBean().addFilter(FilterBeans.eq("indexId", INDEX_ID)));
        String basePath = all.stream().filter(e -> endsWith(e, "fromPath", "base.xmeta"))
                .findFirst().orElseThrow().getFromPath();

        int rebuilt = resourceDependencyIndexService.rebuildEdgesForChangedPaths(INDEX_ID, List.of(basePath));
        assertTrue(rebuilt > 0, "以变更路径为 toPath 的旧边所在 fromPath 资源应被重收集重建");

        List<NopResourceDependency> after = dao.findAllByQuery(new QueryBean().addFilter(FilterBeans.eq("indexId", INDEX_ID)));
        assertTrue(after.stream().anyMatch(e ->
                        endsWith(e, "fromPath", "child.xmeta")
                                && endsWith(e, "toPath", "base.xmeta")
                                && Boolean.TRUE.equals(e.getResolved())),
                "child→base 边应在 base 变更后被重建（反向依赖修复，不只断言 base 自身行）");
        // base 自身加载失败的旧 self-edge 不应残留（base 加载正常时）
        assertTrue(after.stream().noneMatch(e ->
                endsWith(e, "fromPath", "base.xmeta") && Boolean.FALSE.equals(e.getResolved())),
                "base 正常加载不应有 resolved=false 残留");
    }

    @Test
    public void testDeltaOverrideEdges() {
        ensureIndexEntity();
        int edgeCount = resourceDependencyIndexService.indexResourceDependencies(INDEX_ID, fixtureDir());
        assertTrue(edgeCount > 0);

        List<NopResourceDependency> all = daoProvider.daoFor(NopResourceDependency.class)
                .findAllByQuery(new QueryBean().addFilter(FilterBeans.eq("indexId", INDEX_ID)));
        String dump = dumpEdges(all);

        // (a) L001/L002 各一条 delta child → base child 边，layerPriority 按层序（L001=1, L002=2）
        for (String layer : new String[]{"L001", "L002"}) {
            final String ly = layer;
            assertTrue(all.stream().anyMatch(e ->
                            "DELTA_OVERRIDE".equals(e.getEdgeType())
                                    && endsWith(e, "fromPath", "_delta/" + ly + "/child.xmeta")
                                    && endsWith(e, "toPath", "/resdep-models/child.xmeta")
                                    && ly.equals(e.getDeltaLayer())
                                    && Boolean.TRUE.equals(e.getResolved())),
                    "应存在 " + ly + " 的 delta child→base 覆盖边，实际: " + dump);
        }
        assertTrue(all.stream().anyMatch(e ->
                        "DELTA_OVERRIDE".equals(e.getEdgeType())
                                && endsWith(e, "fromPath", "_delta/L001/child.xmeta")
                                && Integer.valueOf(1).equals(e.getLayerPriority())));
        assertTrue(all.stream().anyMatch(e ->
                        "DELTA_OVERRIDE".equals(e.getEdgeType())
                                && endsWith(e, "fromPath", "_delta/L002/child.xmeta")
                                && Integer.valueOf(2).equals(e.getLayerPriority())));

        // (b) 孤儿 delta（base 不存在）→ DELTA_OVERRIDE resolved=false（诚实信封，不静默丢弃）
        assertTrue(all.stream().anyMatch(e ->
                        "DELTA_OVERRIDE".equals(e.getEdgeType())
                                && endsWith(e, "fromPath", "_delta/L001/orphan.xmeta")
                                && Boolean.FALSE.equals(e.getResolved())),
                "孤儿 delta 应记 resolved=false 的 DELTA_OVERRIDE 边，实际: " + dump);

        // (c) L001/L002 两条覆盖边并存（fromPath 天然不同，唯一键不冲突）
        assertEquals(2, all.stream().filter(e ->
                "DELTA_OVERRIDE".equals(e.getEdgeType())
                        && endsWith(e, "fromPath", "child.xmeta")
                        && endsWith(e, "toPath", "/resdep-models/child.xmeta")).count(),
                "L001/L002 两条覆盖边应并存");

        // (d) 既有 LOADER_REF 断言零回退：child.xmeta 的 LOADER_REF 边仍在
        assertTrue(all.stream().anyMatch(e ->
                "LOADER_REF".equals(e.getEdgeType())
                        && endsWith(e, "fromPath", "/resdep-models/child.xmeta")
                        && endsWith(e, "toPath", "base.xmeta")),
                "泛化 addEdge 后 LOADER_REF 边不受影响，实际: " + dump);
    }
}
