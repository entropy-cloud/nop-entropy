package io.nop.code.service;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.autotest.junit.JunitAutoTestCase;
import io.nop.code.core.resdep.ResourceEdgeFact;
import io.nop.code.service.adapter.FluxViewEdgeExtractor;
import io.nop.code.service.adapter.OrmRefEdgeExtractor;
import io.nop.core.resource.IResource;
import io.nop.core.resource.VirtualFileSystem;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2649 Phase 3：
 * (a) F-nop-code-service-11 / plan Baseline：SLASH_REF_PATTERN 收窄 ——
 *     完整 method 形态 `@query:Biz__method` 不得再经 `$` 斜杠分支产出
 *     verb=`Biz__method` 伪边；真斜杠形式 `@mutation:save/id` 保持有效。
 * (b) F-nop-code-dao-api-core（orm-ref）：resolveXmeta 排除 _delta 副本并确定性选择
 *     —— 指纹不随 collectedPaths 迭代顺序漂移。
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestEdgeExtractorHardening extends JunitAutoTestCase {

    private String fixtureDir() {
        return Path.of("src/test/resources/resdep-models").toAbsolutePath().normalize().toString();
    }

    private String url(String absPath) {
        return "file:" + absPath;
    }

    @Test
    public void testSlashRefNoBizMethodPseudoEdge() {
        IResource view = VirtualFileSystem.instance()
                .getResource(url(fixtureDir() + "/demo.view.xml"));
        Set<String> collected = Set.of(url(fixtureDir() + "/demo.xbiz"));
        FluxViewEdgeExtractor extractor = new FluxViewEdgeExtractor();
        List<ResourceEdgeFact> facts = extractor.extract(view, null, collected);

        String dump = facts.stream()
                .map(f -> f.getEdgeType() + ":" + f.getSlotName() + "->" + f.getToPath()
                        + "[resolved=" + f.isResolved() + "]")
                .toList().toString();

        // 伪边：verb=完整 method 形态（含 `__` 分隔符）
        assertFalse(facts.stream().anyMatch(f ->
                        f.getSlotName() != null && f.getSlotName().contains("__demo__")),
                "BIZ__method 完整形态不得再产生 verb=Biz__method 伪边，实际: " + dump);
        assertFalse(facts.stream().anyMatch(f ->
                        f.getToPath() != null && f.getToPath().endsWith("#demo__demoQuery")),
                "demo.xbiz#demo__demoQuery 伪边必须消除，实际: " + dump);
        assertFalse(facts.stream().anyMatch(f ->
                        f.getToPath() != null && f.getToPath().endsWith("#demo__demoAction")),
                "demo.xbiz#demo__demoAction 伪边必须消除，实际: " + dump);

        // 真边保留：完整形态 + 斜杠形式
        assertTrue(facts.stream().anyMatch(f ->
                        "BIZ_REF".equals(f.getEdgeType()) && "demo__demoQuery".equals(f.getSlotName())
                                && f.isResolved()),
                "完整形态 biz-ref 边必须保留，实际: " + dump);
        assertTrue(facts.stream().anyMatch(f ->
                        "BIZ_REF".equals(f.getEdgeType()) && "demo__save".equals(f.getSlotName())
                                && f.isResolved()),
                "斜杠形式 @mutation:save/id 边必须保留，实际: " + dump);
    }

    /**
     * F-nop-code-service-15：嵌套 `then` 不得重复遍历——每个父子链只产一条 FLOW 事实，
     * 无重复项（修复前深层步骤被访问 2^深度 次）。
     */
    @Test
    public void testNestedThenFlowEdgesNoDuplicates() throws Exception {
        Path tmpDir = Path.of("..", "..", "_tmp", "plan-2649").toAbsolutePath().normalize();
        Files.createDirectories(tmpDir);
        Path view = tmpDir.resolve("nested-flow.view.xml");
        Files.writeString(view, "<view bizObjName=\"demo\" x:schema=\"/nop/schema/xui/xview.xdef\" "
                + "xmlns:x=\"/nop/schema/xdsl.xdef\">\n"
                + "  <dialog id=\"d\">\n"
                + "    <action id=\"a1\" action=\"confirm\">\n"
                + "      <then>\n"
                + "        <action id=\"a2\" action=\"ajax\">\n"
                + "          <then>\n"
                + "            <action id=\"a3\" action=\"ajax\"/>\n"
                + "          </then>\n"
                + "        </action>\n"
                + "      </then>\n"
                + "    </action>\n"
                + "  </dialog>\n"
                + "</view>\n");

        IResource resource = VirtualFileSystem.instance().getResource(url(view.toString()));
        List<ResourceEdgeFact> facts = new FluxViewEdgeExtractor()
                .extract(resource, null, Set.of());

        List<String> flows = facts.stream()
                .filter(f -> "FLOW".equals(f.getEdgeType()))
                .map(ResourceEdgeFact::getToPath)
                .toList();

        assertEquals(List.of("a1#then#a2", "a2#then#a3"), flows,
                "嵌套 then 链必须恰好各产一条 FLOW 边且顺序稳定，实际: " + flows);
    }

    @Test
    public void testResolveXmetaExcludesDeltaAndIsDeterministic() throws Exception {
        // 合成 xbiz：schema bizObjName="child"（child.xmeta 同时存在 base 与 _delta/L001、L002 副本）
        Path tmpDir = Path.of("..", "..", "_tmp", "plan-2649").toAbsolutePath().normalize();
        Files.createDirectories(tmpDir);
        Path xbiz = tmpDir.resolve("child-ref.xbiz");
        Files.writeString(xbiz, "<biz x:schema=\"/nop/schema/biz/xbiz.xdef\" "
                + "xmlns:x=\"/nop/schema/xdsl.xdef\">\n"
                + "  <loaders>\n"
                + "    <loader name=\"childLoader\">\n"
                + "      <return>\n"
                + "        <schema bizObjName=\"child\">\n"
                + "          <props><prop name=\"f\" type=\"String\"/></props>\n"
                + "        </schema>\n"
                + "      </return>\n"
                + "    </loader>\n"
                + "  </loaders>\n"
                + "</biz>\n");

        String base = url(fixtureDir() + "/child.xmeta");
        String d1 = url(fixtureDir() + "/_delta/L001/child.xmeta");
        String d2 = url(fixtureDir() + "/_delta/L002/child.xmeta");

        OrmRefEdgeExtractor extractor = new OrmRefEdgeExtractor();
        IResource resource = VirtualFileSystem.instance().getResource(url(xbiz.toString()));

        // delta 优先的迭代顺序：修复前取首个命中 → 命中 _delta（指纹漂移）
        List<OrmRefEdgeExtractor.OrmRefEdge> edges =
                extractor.extract(resource, new LinkedHashSet<>(Arrays.asList(d1, d2, base)));

        String dump = edges.stream()
                .map(e -> e.toPath + "[resolved=" + e.resolved + "]").toList().toString();
        assertFalse(edges.stream().anyMatch(e -> e.toPath != null && e.toPath.contains("_delta")),
                "resolveXmeta 不得命中 _delta 副本，实际: " + dump);
        assertTrue(edges.stream().anyMatch(e -> (base + "#f").equals(e.toPath) && e.resolved),
                "schema prop 边应解析到 base child.xmeta#f，实际: " + dump);

        // 顺序无关的确定性：不同迭代顺序产边完全一致（指纹稳定）
        List<OrmRefEdgeExtractor.OrmRefEdge> reordered =
                extractor.extract(resource, new LinkedHashSet<>(Arrays.asList(base, d2, d1)));
        assertEquals(dump,
                reordered.stream().map(e -> e.toPath + "[resolved=" + e.resolved + "]").toList().toString(),
                "产边必须与 collectedPaths 迭代顺序无关（指纹稳定）");
    }
}
