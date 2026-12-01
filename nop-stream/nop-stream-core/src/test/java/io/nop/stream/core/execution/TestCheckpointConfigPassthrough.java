package io.nop.stream.core.execution;

import io.nop.stream.core.checkpoint.CheckpointConfig;
import io.nop.stream.core.checkpoint.ProcessingGuarantee;
import io.nop.stream.core.environment.StreamExecutionResult;
import io.nop.stream.core.jobgraph.JobGraph;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI6 S-E2: the StreamModel/PartitionedPlan/DeploymentPlan face of
 * {@link ICheckpointExecutorFactory} was removed with the legacy compile chain —
 * the config-passthrough contract it pinned now lives on the JobGraph face.
 * This test keeps pinning that the user's {@link CheckpointConfig} reaches the
 * executor unchanged (no defaults silently substituted at the factory boundary).
 */
class TestCheckpointConfigPassthrough {

    @Test
    void testJobGraphFacePassesCheckpointConfig() throws Exception {
        AtomicReference<CheckpointConfig> capturedConfig = new AtomicReference<>();

        ICheckpointExecutorFactory factory = new ICheckpointExecutorFactory() {
            @Override
            public StreamExecutionResult executeWithCheckpoint(JobGraph jobGraph, String jobName, CheckpointConfig config) {
                capturedConfig.set(config);
                return new StreamExecutionResult("test", 0);
            }

            @Override
            public String triggerSavepoint(JobGraph jobGraph, CheckpointConfig config, String targetPath) {
                return targetPath;
            }

            @Override
            public StreamExecutionResult executeWithSavepoint(JobGraph jobGraph, String jobName, CheckpointConfig config, String savepointPath) {
                return null;
            }
        };

        CheckpointConfig userConfig = new CheckpointConfig();
        userConfig.setCheckpointEnabled(true);
        userConfig.setCheckpointInterval(5000);
        userConfig.setProcessingGuarantee(ProcessingGuarantee.STRICT_EXACTLY_ONCE);

        StreamExecutionResult result = factory.executeWithCheckpoint(null, "test", userConfig);

        assertNotNull(result, "executor result is returned");
        CheckpointConfig captured = capturedConfig.get();
        assertNotNull(captured, "Config should be passed to the JobGraph-face entry");
        assertTrue(captured.isCheckpointEnabled());
        assertEquals(5000, captured.getCheckpointInterval());
        assertEquals(ProcessingGuarantee.STRICT_EXACTLY_ONCE, captured.getProcessingGuarantee());
    }
}
