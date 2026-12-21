/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.runtime.ops;

import io.nop.api.core.message.IMessageService;
import io.nop.message.core.local.LocalMessageService;
import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.runtime.cluster.InMemoryClusterRegistry;
import io.nop.stream.runtime.checkpoint.storage.LocalFileCheckpointStorage;
import io.nop.stream.runtime.coordinator.JobCoordinator;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_CHECKPOINT_EXECUTOR_RESTORE_FAILED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 2597-AR-10(a) regression pin (plan 2026-12-02 Phase 1 / REG-6 debt): a
 * corrupted durable checkpoint must FAIL the OpsJobManager submit loudly.
 *
 * <p>The plan-2597 AR-10 commit message declared "OpsJobManager.submit 不再吞
 * restoreFromCheckpoint 异常", but the shipped diff never touched
 * OpsJobManager — the pre-fix code caught the restore exception and logged a
 * WARN "continuing fresh", so a poisoned durable state (checksum mismatch /
 * incompatible version / storage fault) silently recomputed over state the
 * operator believes is checkpointed. This pin forces the typed
 * {@code ERR_STREAM_CHECKPOINT_EXECUTOR_RESTORE_FAILED} failure; reverting the
 * fix (catch-and-continue) turns it red. A null restore result (cold start,
 * no durable state) stays the only legal no-restore path — pinned by the
 * control test.
 */
class TestAr10OpsJobManagerRestoreFailLoud {

    private static final String FACTORY_FQCN =
            "io.nop.stream.runtime.ops.TestOpsJobManagerSubmitCompensation$TrivialPipelineFactory";

    @TempDir
    Path tempDir;

    private OpsJobManager manager;

    @AfterEach
    void tearDown() {
        if (manager != null) {
            manager.close();
        }
    }

    private JobSubmissionSpec spec(String jobId) {
        JobSubmissionSpec spec = new JobSubmissionSpec();
        spec.setJobId(jobId);
        spec.setPipelineFactoryClass(FACTORY_FQCN);
        return spec;
    }

    @Test
    void corruptedDurableCheckpointFailsSubmitLoudly() throws Exception {
        LocalFileCheckpointStorage storage = new LocalFileCheckpointStorage(tempDir.toString());
        // Poison the durable state: the latest checkpoint file for the job's
        // pipeline cannot be deserialized.
        Path jobDir = tempDir.resolve("ar10-poisoned-job").resolve("pipeline-0");
        Files.createDirectories(jobDir);
        Files.write(jobDir.resolve("7.checkpoint"),
                "NOT-A-CHECKPOINT".getBytes(StandardCharsets.UTF_8));

        manager = newManager(storage);
        StreamException ex = assertThrows(StreamException.class,
                () -> manager.submit(spec("ar10-poisoned-job")));
        assertEquals(ERR_STREAM_CHECKPOINT_EXECUTOR_RESTORE_FAILED.getErrorCode(), ex.getErrorCode(),
                "AR-10(a): submit must fail typed on a poisoned durable checkpoint, got: " + ex);
        assertTrue(String.valueOf(ex).contains("ar10-poisoned-job"),
                "the error must name the job: " + ex);
    }

    /**
     * F-nop-stream-runtime-09 pin: the fail-loud submit must shut the created
     * CheckpointCoordinator down BEFORE surfacing the typed failure — otherwise
     * every failed submit attempt leaks the coordinator's timeout scheduler /
     * persist / commit fan-out / retention pools.
     */
    @Test
    void restoreFailureShutsDownTheCreatedCoordinator() throws Exception {
        LocalFileCheckpointStorage storage = new LocalFileCheckpointStorage(tempDir.toString());
        Path jobDir = tempDir.resolve("f09-leak-job").resolve("pipeline-0");
        Files.createDirectories(jobDir);
        Files.write(jobDir.resolve("7.checkpoint"),
                "NOT-A-CHECKPOINT".getBytes(StandardCharsets.UTF_8));

        java.util.List<io.nop.stream.runtime.checkpoint.CheckpointCoordinator> captured =
                new java.util.ArrayList<>();
        manager = new OpsJobManager(new LocalMessageService(), new InMemoryClusterRegistry(),
                storage, java.util.Map.of()) {
            @Override
            protected StreamException restoreFailure(String jobId,
                    io.nop.stream.runtime.checkpoint.CheckpointCoordinator coordinator,
                    Exception cause) {
                captured.add(coordinator);
                return super.restoreFailure(jobId, coordinator, cause);
            }
        };
        assertThrows(StreamException.class, () -> manager.submit(spec("f09-leak-job")));
        assertEquals(1, captured.size(), "the restore failure path must be reached");
        assertTrue(captured.get(0).isShutdown(),
                "the coordinator must be shut down before the typed restore failure is thrown");
    }

    @Test
    void coldStartWithoutDurableStateStillSubmits() {
        // Control: null restore result (no durable state) remains legal.
        manager = newManager(new LocalFileCheckpointStorage(tempDir.toString()));
        JobCoordinator coordinator = manager.submit(spec("ar10-cold-start"));
        assertNotNull(coordinator);
    }

    private OpsJobManager newManager(LocalFileCheckpointStorage storage) {
        InMemoryClusterRegistry registry = new InMemoryClusterRegistry();
        IMessageService messageService = new LocalMessageService();
        return new OpsJobManager(messageService, registry, storage, java.util.Map.of());
    }
}
