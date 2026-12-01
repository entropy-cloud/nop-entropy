package io.nop.stream.sql.compile;

import io.nop.api.core.ioc.BeanContainer;
import io.nop.core.CoreConstants;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.lang.xml.XNode;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.core.resource.impl.ClassPathResource;
import io.nop.core.lang.xml.parse.XNodeParser;
import io.nop.ioc.api.IBeanContainerImplementor;
import io.nop.ioc.loader.BeanContainerBuilder;
import io.nop.stream.core.assembly.AssemblyContext;
import io.nop.stream.core.environment.StreamExecutionEnvironment;
import io.nop.stream.flow.assembly.IrStreamLauncher;
import io.nop.stream.flow.assembly.SqlIrExpander;
import io.nop.stream.flow.model.StreamModel;
import io.nop.stream.sql.compile.testing.SqlTestSink;
import io.nop.xlang.xdsl.DslModelParser;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI9 (graph-ir roadmap) closure: the SQL surface runs END-TO-END on the IR-driven
 * compile path — {@code SqlIrExpander.expand} (compiler product XNode, no XML
 * read-back) → normalize → IrStreamLauncher.compile → env.executeCompiledJobGraph.
 * The committed alert rows equal the legacy E2E expectations (same beans, same
 * compiled functions, same composite sql-row-agg SPI resolver).
 */
public class TestSqlIrLaunchE2E {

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
        container = builder.build("sql-ir-launch-e2e");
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

    /**
     * The committed {@code sql-entry.stream.xml} fixture (a TUMBLE windowed
     * aggregate with the {@code <sql>} model generator) expands through
     * SqlIrExpander and executes on the IR path — the sink rows equal the legacy
     * {@code TestTumbleAggregateQueryE2E} expectations.
     */
    @Test
    public void sqlEntryFixtureRunsOnIrPath() throws Exception {
        var resource = VirtualFileSystem.instance().getResource(
                "/nop/stream/sql/test/sql-entry.stream.xml");
        XNode node = XNodeParser.instance().parseFromResource(resource);
        XNode expanded = SqlIrExpander.expand(node);
        assertTrue(expanded.childByTag("sql") == null,
                "the <sql> generator must be replaced by its product transforms");
        StreamModel model = (StreamModel) new DslModelParser().parseFromNode(expanded);

        SqlTestSink sink = (SqlTestSink) BeanContainer.instance().getBean("testSink");
        sink.getCollected().clear();

        var env = new StreamExecutionEnvironment();
        IrStreamLauncher.launch("sql-entry-ir", expanded, model, beanResolverCtx(), env);

        List<Map<String, Object>> rows = sink.getCollected().stream()
                .map(o -> (Map<String, Object>) o).collect(Collectors.toList());
        List<String> sorted = rows.stream()
                .map(r -> r.get("item") + "=" + r.get("total"))
                .sorted().collect(Collectors.toList());
        // identical expectations to the legacy tumble E2E (same fixture records)
        assertEquals(Arrays.asList("a=4", "b=2", "b=4", "c=1"), sorted,
                "IR launch must produce the legacy windowed-aggregate rows");
    }

    /**
     * The WI19 committed compiled product (no {@code <sql>} surface — already
     * ordinary transforms) normalizes directly and its IR shape is pinned.
     */
    @Test
    public void wi19CompiledProductNormalizesToPinnedIr() throws Exception {
        var resource = VirtualFileSystem.instance().getResource(
                "/nop/stream/sql/test/wi19-compiled-base.stream.xml");
        XNode node = XNodeParser.instance().parseFromResource(resource);
        var ir = io.nop.stream.flow.normalize.StreamModelNormalizer.normalize(node);
        List<String> ids = ir.getOperators().stream()
                .map(n -> n.getId() + ":" + n.getKind()).sorted()
                .collect(Collectors.toList());
        assertEquals(List.of("sflt:filter", "sproj:map"), ids,
                "the compiled product's operators normalize to their declared kinds");
    }
}
