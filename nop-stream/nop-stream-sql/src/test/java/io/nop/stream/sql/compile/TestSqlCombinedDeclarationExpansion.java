package io.nop.stream.sql.compile;

import io.nop.api.core.ioc.BeanContainer;
import io.nop.core.CoreConstants;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.lang.xml.XNode;
import io.nop.core.resource.impl.ClassPathResource;
import io.nop.ioc.api.IBeanContainerImplementor;
import io.nop.ioc.loader.BeanContainerBuilder;
import io.nop.stream.flow.assembly.SqlIrExpander;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 2648 Phase 4 (F-nop-stream-flow-02): a COMBINED declaration — a model-level
 * {@code <sql>} generator alongside a declared {@code <sqlTransform>} vertex and
 * transforms/edges — must expand successfully on the IR path.
 *
 * <p>Before the fix the expander collected the {@code <sqlTransform>} nodes BEFORE
 * {@code expandSqlModel} replaced the declared content; splicing the detached nodes
 * against the replaced edges threw "must have exactly one upstream edge, found 0"
 * for every combined declaration.
 *
 * <p>Semantics (legacy parity, expandSqlModel → expandSqlTransforms order): the
 * top-level generator wins — its product REPLACES the declared content (B4), and
 * {@code <sqlTransform>} vertices are discovered by re-scanning the POST-replacement
 * tree.
 */
public class TestSqlCombinedDeclarationExpansion {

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
        container = builder.build("sql-combined-decl-expansion");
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

    private static final String COMBINED_XML = "<stream xmlns:x=\"/nop/schema/xdsl.xdef\" "
            + "x:schema=\"/nop/schema/stream/stream.xdef\" "
            + "name=\"sql-combined-decl\" version=\"1\">"
            + "<sql sinkBean=\"testSink\">"
            + "<schemas><field name=\"ts\" type=\"bigint\"/>"
            + "<field name=\"item\" type=\"string\"/>"
            + "<field name=\"amount\" type=\"int\"/></schemas>"
            + "<source>SELECT item, sum(amount) AS total FROM orders GROUP BY item</source>"
            + "</sql>"
            + "<transforms>"
            + "<source id=\"events\" name=\"Events\" bean=\"orders\"/>"
            + "<sqlTransform id=\"agg\" name=\"TumbleSum\">"
            + "<schemas><field name=\"item\" type=\"string\"/></schemas>"
            + "<source>SELECT item FROM orders</source>"
            + "</sqlTransform>"
            + "<sink id=\"out\" name=\"Out\" bean=\"testSink\"/>"
            + "</transforms>"
            + "<edges>"
            + "<edge id=\"e0\" from=\"events\" to=\"agg\"/>"
            + "<edge id=\"e1\" from=\"agg\" to=\"out\"/>"
            + "</edges>"
            + "</stream>";

    @Test
    public void combinedSqlAndSqlTransformDeclarationExpandsWithoutFoundZero() {
        XNode node = XNode.parse(COMBINED_XML);
        XNode expanded = SqlIrExpander.expand(node);

        // no "found 0" typed failure — the combined declaration expands
        assertNotNull(expanded.childByTag("transforms"), "expanded model keeps transforms");
        assertNotNull(expanded.childByTag("edges"), "expanded model keeps edges");
        // the generator product replaces the declared content (B4); no unexpanded
        // SQL surface survives the expansion
        assertFalse(hasSqlSurface(expanded),
                "the expanded model must contain no unexpanded SQL surface");
    }

    private static boolean hasSqlSurface(XNode node) {
        if (node.childByTag("sql") != null) {
            return true;
        }
        XNode transforms = node.childByTag("transforms");
        if (transforms != null && transforms.getChildren() != null) {
            for (XNode t : transforms.getChildren()) {
                if ("sqlTransform".equals(t.getTagName())) {
                    return true;
                }
            }
        }
        return false;
    }

    @Test
    public void plainSqlTransformDeclarationStillSplices() {
        // sanity: the re-scan keeps the standalone <sqlTransform> path working
        String xml = "<stream xmlns:x=\"/nop/schema/xdsl.xdef\" "
                + "x:schema=\"/nop/schema/stream/stream.xdef\" "
                + "name=\"sql-frag-only\" version=\"1\">"
                + "<transforms>"
                + "<source id=\"events\" name=\"Events\" bean=\"orders\"/>"
                + "<sqlTransform id=\"agg\" name=\"TumbleSum\">"
                + "<schemas><field name=\"item\" type=\"string\"/></schemas>"
                + "<source>SELECT item FROM orders</source>"
                + "</sqlTransform>"
                + "<sink id=\"out\" name=\"Out\" bean=\"testSink\"/>"
                + "</transforms>"
                + "<edges>"
                + "<edge id=\"e0\" from=\"events\" to=\"agg\"/>"
                + "<edge id=\"e1\" from=\"agg\" to=\"out\"/>"
                + "</edges>"
                + "</stream>";
        XNode expanded = SqlIrExpander.expand(XNode.parse(xml));
        assertTrue(expanded.childByTag("transforms").getChildren().stream()
                        .noneMatch(c -> "sqlTransform".equals(c.getTagName())),
                "standalone <sqlTransform> must still splice away");
    }
}
