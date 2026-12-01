package io.nop.stream.sql.compile;

import io.nop.api.core.ioc.BeanContainer;
import io.nop.core.CoreConstants;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.lang.xml.XNode;
import io.nop.core.resource.impl.ClassPathResource;
import io.nop.ioc.api.IBeanContainerImplementor;
import io.nop.ioc.loader.BeanContainerBuilder;
import io.nop.stream.core.assembly.AssemblyContext;
import io.nop.stream.core.environment.StreamExecutionEnvironment;
import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.flow.assembly.IrStreamLauncher;
import io.nop.stream.flow.assembly.SqlIrExpander;
import io.nop.stream.flow.model.StreamModel;
import io.nop.stream.sql.compile.testing.SqlTestSink;
import io.nop.xlang.xdsl.DslModelParser;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * WI9 (graph-ir roadmap) BLK-03 closure: the {@code <sqlTransform>} DECLARED inside
 * the {@code <transforms>} section runs END-TO-END on the IR-driven compile path —
 * {@code SqlIrExpander.expand} (BLK-03 fixed the discovery: the expander scans the
 * transforms section, not only the {@code <stream>} direct children) → normalize →
 * IrStreamLauncher.compile → env.executeCompiledJobGraph → sink rows.
 *
 * <p>Coverage matrix (plan Phase 9):
 * <ol>
 *   <li><b>Terminal wiring</b>: the windowed fragment's terminal feeds the declared
 *       downstream sink; final totals equal the legacy face
 *       ({@code TestSqlTransformE2E}).</li>
 *   <li><b>Fan-out</b>: one fragment terminal feeds TWO downstream nodes; both
 *       receive the aggregated rows.</li>
 *   <li><b>Typed fail-fast</b>: a fragment with zero upstream edges fails typed at
 *       expand time (never a silent skip into normalize).</li>
 * </ol>
 */
public class TestSqlTransformIrLaunchE2E {

    private static IBeanContainerImplementor container;

    @BeforeAll
    public static void init() {
        CoreInitialization.initializeTo(CoreConstants.INITIALIZER_PRIORITY_IOC - 1);
        BeanContainerBuilder builder = new BeanContainerBuilder(null);
        builder.addResource(new ClassPathResource(
                "classpath:_vfs/nop/stream/sql/test/sql-compile.beans.xml"));
        builder.addResource(new ClassPathResource(
                "classpath:_vfs/nop/stream/sql/beans/app-aggregator.beans.xml"));
        builder.addResource(new ClassPathResource(
                "classpath:_vfs/nop/stream/sql/beans/app-sql-compiler.beans.xml"));
        container = builder.build("sql-transform-ir-launch-e2e");
        container.start();
        BeanContainer.registerInstance(container);
    }

    @AfterAll
    public static void destroy() {
        if (container != null)
            container.stop();
        CoreInitialization.destroy();
        BeanContainer.registerInstance(null);
    }

    private static AssemblyContext beanResolverCtx() {
        return new AssemblyContext((ref, expectedType) ->
                BeanContainer.instance().getBean(ref));
    }

    private static final String FRAGMENT_XML = "<stream xmlns:x=\"/nop/schema/xdsl.xdef\" "
            + "x:schema=\"/nop/schema/stream/stream.xdef\" "
            + "name=\"%s\" version=\"1\">"
            + "<transforms>"
            + "<source id=\"events\" name=\"Events\" bean=\"orders\"/>"
            + "<sqlTransform id=\"agg\" name=\"TumbleSum\" emit=\"UPDATE\">"
            + "<schemas>"
            + "<field name=\"ts\" type=\"bigint\"/>"
            + "<field name=\"item\" type=\"string\"/>"
            + "<field name=\"amount\" type=\"int\"/>"
            + "</schemas>"
            + "<source>SELECT item, sum(amount) AS total FROM TUMBLE(events.ts, INTERVAL 5 SECOND) "
            + "WHERE amount > 0 GROUP BY item</source>"
            + "</sqlTransform>"
            + "<sink id=\"out\" name=\"Out\" bean=\"testSink\"/>"
            + "%s"
            + "</transforms>"
            + "<edges>"
            + "<edge id=\"e0\" from=\"events\" to=\"agg\"/>"
            + "<edge id=\"e1\" from=\"agg\" to=\"out\"/>"
            + "%s"
            + "</edges>"
            + "</stream>";

    private static void launchAndCollect(String jobName, String xml, String sinkBean) throws Exception {
        XNode node = XNode.parse(xml);
        XNode expanded = SqlIrExpander.expand(node);
        assertTrue(expanded.childByTag("transforms").getChildren().stream()
                        .noneMatch(c -> "sqlTransform".equals(c.getTagName())),
                "the <sqlTransform> vertex must be spliced away by the expander");
        StreamModel model = (StreamModel) new DslModelParser().parseFromNode(expanded);

        SqlTestSink sink = (SqlTestSink) BeanContainer.instance().getBean(sinkBean);
        sink.getCollected().clear();

        var env = new StreamExecutionEnvironment();
        IrStreamLauncher.launch(jobName, expanded, model, beanResolverCtx(), env);
    }

    /**
     * Terminal wiring: the fragment terminal feeds the declared sink; the final
     * totals equal the legacy face (window [0,5s) a=1+3, b=2; [10s,15s) b=4;
     * trailing [15s,20s) c=1 — same fixture records as TestSqlTransformE2E).
     */
    @Test
    public void sqlTransformTerminalFeedsDownstreamOnIrPath() throws Exception {
        launchAndCollect("sql-transform-ir-terminal", String.format(FRAGMENT_XML,
                "sql-transform-ir-terminal", "", ""), "testSink");

        SqlTestSink sink = (SqlTestSink) BeanContainer.instance().getBean("testSink");
        List<Map<String, Object>> rows = sink.getCollected().stream()
                .map(o -> (Map<String, Object>) o).collect(Collectors.toList());
        assertTrue(!rows.isEmpty(), "UPDATE emit must produce rows");

        Map<String, Object> finalTotals = new HashMap<>();
        for (Map<String, Object> r : rows) {
            finalTotals.put(String.valueOf(r.get("item")), r.get("total"));
        }
        assertEquals("4", String.valueOf(finalTotals.get("a")), () -> "rows: " + rows);
        assertEquals("4", String.valueOf(finalTotals.get("b")), () -> "rows: " + rows);
        assertEquals("1", String.valueOf(finalTotals.get("c")), () -> "rows: " + rows);
    }

    /**
     * Fan-out: the fragment terminal feeds TWO sinks — every declared downstream
     * edge retargets to the fragment terminal and both receive the rows.
     */
    @Test
    public void sqlTransformTerminalFansOutToBothSinks() throws Exception {
        String secondSink = "<sink id=\"outMirror\" name=\"OutMirror\" bean=\"testSinkMirror\"/>";
        String mirrorEdge = "<edge id=\"e2\" from=\"agg\" to=\"outMirror\"/>";
        launchAndCollect("sql-transform-ir-fanout", String.format(FRAGMENT_XML,
                "sql-transform-ir-fanout", secondSink, mirrorEdge), "testSink");

        SqlTestSink sink = (SqlTestSink) BeanContainer.instance().getBean("testSink");
        SqlTestSink mirror = (SqlTestSink) BeanContainer.instance().getBean("testSinkMirror");
        assertTrue(!sink.getCollected().isEmpty(), "primary sink receives the rows");
        assertEquals(sink.getCollected().size(), mirror.getCollected().size(),
                "the fan-out mirror sink receives the same row set");
        assertTrue(!mirror.getCollected().isEmpty(),
                "fan-out must actually deliver rows to the mirror (not only the primary)");
    }

    /**
     * Typed fail-fast: a declared fragment with NO upstream edge fails typed at
     * expand time — never a silent splice or a fall-through to normalize.
     */
    @Test
    public void sqlTransformWithoutUpstreamEdgeFailsTyped() {
        String noInEdge = String.format(FRAGMENT_XML, "sql-transform-ir-badedge",
                "<sink id=\"outOrphan\" name=\"OutOrphan\" bean=\"testSink\"/>",
                "<edge id=\"e3\" from=\"events\" to=\"outOrphan\"/>")
                .replaceAll("<edge id=\"e0\" from=\"events\" to=\"agg\"/>", "");
        XNode node = XNode.parse(noInEdge);
        StreamException ex = assertThrows(StreamException.class, () -> SqlIrExpander.expand(node),
                "fragment without exactly one upstream edge must fail typed");
        assertTrue(String.valueOf(ex.getMessage()).contains("sqlTransform"),
                "typed error points at the fragment vertex: " + ex.getMessage());
    }
}
