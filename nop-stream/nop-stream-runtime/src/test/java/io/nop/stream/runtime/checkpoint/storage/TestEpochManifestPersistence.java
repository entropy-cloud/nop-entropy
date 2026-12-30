/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.runtime.checkpoint.storage;

import io.nop.stream.core.checkpoint.CheckpointConfig;
import io.nop.stream.core.checkpoint.CheckpointIDCounter;
import io.nop.stream.core.checkpoint.CheckpointType;
import io.nop.stream.core.checkpoint.CompletedCheckpoint;
import io.nop.stream.core.checkpoint.EpochManifest;
import io.nop.stream.core.checkpoint.EpochState;
import io.nop.stream.core.checkpoint.StateSegmentDescriptor;
import io.nop.stream.core.checkpoint.TaskLocation;
import io.nop.stream.core.checkpoint.TaskStateSnapshot;
import io.nop.stream.core.model.StreamModelFingerprint;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestEpochManifestPersistence {

    private static final TaskLocation LOC_1 = new TaskLocation("job-1", "pipe-1", "v1", 0);
    private static final TaskLocation LOC_2 = new TaskLocation("job-1", "pipe-1", "v2", 1);

    @TempDir
    Path tempDir;

    private LocalFileCheckpointStorage storage;

    @BeforeEach
    void setUp() {
        storage = new LocalFileCheckpointStorage(tempDir.toString());
    }

    @AfterEach
    void tearDown() throws Exception {
        storage.deleteAllCheckpoints("job-1");
    }

    @Test
    void testStoreAndLoadEpochManifest() throws Exception {
        EpochManifest manifest = createTestManifest("job-1", "pipe-1", 100L);

        storage.storeEpochManifest("job-1", "pipe-1", manifest);

        EpochManifest loaded = storage.loadLatestEpochManifest("job-1", "pipe-1");
        assertNotNull(loaded);
        assertEquals(100L, loaded.getEpochId());
        assertEquals("job-1", loaded.getJobId());
        assertEquals("pipe-1", loaded.getPipelineId());
        assertEquals(EpochState.COMMITTED, loaded.getState());
        assertEquals(CheckpointType.CHECKPOINT, loaded.getCheckpointType());
        assertEquals(2, loaded.getTaskSnapshots().size());
    }

    @Test
    void testLoadLatestEpochManifestReturnsHighestEpoch() throws Exception {
        EpochManifest manifest100 = createTestManifest("job-1", "pipe-1", 100L);
        EpochManifest manifest200 = createTestManifest("job-1", "pipe-1", 200L);
        EpochManifest manifest300 = createTestManifest("job-1", "pipe-1", 300L);

        storage.storeEpochManifest("job-1", "pipe-1", manifest100);
        storage.storeEpochManifest("job-1", "pipe-1", manifest200);
        storage.storeEpochManifest("job-1", "pipe-1", manifest300);

        EpochManifest latest = storage.loadLatestEpochManifest("job-1", "pipe-1");
        assertNotNull(latest);
        assertEquals(300L, latest.getEpochId());
    }

    @Test
    void testLoadLatestEpochManifestReturnsNullWhenEmpty() throws Exception {
        EpochManifest loaded = storage.loadLatestEpochManifest("job-1", "pipe-1");
        assertNull(loaded);
    }

    @Test
    void testLoadLatestEpochManifestWithTaskStateData() throws Exception {
        TaskStateSnapshot snapshot1 = TaskStateSnapshot.builder(LOC_1)
                .putOperatorState("op-state-1", "test-data-1")
                .putKeyedState("keyed-1", "keyed-data-1")
                .build();

        TaskStateSnapshot snapshot2 = TaskStateSnapshot.builder(LOC_2)
                .putOperatorState("op-state-2", "test-data-2")
                .build();

        Map<TaskLocation, TaskStateSnapshot> taskSnapshots = new LinkedHashMap<>();
        taskSnapshots.put(LOC_1, snapshot1);
        taskSnapshots.put(LOC_2, snapshot2);

        EpochManifest manifest = new EpochManifest(
                42L, "job-1", "pipe-1", System.currentTimeMillis(),
                CheckpointType.CHECKPOINT, EpochState.COMMITTED,
                taskSnapshots, null, null);

        storage.storeEpochManifest("job-1", "pipe-1", manifest);

        EpochManifest loaded = storage.loadLatestEpochManifest("job-1", "pipe-1");
        assertNotNull(loaded);
        assertEquals(42L, loaded.getEpochId());
        assertEquals(2, loaded.getTaskSnapshots().size());

        TaskStateSnapshot loadedSnapshot1 = loaded.getTaskSnapshots().get(LOC_1);
        assertNotNull(loadedSnapshot1);
        assertEquals("test-data-1", loadedSnapshot1.getOperatorState("op-state-1"));
        assertEquals("keyed-data-1", loadedSnapshot1.getKeyedState("keyed-1"));

        TaskStateSnapshot loadedSnapshot2 = loaded.getTaskSnapshots().get(LOC_2);
        assertNotNull(loadedSnapshot2);
        assertEquals("test-data-2", loadedSnapshot2.getOperatorState("op-state-2"));
    }

    @Test
    void testEpochManifestWithStreamModelFingerprint() throws Exception {
        StreamModelFingerprint fingerprint = StreamModelFingerprint.builder()
                .addComponentHash("source", "abc123")
                .addComponentHash("sink", "def456")
                .dagTopologyHash("topo-hash")
                .requirementsHash("req-hash")
                .checkpointParticipantsHash("cp-hash")
                .build();

        EpochManifest manifest = new EpochManifest(
                10L, "job-1", "pipe-1", System.currentTimeMillis(),
                CheckpointType.CHECKPOINT, EpochState.COMMITTED,
                Collections.emptyMap(), fingerprint, null);

        storage.storeEpochManifest("job-1", "pipe-1", manifest);

        EpochManifest loaded = storage.loadLatestEpochManifest("job-1", "pipe-1");
        assertNotNull(loaded);
        assertNotNull(loaded.getStreamModelFingerprint());
        assertEquals("topo-hash", loaded.getStreamModelFingerprint().getDagTopologyHash());
        assertEquals("req-hash", loaded.getStreamModelFingerprint().getRequirementsHash());
        assertEquals(2, loaded.getStreamModelFingerprint().getComponentHashes().size());
    }

    @Test
    void testEpochManifestWithSegments() throws Exception {
        List<StateSegmentDescriptor> segments = Arrays.asList(
                new StateSegmentDescriptor("operator-state", "/state/op-1", "json", "checksum1", 1),
                new StateSegmentDescriptor("keyed-state", "/state/keyed-1", "json", "checksum2", 1)
        );

        EpochManifest manifest = new EpochManifest(
                5L, "job-1", "pipe-1", System.currentTimeMillis(),
                CheckpointType.CHECKPOINT, EpochState.COMMITTED,
                Collections.emptyMap(), null, segments);

        storage.storeEpochManifest("job-1", "pipe-1", manifest);

        EpochManifest loaded = storage.loadLatestEpochManifest("job-1", "pipe-1");
        assertNotNull(loaded);
        assertNotNull(loaded.getSegments());
        assertEquals(2, loaded.getSegments().size());
        assertEquals("operator-state", loaded.getSegments().get(0).getSegmentType());
        assertEquals("/state/op-1", loaded.getSegments().get(0).getPath());
        assertEquals("keyed-state", loaded.getSegments().get(1).getSegmentType());
    }

    @Test
    void testEpochManifestPersistedDuringCheckpointCompletion() throws Exception {
        // Use the coordinator to complete a checkpoint and verify EpochManifest is stored
        CheckpointIDCounter idCounter = new CheckpointIDCounter();
        CheckpointConfig config = CheckpointConfig.builder()
                .checkpointEnabled(true)
                .checkpointInterval(1000L)
                .checkpointTimeout(5000L)
                .maxRetainedCheckpoints(3)
                .build();

        io.nop.stream.runtime.checkpoint.CheckpointCoordinator coordinator =
                new io.nop.stream.runtime.checkpoint.CheckpointCoordinator(
                        "job-1", "pipe-1", idCounter, storage, config);
        coordinator.setTasksToAcknowledge(Arrays.asList(LOC_1, LOC_2));

        try {
            // Trigger and complete a checkpoint
            io.nop.stream.runtime.checkpoint.PendingCheckpoint pending =
                    coordinator.tryTriggerPendingCheckpoint(CheckpointType.CHECKPOINT);
            assertNotNull(pending);

            coordinator.acknowledgeTask(LOC_1, pending.getCheckpointId(), TaskStateSnapshot.empty(LOC_1));
            coordinator.acknowledgeTask(LOC_2, pending.getCheckpointId(), TaskStateSnapshot.empty(LOC_2));

            // Wait for completion
            CompletedCheckpoint completed = pending.getCompletableFuture().get();
            assertNotNull(completed);

            // Verify EpochManifest was persisted
            EpochManifest manifest = storage.loadLatestEpochManifest("job-1", "pipe-1");
            assertNotNull(manifest, "EpochManifest should be persisted after checkpoint completion");
            assertEquals(completed.getCheckpointId(), manifest.getEpochId());
            assertEquals("job-1", manifest.getJobId());
            assertEquals("pipe-1", manifest.getPipelineId());
            assertEquals(EpochState.COMMITTED, manifest.getState());
            assertEquals(2, manifest.getTaskSnapshots().size());

            // Stage 51 wiring (plan 2026-09-03-1723-3): the manifest produced by the REAL
            // coordinator checkpoint path carries both new fields — stateFormatVersion stamps
            // the single version truth at the CheckpointSerDe choke point on the persist path,
            // and the checksum is present because loadLatestEpochManifest verified it.
            assertEquals(io.nop.stream.core.checkpoint.CheckpointFormatVersions.CURRENT_FORMAT_VERSION,
                    manifest.getStateFormatVersion(),
                    "coordinator-produced manifest must carry the current state format version");
            assertNotNull(manifest.getChecksum(),
                    "coordinator-produced manifest must carry a verified integrity checksum");
        } finally {
            coordinator.shutdown();
        }
    }

    /**
     * Stage 51 dual-storage regression (LocalFile side): a new-format manifest (decimal-valued
     * keyed state included, to exercise the canonical number normalization) round-trips through
     * BOTH LocalFile read paths with the two fields intact, and an on-disk tamper of the
     * persisted file fails fast with the typed checksum error through the storage API.
     */
    @Test
    void testNewFormatManifestRoundTripAndTamperThroughLocalStorage() throws Exception {
        TaskStateSnapshot snapshot = TaskStateSnapshot.builder(LOC_1)
                .putKeyedState("decimal-key", new java.math.BigDecimal("0.100"))
                .putKeyedState("int-key", 7)
                .build();
        Map<TaskLocation, TaskStateSnapshot> taskSnapshots = new LinkedHashMap<>();
        taskSnapshots.put(LOC_1, snapshot);
        EpochManifest manifest = new EpochManifest(77L, "job-1", "pipe-1", 1234L,
                CheckpointType.CHECKPOINT, EpochState.COMMITTED, taskSnapshots, null, null);

        storage.storeEpochManifest("job-1", "pipe-1", manifest);

        EpochManifest loaded = storage.loadLatestEpochManifest("job-1", "pipe-1");
        assertNotNull(loaded);
        assertEquals(io.nop.stream.core.checkpoint.CheckpointFormatVersions.CURRENT_FORMAT_VERSION,
                loaded.getStateFormatVersion());
        assertNotNull(loaded.getChecksum());
        assertEquals(0.1D, ((Number) loaded.getTaskSnapshots().get(LOC_1).getKeyedState("decimal-key")).doubleValue(),
                "BigDecimal keyed state reads back as its parsed numeric value");

        java.util.List<EpochManifest> retained = storage.loadRetainedEpochManifests("job-1", "pipe-1", 3);
        assertEquals(1, retained.size());
        assertEquals(io.nop.stream.core.checkpoint.CheckpointFormatVersions.CURRENT_FORMAT_VERSION,
                retained.get(0).getStateFormatVersion(),
                "loadRetainedEpochManifests path also verifies and exposes the new fields");
        assertNotNull(retained.get(0).getChecksum());

        // tamper the persisted file on disk and read through the storage API → typed fail-fast
        java.nio.file.Path manifestFile = tempDir.resolve("job-1").resolve("pipe-1").resolve("77.epoch");
        assertTrue(java.nio.file.Files.exists(manifestFile), "manifest file must exist: " + manifestFile);
        String json = new String(java.nio.file.Files.readAllBytes(manifestFile), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(json.contains("\"epochId\":77"));
        java.nio.file.Files.write(manifestFile,
                json.replace("\"epochId\":77", "\"epochId\":88").getBytes(java.nio.charset.StandardCharsets.UTF_8));

        io.nop.stream.core.exceptions.StreamException ex = assertThrows(
                io.nop.stream.core.exceptions.StreamException.class,
                () -> storage.loadLatestEpochManifest("job-1", "pipe-1"),
                "on-disk tamper must surface as typed checksum mismatch through the LocalFile storage API");
        assertEquals(io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_CHECKPOINT_CHECKSUM_MISMATCH.getErrorCode(),
                ex.getErrorCode());
    }

    @Test
    void testRecoveryPrioritizesEpochManifest() throws Exception {
        // Store both a CompletedCheckpoint and an EpochManifest
        CompletedCheckpoint checkpoint = CompletedCheckpoint.builder()
                .jobId("job-1")
                .pipelineId("pipe-1")
                .checkpointId(100L)
                .triggerTimestamp(System.currentTimeMillis() - 1000)
                .completedTimestamp(System.currentTimeMillis())
                .checkpointType(CheckpointType.CHECKPOINT)
                .addTaskState(LOC_1, TaskStateSnapshot.empty(LOC_1))
                .addTaskState(LOC_2, TaskStateSnapshot.empty(LOC_2))
                .build();

        storage.storeCheckPoint(checkpoint);

        // Store EpochManifest with higher epoch ID
        EpochManifest manifest = createTestManifest("job-1", "pipe-1", 200L);
        storage.storeEpochManifest("job-1", "pipe-1", manifest);

        // When loading, the EpochManifest should be available
        EpochManifest loadedManifest = storage.loadLatestEpochManifest("job-1", "pipe-1");
        assertNotNull(loadedManifest);
        assertEquals(200L, loadedManifest.getEpochId());

        // CompletedCheckpoint should also still be available
        CompletedCheckpoint loadedCheckpoint = storage.getLatestCheckpoint("job-1", "pipe-1");
        assertNotNull(loadedCheckpoint);
        assertEquals(100L, loadedCheckpoint.getCheckpointId());
    }

    private EpochManifest createTestManifest(String jobId, String pipelineId, long epochId) {
        Map<TaskLocation, TaskStateSnapshot> taskSnapshots = new LinkedHashMap<>();
        taskSnapshots.put(LOC_1, TaskStateSnapshot.empty(LOC_1));
        taskSnapshots.put(LOC_2, TaskStateSnapshot.empty(LOC_2));

        return new EpochManifest(
                epochId, jobId, pipelineId, System.currentTimeMillis(),
                CheckpointType.CHECKPOINT, EpochState.COMMITTED,
                taskSnapshots, null, null);
    }

    /** E3 R1 Major-2：PRESENT-but-incomplete 的 graphIRFingerprint 条目必须 typed
     *  fail-closed——绝不能静默降级为「门不存在」（legacy 豁免只属于字段缺席）。 */
    @Test
    void malformedGraphIRFingerprintEntryFailsTypedNotSilent() throws Exception {
        EpochManifest manifest = createTestManifest("job-1", "pipe-1", 400L);
        byte[] bytes = CheckpointSerDe.serializeEpochManifest(manifest);
        // 强制存在序列化产物——反射注入残缺指纹条目后直接走反序列化边界
        assertNotNull(bytes);

        java.util.Map<String, Object> map = io.nop.core.lang.json.JsonTool.parseMap(
                new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
        assertNotNull(map);
        java.util.Map<String, Object> partial = new LinkedHashMap<>();
        partial.put("hashFaceVersion", "ir-fp-4");
        // digest 缺失 = torn write / tampering 形态
        map.put("graphIRFingerprint", partial);
        // 剥离完整性 checksum（篡改后必然失配）——本测试钉的是指纹条目自身的
        // fail-closed 语义，checksum 门由各自的专项测试覆盖
        map.remove("checksum");

        byte[] tampered = io.nop.core.lang.json.JsonTool.serialize(map, false)
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        io.nop.stream.core.exceptions.StreamException ex = assertThrows(
                io.nop.stream.core.exceptions.StreamException.class,
                () -> CheckpointSerDe.deserializeEpochManifest(tampered),
                "a present-but-incomplete fingerprint must fail closed, not skip the gate");
        String rendered = String.valueOf(ex.getParams().get("detail")) + "|" + ex.getMessage();
        assertTrue(rendered.contains("malformed graphIRFingerprint"),
                () -> "typed detail expected, got: " + rendered);

        // 字段彻底缺席（legacy 形态）仍然合法——反序列化成功且指纹为 null
        map.remove("graphIRFingerprint");
        byte[] legacy = io.nop.core.lang.json.JsonTool.serialize(map, false)
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        EpochManifest loaded = CheckpointSerDe.deserializeEpochManifest(legacy);
        assertNotNull(loaded);
        assertNull(loaded.getGraphIRFingerprint(),
                "absent field = legacy manifest, gate skip is by design");
    }

    /**
     * Audit 2026-12-30 (runtime SerDe gate): the manifest side now carries the same
     * ST-06 corruption gate the .checkpoint body got — an existing but truncated/
     * unparseable/identity-missing manifest must answer a typed corruption failure
     * (never fold into null → "no durable checkpoint" → silent cold start of a
     * stateful job), while a genuinely absent store stays null.
     */
    @Test
    void truncatedLatestManifestFailsTypedInsteadOfSilentColdStart() throws Exception {
        EpochManifest manifest = createTestManifest("job-1", "pipe-1", 300L);
        storage.storeEpochManifest("job-1", "pipe-1", manifest);

        // Simulate a torn/partial non-atomic move: corrupt the newest manifest bytes
        // on disk (half-written JSON — parses as nothing).
        Path jobDir = tempDir.resolve("job-1").resolve("pipe-1");
        try (java.util.stream.Stream<Path> files = java.nio.file.Files.list(jobDir)) {
            Path manifestFile = files.filter(p -> p.toString().endsWith(".epoch"))
                    .findFirst().orElseThrow();
            java.nio.file.Files.write(manifestFile,
                    "{\"epochId\":300,\"jobId\":\"job-1\",\"pipeli".getBytes(
                            java.nio.charset.StandardCharsets.UTF_8));
        }

        io.nop.stream.core.exceptions.StreamException corrupt = assertThrows(
                io.nop.stream.core.exceptions.StreamException.class,
                () -> storage.loadLatestEpochManifest("job-1", "pipe-1"),
                "an existing but truncated manifest must fail typed, not fold into"
                        + " 'no durable checkpoint' (silent cold start)");
        assertTrue(String.valueOf(corrupt.getParams().get("detail"))
                        .contains("not a valid JSON object"),
                () -> "typed corruption detail expected, got: "
                        + corrupt.getParams().get("detail"));
    }

    @Test
    void manifestMissingIdentityFieldsFailsTyped() {
        // valid JSON whose jobId/pipelineId were lost to a truncation window
        String json = "{\"formatVersion\":2,\"epochId\":300,\"timestamp\":123}";
        byte[] data = json.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        io.nop.stream.core.exceptions.StreamException corrupt = assertThrows(
                io.nop.stream.core.exceptions.StreamException.class,
                () -> CheckpointSerDe.deserializeEpochManifest(data),
                "a manifest missing its identity fields must fail typed");
        String detail = String.valueOf(corrupt.getParams().get("detail"));
        assertTrue(detail.contains("missing required identity fields")
                        && detail.contains("jobId") && detail.contains("pipelineId"),
                () -> "missing-field detail expected, got: " + detail);
    }

    @Test
    void emptyManifestBytesFailTyped() {
        io.nop.stream.core.exceptions.StreamException corrupt = assertThrows(
                io.nop.stream.core.exceptions.StreamException.class,
                () -> CheckpointSerDe.deserializeEpochManifest(new byte[0]),
                "a 0-byte manifest record is corruption, not an absent store");
        assertTrue(String.valueOf(corrupt.getParams().get("detail")).contains("empty"),
                () -> "typed corruption detail expected, got: "
                        + corrupt.getParams().get("detail"));
        // genuinely absent store stays null
        assertNull(CheckpointSerDe.deserializeEpochManifest(null));
    }
}
