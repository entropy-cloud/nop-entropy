package io.nop.stream.fraud.scenario;

import io.nop.core.initialize.CoreInitialization;
import io.nop.core.CoreConstants;
import io.nop.stream.core.assembly.AssemblyContext;
import io.nop.stream.core.assembly.IrJobGraphCompiler;
import io.nop.stream.core.checkpoint.CheckpointConfig;
import io.nop.stream.core.environment.StreamExecutionEnvironment;
import io.nop.stream.core.jobgraph.JobGraph;
import io.nop.core.lang.xml.XNode;
import io.nop.stream.core.checkpoint.ProcessingGuarantee;
import io.nop.stream.flow.assembly.IrStreamLauncher;
import io.nop.stream.flow.model.StreamModel;
import io.nop.stream.runtime.execution.GraphModelCheckpointExecutor;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static io.nop.stream.fraud.scenario.ScenarioTestSupport.createS1Tables;
import static io.nop.stream.fraud.scenario.ScenarioTestSupport.newH2DataSource;
import static io.nop.stream.fraud.scenario.ScenarioTestSupport.newJdbcTemplate;
import static io.nop.stream.fraud.scenario.ScenarioTestSupport.parseStreamXml;
import static io.nop.stream.fraud.scenario.ScenarioTestSupport.readAlertRows;
import static io.nop.stream.fraud.scenario.ScenarioTestSupport.replaySource;
import static io.nop.stream.fraud.scenario.ScenarioTestSupport.registerCheckpointExecutorFactory;
import static io.nop.stream.fraud.scenario.ScenarioTestSupport.s1FullFixture;
import static io.nop.stream.fraud.scenario.ScenarioTestSupport.s1Resolver;
import static io.nop.stream.fraud.scenario.ScenarioTestSupport.sameRows;
import static io.nop.stream.fraud.scenario.ScenarioTestSupport.unregisterCheckpointExecutorFactory;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI6 S-E1: fraud S1 DSL executed END-TO-END on the IR-driven compile path —
 * the same xdef model, the same bean resolver, the same 2PC JDBC sinks and
 * checkpoint engine as the legacy E2E, but compiled via
 * {@code IrStreamLauncher.compile → IrJobGraphCompiler} instead of the
 * Transformation DSL builder. The committed alert rows must equal the legacy
 * expectations (A1-3 row set).
 */
class TestS1IrLaunchE2E {

    @BeforeAll
    public static void init() {
        CoreInitialization.initializeTo(CoreConstants.INITIALIZER_PRIORITY_IOC - 1);
        registerCheckpointExecutorFactory();
    }

    @AfterAll
    public static void destroy() {
        unregisterCheckpointExecutorFactory();
        CoreInitialization.destroy();
    }

    @Test
    public void s1IrLaunchProducesTheLegacyAlertRows() throws Exception {
        var dataSource = newH2DataSource("fraud-s1-ir-e2e");
        var jdbcTemplate = newJdbcTemplate(dataSource);
        createS1Tables(jdbcTemplate);

        var source = replaySource("fraud-s1-ir-e2e", s1FullFixture(), 25L, 3000L);
        var resolver = s1Resolver(source, jdbcTemplate);
        ScenarioTestSupport.execute(jdbcTemplate,
                "DELETE FROM " + ScenarioTestSupport.ALERT_TABLE);
        for (String ledger : new String[]{"fraud_ledger_rapid", "fraud_ledger_unusual",
                "fraud_ledger_geo", "fraud_ledger_takeover"}) {
            ScenarioTestSupport.execute(jdbcTemplate, "DELETE FROM " + ledger);
        }

        StreamModel model = ScenarioTestSupport.parseStreamXml(ScenarioTestSupport.S1_STREAM_PATH);
        XNode node = xNode(ScenarioTestSupport.S1_STREAM_PATH);
        AssemblyContext ctx = new AssemblyContext(new AssemblyContext.FunctionResolver() {
            @Override
            @SuppressWarnings("unchecked")
            public Object resolve(String ref, Class<?> expectedType) {
                return resolver.resolve(ref, expectedType);
            }
        });

        JobGraph jobGraph = IrStreamLauncher.compile("fraud-s1-ir-e2e", node, model, ctx);
        Path storage = Files.createTempDirectory("fraud-s1-ir-checkpoints");
        CheckpointConfig config = new CheckpointConfig();
        config.setCheckpointEnabled(true);
        config.setProcessingGuarantee(ProcessingGuarantee.AT_LEAST_ONCE);
        config.setCheckpointInterval(150L);
        config.setCheckpointTimeout(30_000L);
        config.setMaxRetainedCheckpoints(5);
        config.setStorageProperty("path", storage.toFile().getAbsolutePath());
        config.setJobId("fraud-s1-ir-e2e");
        config.setPipelineId("pipeline-0");
        GraphModelCheckpointExecutor.executeWithCheckpoint(jobGraph, "fraud-s1-ir-e2e", config);

        Set<io.nop.stream.fraud.scenario.AlertSummaryRow> alertRows = readAlertRows(jdbcTemplate);

        // A1-3 exact alert set — the same pre-computed expectations the legacy
        // E2E pins (see TestS1CdcPipelineE2E fixture comments)
        java.util.LinkedHashSet<io.nop.stream.fraud.scenario.AlertSummaryRow> expected =
                new java.util.LinkedHashSet<>();
        expected.add(ScenarioTestSupport.alertRow(ScenarioTestSupport.T0 + 2000, "alice",
                ScenarioTestSupport.PATTERN_RAPID, 1, "2700"));
        expected.add(ScenarioTestSupport.alertRow(ScenarioTestSupport.T0 + 6000, "bob",
                ScenarioTestSupport.PATTERN_UNUSUAL, 1, "2500"));
        expected.add(ScenarioTestSupport.alertRow(ScenarioTestSupport.T0 + 13000, "dave",
                ScenarioTestSupport.PATTERN_TAKEOVER, 1, "3000"));
        expected.add(ScenarioTestSupport.alertRow(ScenarioTestSupport.T0 + 16000, "erin",
                ScenarioTestSupport.PATTERN_GEO, 1, "350"));
        assertTrue(io.nop.stream.fraud.scenario.ScenarioTestSupport.sameRows(alertRows, expected),
                "IR launch must produce exactly the legacy alert rows.\nexpected=" + expected
                        + "\nactual=" + alertRows);
    }

    private static XNode xNode(String vfsPath) {
        var resource = io.nop.core.resource.VirtualFileSystem.instance().getResource(vfsPath);
        return io.nop.core.lang.xml.parse.XNodeParser.instance()
                .parseFromResource(resource);
    }
}
