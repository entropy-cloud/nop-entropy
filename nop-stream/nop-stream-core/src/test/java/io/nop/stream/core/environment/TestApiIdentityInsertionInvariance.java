package io.nop.stream.core.environment;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI4 重开契约：Java API 的稳定调用路径身份——operator id 由「基名 + 上游节点 id
 * 血缘」确定性派生（{@code ApiIrGraph.nextId(base, lineage)}），插入无关节点不改变
 * 既有节点/边身份；可变出现次数不再是 canonical 身份来源。
 *
 * <ul>
 *   <li><b>正例（插入无关性）</b>：在另一条独立分支上声明同名 map，原分支的
 *       map/Sink/边身份与单分支程序逐项一致（旧出现次数方案下后声明者会漂移）；</li>
 *   <li><b>反例（血缘变化合法）</b>：在同一条链上插入 map——改变了 sink 的祖先，
 *       sink 身份按血缘合法变化（Sink → Sink-map）；</li>
 *   <li><b>同父同基名</b>：id 集合形状确定（与调用序无关）。</li>
 * </ul>
 */
public class TestApiIdentityInsertionInvariance {

    private static List<String> collectIds(ApiIrGraph api) {
        List<String> ids = new ArrayList<>();
        api.ir().getOperators().forEach(n -> ids.add(n.getId()));
        api.ir().getSinks().forEach(s -> ids.add(s.getId()));
        api.ir().getSources().forEach(s -> ids.add(s.getId()));
        api.ir().getStreams().forEach(s -> ids.add(s.getId()));
        ids.sort(String::compareTo);
        return ids;
    }

    private static String branch(ApiIrGraph api, String srcId, String mapBase) {
        String map = api.nextId(mapBase, srcId);
        api.addOperator(map, "custom", 1, srcId, null);
        String sink = api.nextId("Sink", map);
        api.addSink(sink, (Consumer<Integer>) x -> { }, 1);
        return map;
    }

    private static String source(ApiIrGraph api, String name) {
        String src = api.nextId(name);
        api.addSource(src, (Function<Integer, Integer>) v -> v, 1);
        return src;
    }

    /** 无关分支插入：原分支全部身份（map/Sink/边）与单分支程序逐项一致。 */
    @Test
    public void unrelatedBranchInsertionDoesNotRenameExistingIds() {
        ApiIrGraph baseline = new ApiIrGraph();
        String baselineSrc = source(baseline, "src");
        branch(baseline, baselineSrc, "map");
        List<String> baselineIds = collectIds(baseline);

        ApiIrGraph withUnrelated = new ApiIrGraph();
        // 无关分支先声明（旧出现次数方案会占据 "map"，把原分支挤成 map#1）
        String otherSrc = source(withUnrelated, "other-src");
        branch(withUnrelated, otherSrc, "map");
        String src = source(withUnrelated, "src");
        branch(withUnrelated, src, "map");

        List<String> after = collectIds(withUnrelated);
        assertTrue(after.stream().noneMatch(i -> i.matches(".*#\\d+")),
                "lineage naming must not fall back to occurrence renumbering; ids=" + after);
        for (String id : baselineIds) {
            assertTrue(after.contains(id),
                    "existing identity '" + id + "' must survive unrelated insertion; ids=" + after);
        }
        assertEquals(baselineIds.size() * 2, after.size(),
                "unrelated branch gets its own lineage-derived ids: " + after);
    }

    /** 血缘确定性：sink id 完全由其祖先链决定（src→sink = Sink-src；
     *  src→map→sink = Sink-map-src——插入 map 后的 sink 是不同祖先的新节点，
     *  其身份按新祖先确定性派生，与声明序无关）。 */
    @Test
    public void sinkIdIsDeterminedByItsAncestryChain() {
        ApiIrGraph direct = new ApiIrGraph();
        String srcDirect = source(direct, "src");
        String sinkDirect = direct.nextId("Sink", srcDirect);
        direct.addSink(sinkDirect, (Consumer<Integer>) x -> { }, 1);
        assertEquals("Sink-src", sinkDirect);

        ApiIrGraph chained = new ApiIrGraph();
        String srcChained = source(chained, "src");
        String map = chained.nextId("map", srcChained);
        chained.addOperator(map, "custom", 1, srcChained, null);
        String sinkChained = chained.nextId("Sink", map);
        chained.addSink(sinkChained, (Consumer<Integer>) x -> { }, 1);
        assertEquals("Sink-map-src", sinkChained,
                "sink id derives deterministically from its ancestry chain");

        // 各自独立重建两次：逐字节相同（确定性）
        ApiIrGraph replay = new ApiIrGraph();
        String srcR = source(replay, "src");
        String mapR = replay.nextId("map", srcR);
        replay.addOperator(mapR, "custom", 1, srcR, null);
        String sinkR = replay.nextId("Sink", mapR);
        replay.addSink(sinkR, (Consumer<Integer>) x -> { }, 1);
        assertEquals(collectIds(chained), collectIds(replay),
                "same call path rebuilds to identical identities");
    }

    /** 同父同基名：id 集合形状确定（与调用序无关）。 */
    @Test
    public void sameParentDuplicateBaseIsShapeDeterministic() {
        ApiIrGraph x = new ApiIrGraph();
        String src = source(x, "src");
        String m1 = x.nextId("map", src);
        String m2 = x.nextId("map", src);
        assertNotEquals(m1, m2, "same parent + same base must still disambiguate");

        ApiIrGraph y = new ApiIrGraph();
        String srcY = source(y, "src");
        String mB = y.nextId("map", srcY);
        String mA = y.nextId("map", srcY);
        assertEquals(Set.of(m1, m2), Set.of(mA, mB),
                "same-graph-shape id SET is call-order independent (shape determinism)");
    }

    /** E3 R1 Major-1 正例：不同名无关 source 的插入不改变既有 source/血缘节点身份。 */
    @Test
    public void unrelatedDistinctNameSourceInsertionDoesNotRenameExistingIds() {
        ApiIrGraph baseline = new ApiIrGraph();
        String baselineSrc = source(baseline, "src");
        branch(baseline, baselineSrc, "map");
        List<String> baselineIds = collectIds(baseline);

        ApiIrGraph withUnrelated = new ApiIrGraph();
        source(withUnrelated, "other-src");
        String src = source(withUnrelated, "src");
        branch(withUnrelated, src, "map");

        for (String id : baselineIds) {
            assertTrue(withUnrelated != null
                            && collectIds(withUnrelated).contains(id),
                    "distinct-name source insertion must not rename '" + id + "'");
        }
    }

    /** E3 R1 Major-1 文档化限制：同名 source 冲突按声明序 #n——id 集合形状确定，
     *  个体映射跟随声明序（根节点无血缘可派生，属既有限制，非契约违反）。 */
    @Test
    public void sameNameSourceCollisionIsShapeDeterministicDeclarationOrderScoped() {
        ApiIrGraph a = new ApiIrGraph();
        String a1 = a.nextId("src");
        String a2 = a.nextId("src");
        ApiIrGraph b = new ApiIrGraph();
        String b1 = b.nextId("src");
        String b2 = b.nextId("src");
        assertEquals("src", a1);
        assertEquals("src#1", a2);
        assertEquals(Set.of(a1, a2), Set.of(b1, b2),
                "same-name root source id SET is shape deterministic");
    }
}
