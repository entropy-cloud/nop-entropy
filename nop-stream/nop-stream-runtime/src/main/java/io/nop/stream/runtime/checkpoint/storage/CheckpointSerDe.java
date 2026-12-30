/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.runtime.checkpoint.storage;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.nop.api.core.annotations.core.Internal;
import io.nop.core.lang.json.JsonTool;
import io.nop.stream.core.checkpoint.ChannelState;
import io.nop.stream.core.checkpoint.CheckpointFormatVersions;
import io.nop.stream.core.checkpoint.CheckpointType;
import io.nop.stream.core.checkpoint.CompletedCheckpoint;
import io.nop.stream.core.checkpoint.EpochManifest;
import io.nop.stream.core.checkpoint.EpochState;
import io.nop.stream.core.checkpoint.SourceEnumeratorSnapshot;
import io.nop.stream.core.checkpoint.StateSegmentDescriptor;
import io.nop.stream.core.checkpoint.TaskLocation;
import io.nop.stream.core.checkpoint.TaskStateSnapshot;
import io.nop.stream.core.checkpoint.TaskEpochSnapshot;
import io.nop.stream.core.checkpoint.incremental.SstFileChecksum;
import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.core.model.StreamModelFingerprint;

import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_ACTUAL_CHECKSUM;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_ARG_NAME;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_CURRENT_FORMAT_VERSION;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_EPOCH_ID;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_EXPECTED_CHECKSUM;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_FORMAT_VERSION;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_JOB_ID;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_MISSING_FIELDS;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_STATE_FORMAT_VERSION;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_CHECKPOINT_CHECKSUM_MISMATCH;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_CHECKPOINT_DATA_CORRUPT;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_CHECKPOINT_FORMAT_VERSION_UNSUPPORTED;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_STATE;

@Internal
public class CheckpointSerDe {

    private static final Logger LOG = LoggerFactory.getLogger(CheckpointSerDe.class);

    /**
     * Format version envelope. {@code 1} = legacy (no marker in JSON, treated as
     * v1 on read). {@code 2} = current (explicit {@code formatVersion} field present). Future
     * format changes bump this number; {@link #deserializeCheckpoint} and
     * {@link #deserializeEpochManifest} log a debug message and accept legacy v1 JSON.
     *
     * <p>The canonical constants live in core
     * {@link CheckpointFormatVersions} (single version truth — runtime aliases them so a
     * second independent number is structurally impossible).
     */
    public static final int CURRENT_FORMAT_VERSION = CheckpointFormatVersions.CURRENT_FORMAT_VERSION;
    public static final int LEGACY_FORMAT_VERSION = CheckpointFormatVersions.LEGACY_FORMAT_VERSION;
    private static final String FORMAT_VERSION_KEY = "formatVersion";

    /** Manifest-level self-describing state format version field key. */
    static final String STATE_FORMAT_VERSION_KEY = "stateFormatVersion";

    /** Manifest integrity checksum field key. Always the LAST key in the document. */
    static final String CHECKSUM_KEY = "checksum";

    /**
     * Canonical field order for the epoch manifest top-level map. The store-side
     * assembly follows this order; the load-side checksum recomputation re-orders the parsed
     * map through the same list, so both sides hash an identical canonical form. Unknown
     * (forward-compat) keys are appended after the known ones in document order.
     */
    static final java.util.List<String> MANIFEST_FIELD_ORDER = java.util.List.of(
            FORMAT_VERSION_KEY, STATE_FORMAT_VERSION_KEY,
            "epochId", "jobId", "pipelineId", "timestamp",
            "checkpointType", "state", "taskSnapshots", "streamModelFingerprint",
            "graphIRFingerprint",
            "segments", "sourceEnumeratorSnapshots");

    /**
     * Canonical field order for the {@code .checkpoint}
     * body top-level map — the same canonical-checksum mechanism as the epoch
     * manifest, extended to the checkpoint body (which otherwise carries no
     * integrity protection on the main restore path).
     */
    static final java.util.List<String> CHECKPOINT_FIELD_ORDER = java.util.List.of(
            FORMAT_VERSION_KEY, "jobId", "pipelineId", "checkpointId",
            "triggerTimestamp", "completedTimestamp", "checkpointType", "restored",
            "taskStates");

    public static byte[] serializeCheckpoint(CompletedCheckpoint checkpoint) {
        Map<String, Object> serializable = new LinkedHashMap<>();
        serializable.put(FORMAT_VERSION_KEY, CURRENT_FORMAT_VERSION);
        serializable.put("jobId", checkpoint.getJobId());
        serializable.put("pipelineId", checkpoint.getPipelineId());
        serializable.put("checkpointId", checkpoint.getCheckpointId());
        serializable.put("triggerTimestamp", checkpoint.getTriggerTimestamp());
        serializable.put("completedTimestamp", checkpoint.getCompletedTimestamp());
        serializable.put("checkpointType", checkpoint.getCheckpointType().name());
        serializable.put("restored", checkpoint.isRestored());

        Map<String, Object> taskStatesMap = new LinkedHashMap<>();
        for (Map.Entry<TaskLocation, TaskStateSnapshot> entry : checkpoint.getTaskStates().entrySet()) {
            String key = taskLocationToString(entry.getKey());
            taskStatesMap.put(key, serializeTaskStateSnapshot(entry.getValue()));
        }
        serializable.put("taskStates", taskStatesMap);

        // Body checksum stamped at this choke point (same canonical mechanism as
        // the epoch manifest — re-serialization always recomputes from content).
        serializable.put(CHECKSUM_KEY, computeCanonicalChecksumHex(serializable, CHECKPOINT_FIELD_ORDER));
        return JsonTool.serialize(serializable, false).getBytes(StandardCharsets.UTF_8);
    }

    public static CompletedCheckpoint deserializeCheckpoint(byte[] data) {
        if (data == null || data.length == 0) {
            return null;
        }
        String json = new String(data, StandardCharsets.UTF_8);
        Map<String, Object> map = JsonTool.parseMap(json);
        if (map == null) {
            // ST-06: an existing but unparseable record is corruption, not an
            // empty store — fail loud with the record's context instead of
            // folding it into "no checkpoint" (silent cold start).
            throw corruptCheckpointRecord(null, java.util.List.of("jobId", "pipelineId", "checkpointId",
                    "triggerTimestamp", "completedTimestamp"), "checkpoint record is not a JSON object");
        }
        int formatVersion = detectFormatVersion(map);
        if (formatVersion < CURRENT_FORMAT_VERSION) {
            LOG.debug("Deserializing legacy checkpoint (formatVersion={}, current={}) — backward-compatible",
                    formatVersion, CURRENT_FORMAT_VERSION);
        }
        // An envelope version above the current one is a future format whose
        // semantics this runtime cannot interpret — fail fast instead of silently
        // accepting a format that cannot be interpreted.
        if (formatVersion > CURRENT_FORMAT_VERSION) {
            throw unsupportedFormatVersion(map, formatVersion, CheckpointFormatVersions.UNSET_FORMAT_VERSION);
        }

        // Body checksum verification BEFORE any value is consumed — present means
        // verify (typed fail-fast on mismatch, same semantics as the manifest
        // checksum), absent means a legacy body written before the checksum was
        // stamped (tolerated legacy bytes, debug-logged like the version tolerance above).
        // This closes the integrity gap on the MAIN restore path: a tampered/truncated
        // `.checkpoint` body is rejected before any embedded payload reaches the native
        // deserialization path.
        Object checksumObj = map.get(CHECKSUM_KEY);
        if (checksumObj != null) {
            if (!(checksumObj instanceof String)) {
                throw checkpointChecksumMismatch(map, String.valueOf(checksumObj), "non-string checksum value");
            }
            String stored = (String) checksumObj;
            Map<String, Object> payloadOnly = new LinkedHashMap<>(map);
            payloadOnly.remove(CHECKSUM_KEY);
            String recomputed = computeCanonicalChecksumHex(payloadOnly, CHECKPOINT_FIELD_ORDER);
            if (!stored.equals(recomputed)) {
                throw checkpointChecksumMismatch(map, stored, recomputed);
            }
        } else {
            LOG.debug("Checkpoint body carries no checksum (pre-checksum legacy bytes) — "
                    + "skipping integrity verification");
        }

        String jobId = (String) map.get("jobId");
        String pipelineId = (String) map.get("pipelineId");
        Long checkpointId = map.get("checkpointId") instanceof Number ? ((Number) map.get("checkpointId")).longValue() : null;
        Long triggerTimestamp = map.get("triggerTimestamp") instanceof Number ? ((Number) map.get("triggerTimestamp")).longValue() : null;
        Long completedTimestamp = map.get("completedTimestamp") instanceof Number ? ((Number) map.get("completedTimestamp")).longValue() : null;
        // ST-06: a record that exists but lacks required identity fields is
        // corruption (truncated/legacy/hand-edited row). Returning null used to
        // fold it into "no checkpoint found" and silently cold-start a stateful
        // job — fail loud with the record's identity context instead.
        java.util.List<String> missingFields = new java.util.ArrayList<>(5);
        if (jobId == null) {
            missingFields.add("jobId");
        }
        if (pipelineId == null) {
            missingFields.add("pipelineId");
        }
        if (checkpointId == null) {
            missingFields.add("checkpointId");
        }
        if (triggerTimestamp == null) {
            missingFields.add("triggerTimestamp");
        }
        if (completedTimestamp == null) {
            missingFields.add("completedTimestamp");
        }
        if (!missingFields.isEmpty()) {
            throw corruptCheckpointRecord(map, missingFields, "checkpoint record is missing required fields");
        }
        String checkpointTypeName = (String) map.get("checkpointType");
        CheckpointType checkpointType = checkpointTypeName != null
                ? parseCheckpointType(map, checkpointTypeName)
                : CheckpointType.CHECKPOINT;
        Boolean restored = (Boolean) map.get("restored");

        Map<String, Object> taskStatesMap = map.get("taskStates") instanceof Map
                ? (Map<String, Object>) map.get("taskStates") : null;
        Map<TaskLocation, TaskStateSnapshot> taskStates = new HashMap<>();
        if (taskStatesMap != null) {
            for (Map.Entry<String, Object> entry : taskStatesMap.entrySet()) {
                TaskLocation taskLocation;
                try {
                    taskLocation = stringToTaskLocation(entry.getKey());
                } catch (Exception e) {
                    LOG.warn("Failed to parse TaskLocation from key '{}', using fallback", entry.getKey(), e);
                    taskLocation = new TaskLocation(jobId, pipelineId, entry.getKey(), 0);
                }
                if (!(entry.getValue() instanceof Map)) {
                    LOG.warn("Skipping non-map task state for key '{}'", entry.getKey());
                    continue;
                }
                Map<String, Object> stateMap = (Map<String, Object>) entry.getValue();
                TaskStateSnapshot snapshot = deserializeTaskStateSnapshot(stateMap, taskLocation);
                taskStates.put(taskLocation, snapshot);
            }
        }

        CompletedCheckpoint checkpoint = CompletedCheckpoint.builder()
                .jobId(jobId)
                .pipelineId(pipelineId)
                .checkpointId(checkpointId)
                .triggerTimestamp(triggerTimestamp)
                .completedTimestamp(completedTimestamp)
                .checkpointType(checkpointType)
                .taskStates(taskStates)
                .build();

        if (restored != null) {
            checkpoint.setRestored(restored);
        }

        return checkpoint;
    }

    /**
     * Serializes the manifest with the self-describing state format version and the
     * integrity checksum stamped at this choke point (both storages go through here). The
     * canonical map follows {@link #MANIFEST_FIELD_ORDER}; the checksum covers that map minus
     * the {@code checksum} key itself and is appended as the LAST key. Re-serialization always
     * recomputes the checksum from content — a stale value from a previously deserialized
     * manifest is never copied.
     */
    public static byte[] serializeEpochManifest(EpochManifest manifest) {
        Map<String, Object> serializable = buildEpochManifestMap(manifest);
        String checksum = computeCanonicalChecksumHex(serializable, MANIFEST_FIELD_ORDER);
        serializable.put(CHECKSUM_KEY, checksum);
        return JsonTool.serialize(serializable, false).getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Single canonical assembly path for the manifest top-level map (fixed field
     * order, no checksum key). The state format version is stamped with the single version
     * truth {@link #CURRENT_FORMAT_VERSION} — the output of THIS writer is by definition in
     * the current state format.
     */
    private static Map<String, Object> buildEpochManifestMap(EpochManifest manifest) {
        Map<String, Object> serializable = new LinkedHashMap<>();
        serializable.put(FORMAT_VERSION_KEY, CURRENT_FORMAT_VERSION);
        serializable.put(STATE_FORMAT_VERSION_KEY, CURRENT_FORMAT_VERSION);
        serializable.put("epochId", manifest.getEpochId());
        serializable.put("jobId", manifest.getJobId());
        serializable.put("pipelineId", manifest.getPipelineId());
        serializable.put("timestamp", manifest.getTimestamp());
        if (manifest.getCheckpointType() != null) {
            serializable.put("checkpointType", manifest.getCheckpointType().name());
        }
        if (manifest.getState() != null) {
            serializable.put("state", manifest.getState().name());
        }

        Map<String, Object> taskSnapshotsMap = new LinkedHashMap<>();
        for (Map.Entry<TaskLocation, TaskStateSnapshot> entry : manifest.getTaskSnapshots().entrySet()) {
            String key = taskLocationToString(entry.getKey());
            taskSnapshotsMap.put(key, serializeTaskStateSnapshot(entry.getValue()));
        }
        serializable.put("taskSnapshots", taskSnapshotsMap);

        if (manifest.getStreamModelFingerprint() != null) {
            StreamModelFingerprint fp = manifest.getStreamModelFingerprint();
            Map<String, Object> fpMap = new LinkedHashMap<>();
            fpMap.put("version", fp.getVersion());
            fpMap.put("dagTopologyHash", fp.getDagTopologyHash());
            fpMap.put("requirementsHash", fp.getRequirementsHash());
            fpMap.put("checkpointParticipantsHash", fp.getCheckpointParticipantsHash());
            fpMap.put("componentHashes", fp.getComponentHashes());
            serializable.put("streamModelFingerprint", fpMap);
        }

        // WI4 (graph-ir roadmap): IR fingerprint v2 — absent on legacy manifests,
        // written only when the build path carries an IR fingerprint.
        if (manifest.getGraphIRFingerprint() != null) {
            io.nop.stream.core.model.graph.GraphIRFingerprint irFp = manifest.getGraphIRFingerprint();
            Map<String, Object> irMap = new LinkedHashMap<>();
            irMap.put("hashFaceVersion", irFp.getHashFaceVersion());
            irMap.put("digest", irFp.getDigest());
            if (irFp.getHashFaceJson() != null)
                irMap.put("hashFaceJson", irFp.getHashFaceJson());
            serializable.put("graphIRFingerprint", irMap);
        }

        if (manifest.getSegments() != null && !manifest.getSegments().isEmpty()) {
            java.util.List<Map<String, Object>> segmentsList = new java.util.ArrayList<>();
            for (StateSegmentDescriptor seg : manifest.getSegments()) {
                Map<String, Object> segMap = new LinkedHashMap<>();
                segMap.put("segmentType", seg.getSegmentType());
                segMap.put("path", seg.getPath());
                segMap.put("codec", seg.getCodec());
                segMap.put("checksum", seg.getChecksum());
                segMap.put("schemaVersion", seg.getSchemaVersion());
                segmentsList.add(segMap);
            }
            serializable.put("segments", segmentsList);
        }

        // Serialize per-source-vertex enumerator snapshots when present.
        // Backward compatible: absent on jobs without split-based sources / legacy checkpoints.
        if (manifest.getSourceEnumeratorSnapshots() != null && !manifest.getSourceEnumeratorSnapshots().isEmpty()) {
            Map<String, Object> enumeratorMap = new LinkedHashMap<>();
            for (Map.Entry<String, SourceEnumeratorSnapshot> entry : manifest.getSourceEnumeratorSnapshots().entrySet()) {
                SourceEnumeratorSnapshot snap = entry.getValue();
                Map<String, Object> entryMap = new LinkedHashMap<>();
                entryMap.put("version", snap.getVersion());
                entryMap.put("stateBytes", java.util.Base64.getEncoder().encodeToString(snap.getStateBytes() != null ? snap.getStateBytes() : new byte[0]));
                enumeratorMap.put(entry.getKey(), entryMap);
            }
            serializable.put("sourceEnumeratorSnapshots", enumeratorMap);
        }
        return serializable;
    }

    /**
     * Canonical integrity checksum of a manifest map (must NOT contain the
     * {@code checksum} key). Defined so that store-side hashing and load-side recomputation
     * converge on identical bytes by construction:
     *
     * <ul>
     *   <li>The map is first re-ordered through {@link #canonicalizeFieldOrder} — the
     *       shared fixed-field-order canonical form (store-side assembly already follows it;
     *       load-side parsed maps are re-ordered defensively through the same function).</li>
     *   <li>One JSON text round-trip ({@code serialize -> parseMap -> serialize}) normalizes
     *       number representations to their {@code parse∘serialize} fixed points: int/long
     *       decimal text is stable (platform TextScanner fast path), while decimals written
     *       from arbitrary {@code Number} subtypes (e.g. {@code BigDecimal "0.100"}, scientific
     *       notation) converge to the {@code Double.toString} fixed point. Both sides run the
     *       same normalization, so {@code writeHash == loadRecomputedHash} holds structurally.
     *       This is also the platform-baseline tripwire anchor: if JsonTool map/number
     *       semantics ever change, the determinism test goes red.</li>
     * </ul>
     *
     * <p>Digest: SHA-256 hex via core {@link SstFileChecksum}.
     */
    static String computeManifestChecksumHex(Map<String, Object> manifestMap) {
        return computeCanonicalChecksumHex(manifestMap, MANIFEST_FIELD_ORDER);
    }

    /**
     * Canonical integrity checksum shared by the epoch manifest and
     * the {@code .checkpoint} body (must NOT contain the {@code checksum} key). Defined
     * so that store-side hashing and load-side recomputation converge on identical
     * bytes by construction:
     *
     * <ul>
     *   <li>The map is first re-ordered through the given field order — the shared
     *       fixed-field-order canonical form (store-side assembly already follows it;
     *       load-side parsed maps are re-ordered defensively through the same
     *       function).</li>
     *   <li>One JSON text round-trip ({@code serialize -> parseMap -> serialize}) normalizes
     *       number representations to their {@code parse∘serialize} fixed points: int/long
     *       decimal text is stable (platform TextScanner fast path), while decimals written
     *       from arbitrary {@code Number} subtypes (e.g. {@code BigDecimal "0.100"}, scientific
     *       notation) converge to the {@code Double.toString} fixed point. Both sides run the
     *       same normalization, so {@code writeHash == loadRecomputedHash} holds structurally.
     *       This is also the platform-baseline tripwire anchor: if JsonTool map/number
     *       semantics ever change, the determinism test goes red.</li>
     * </ul>
     *
     * <p>Digest: SHA-256 hex via core {@link SstFileChecksum}.
     */
    static String computeCanonicalChecksumHex(Map<String, Object> map,
                                              java.util.List<String> fieldOrder) {
        Map<String, Object> canonical = canonicalizeFieldOrder(map, fieldOrder);
        // JSON text round-trip: the live store-side map may contain non-JSON-native
        // values (e.g. keyed-state POJOs that JsonTool serializes into
        // {"nopElementType":...,"nopItems":[...]} trees). Re-parsing the serialized
        // text collapses them into plain Map/List/Number structures, so the
        // load-side map (already parsed) and the store-side map hash identical
        // content. normalizeNumbersDeep then pins number representations to their
        // fixed point (BigDecimal/Long keys included).
        Map<String, Object> reparsed = JsonTool.parseMap(JsonTool.serialize(canonical, false));
        Map<String, Object> normalized = normalizeNumbersDeep(reparsed);
        String normalizedText = JsonTool.serialize(normalized, false);
        return SstFileChecksum.sha256Hex(normalizedText.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Recursively normalize all numeric values in a map to their canonical form.
     * This ensures that BigDecimal("0.100") and Double(0.1) produce the same
     * checksum after a JSON round-trip. Non-Number values and nested maps/lists
     * are handled recursively.
     */
    private static Map<String, Object> normalizeNumbersDeep(Map<String, Object> map) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : map.entrySet()) {
            result.put(entry.getKey(), normalizeValue(entry.getValue()));
        }
        return result;
    }

    private static Object normalizeValue(Object value) {
        if (value instanceof Number) {
            Number num = (Number) value;
            double d = num.doubleValue();
            if (d == Math.floor(d) && !Double.isInfinite(d)) {
                long l = num.longValue();
                if (l >= Integer.MIN_VALUE && l <= Integer.MAX_VALUE) {
                    return (int) l;
                }
                return l;
            }
            return d;
        }
        if (value instanceof Map) {
            @SuppressWarnings("unchecked")
            Map<?, ?> rawMap = (Map<?, ?>) value;
            Map<String, Object> nested = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : rawMap.entrySet()) {
                String key = entry.getKey() instanceof String
                        ? (String) entry.getKey()
                        : String.valueOf(entry.getKey());
                nested.put(key, normalizeValue(entry.getValue()));
            }
            return normalizeNumbersDeep(nested);
        }
        if (value instanceof java.util.List) {
            java.util.List<?> list = (java.util.List<?>) value;
            java.util.List<Object> normalized = new java.util.ArrayList<>(list.size());
            for (Object item : list) {
                if (item instanceof Map) {
                    @SuppressWarnings("unchecked")
                    Map<?, ?> rawNestedMap = (Map<?, ?>) item;
                    Map<String, Object> nestedMap = new LinkedHashMap<>();
                    for (Map.Entry<?, ?> entry : rawNestedMap.entrySet()) {
                        String key = entry.getKey() instanceof String
                                ? (String) entry.getKey()
                                : String.valueOf(entry.getKey());
                        nestedMap.put(key, normalizeValue(entry.getValue()));
                    }
                    normalized.add(normalizeNumbersDeep(nestedMap));
                } else {
                    normalized.add(normalizeValue(item));
                }
            }
            return normalized;
        }
        return value;
    }

    /**
     * Re-orders a map into the given canonical field order; keys not
     * in the list (forward-compat extras) keep their document order after the known
     * fields. Used by both the store-side and the load-side checksum paths — one
     * canonicalization function, no second assembly implementation to drift.
     */
    static Map<String, Object> canonicalizeFieldOrder(Map<String, Object> map,
                                                      java.util.List<String> fieldOrder) {
        Map<String, Object> ordered = new LinkedHashMap<>();
        for (String key : fieldOrder) {
            if (map.containsKey(key)) {
                ordered.put(key, map.get(key));
            }
        }
        for (Map.Entry<String, Object> entry : map.entrySet()) {
            if (!ordered.containsKey(entry.getKey())) {
                ordered.put(entry.getKey(), entry.getValue());
            }
        }
        return ordered;
    }

    public static EpochManifest deserializeEpochManifest(byte[] data) {
        if (data == null) {
            return null;
        }
        if (data.length == 0) {
            // Audit 2026-12-30 (runtime SerDe gate, mirrors the body-path ST-06):
            // an existing-but-empty manifest record is corruption (truncated write),
            // not an absent store — callers pass non-null bytes only when the file/row
            // exists. Folding it into null silently cold-starts a stateful job.
            throw corruptCheckpointRecord(null, java.util.List.of("epochId", "jobId", "pipelineId"),
                    "epoch manifest record is empty (0 bytes)");
        }
        String json = new String(data, StandardCharsets.UTF_8);
        Map<String, Object> map;
        try {
            map = JsonTool.parseMap(json);
        } catch (Exception parseFailure) {
            // ST-06 parity: an existing but unparseable manifest is corruption, not
            // an empty store — fail loud (typed) instead of folding into "no durable
            // checkpoint → fresh start", and don't let a raw parse exception escape
            // untyped (audit 2026-12-30).
            throw corruptCheckpointRecord(null, java.util.List.of("epochId", "jobId", "pipelineId"),
                    "epoch manifest record is not a valid JSON object: " + parseFailure);
        }
        if (map == null) {
            throw corruptCheckpointRecord(null, java.util.List.of("epochId", "jobId", "pipelineId"),
                    "epoch manifest record is not a JSON object");
        }

        int formatVersion = detectFormatVersion(map);
        if (formatVersion < CURRENT_FORMAT_VERSION) {
            LOG.debug("Deserializing legacy epoch manifest (formatVersion={}, current={}) — backward-compatible",
                    formatVersion, CURRENT_FORMAT_VERSION);
        }

        long epochId = map.get("epochId") instanceof Number ? ((Number) map.get("epochId")).longValue() : -1;
        String jobId = (String) map.get("jobId");
        String pipelineId = (String) map.get("pipelineId");
        long timestamp = map.get("timestamp") instanceof Number ? ((Number) map.get("timestamp")).longValue() : 0;

        // ST-06: a manifest that exists but lacks its required identity fields is
        // corruption — returning defaults (-1 / null) used to flow into restore
        // matching as a ghost "no identity" record instead of a typed failure.
        java.util.List<String> missingFields = new java.util.ArrayList<>(3);
        if (epochId < 0) {
            missingFields.add("epochId");
        }
        if (jobId == null) {
            missingFields.add("jobId");
        }
        if (pipelineId == null) {
            missingFields.add("pipelineId");
        }
        if (!missingFields.isEmpty()) {
            throw corruptCheckpointRecord(map, missingFields,
                    "epoch manifest record is missing required identity fields: "
                            + String.join(", ", missingFields));
        }

        // Read-side version semantics. Envelope above current = future format we
        // cannot interpret — fail fast. The manifest-level
        // stateFormatVersion field, when PRESENT, must equal the envelope version: the new
        // writer always writes both from the same single version truth, so an inconsistent
        // pair (e.g. envelope=2, field=3) is anomalous/tampered. Field absent (legacy) is
        // tolerated — 0 sentinel on the bean.
        if (formatVersion > CURRENT_FORMAT_VERSION) {
            throw unsupportedFormatVersion(map, formatVersion, CheckpointFormatVersions.UNSET_FORMAT_VERSION);
        }
        int stateFormatVersion = readStateFormatVersion(map, formatVersion);

        // Checksum verification — present means verify (typed fail-fast on
        // mismatch), absent means a legacy manifest without a checksum field
        // (tolerated skip, debug-logged like the legacy format-version tolerance above).
        String storedChecksum = verifyManifestChecksum(map);

        String checkpointTypeName = (String) map.get("checkpointType");
        CheckpointType checkpointType = checkpointTypeName != null
                ? parseCheckpointType(map, checkpointTypeName)
                : null;

        String stateName = (String) map.get("state");
        EpochState epochState = stateName != null ? parseEpochState(map, stateName) : null;

        Map<TaskLocation, TaskStateSnapshot> taskSnapshots =
                deserializeTaskSnapshots(map, jobId, pipelineId);

        StreamModelFingerprint fingerprint = deserializeStreamModelFingerprint(map);

        java.util.List<StateSegmentDescriptor> segments = deserializeSegments(map);

        // Deserialize per-source-vertex enumerator snapshots when present.
        // Backward compatible: absent on legacy checkpoints → empty map.
        Map<String, SourceEnumeratorSnapshot> enumeratorSnapshots =
                deserializeSourceEnumeratorSnapshots(map);

        EpochManifest manifest = new EpochManifest(epochId, jobId, pipelineId, timestamp,
                checkpointType, epochState, taskSnapshots, fingerprint, segments,
                enumeratorSnapshots, stateFormatVersion, storedChecksum);
        io.nop.stream.core.model.graph.GraphIRFingerprint irFingerprint =
                deserializeGraphIRFingerprint(map);
        if (irFingerprint != null)
            manifest.setGraphIRFingerprint(irFingerprint);
        return manifest;
    }

    /**
     * WI4: deserializes the {@code graphIRFingerprint} field into a
     * {@link io.nop.stream.core.model.graph.GraphIRFingerprint}. Absent field →
     * {@code null} (legacy manifests). PRESENT-but-incomplete (missing version or
     * digest — torn write / tampering) is a typed fail-closed error, NOT a silent
     * legacy skip: a partial fingerprint must never downgrade to "gate absent"
     * (E3 R1 Major-2 — the gate exists to fail closed).
     */
    private static io.nop.stream.core.model.graph.GraphIRFingerprint deserializeGraphIRFingerprint(
            Map<String, Object> map) {
        Object fpObj = map.get("graphIRFingerprint");
        if (fpObj == null)
            return null;
        if (!(fpObj instanceof Map)) {
            throw new StreamException(ERR_STREAM_INVALID_STATE).param(ARG_DETAIL,
                    "malformed graphIRFingerprint entry: expected an object, got "
                            + fpObj.getClass().getName() + " — refusing to treat a present "
                            + "fingerprint as absent (IR restore gate must fail closed)");
        }
        Map<String, Object> fpMap = (Map<String, Object>) fpObj;
        String version = (String) fpMap.get("hashFaceVersion");
        String digest = (String) fpMap.get("digest");
        if (version == null || digest == null || String.valueOf(version).isEmpty()
                || String.valueOf(digest).isEmpty()) {
            throw new StreamException(ERR_STREAM_INVALID_STATE).param(ARG_DETAIL,
                    "malformed graphIRFingerprint entry: hashFaceVersion/digest missing "
                            + "or blank — refusing to treat a present fingerprint as absent "
                            + "(IR restore gate must fail closed)");
        }
        Object face = fpMap.get("hashFaceJson");
        return io.nop.stream.core.model.graph.GraphIRFingerprint.fromStored(
                version, digest, face instanceof String ? (String) face : null);
    }

    /**
     * Reads the manifest-level {@code stateFormatVersion} field. When PRESENT it
     * must be a number equal to the envelope version and not above the current version:
     * the new writer always writes both from the same single version truth, so an
     * inconsistent pair (e.g. envelope=2, field=3) is anomalous/tampered. Field absent
     * (legacy) is tolerated — {@link CheckpointFormatVersions#UNSET_FORMAT_VERSION}
     * sentinel on the bean. An older-but-consistent version is debug-logged and accepted
     * (backward-compatible).
     */
    private static int readStateFormatVersion(Map<String, Object> map, int formatVersion) {
        int stateFormatVersion = CheckpointFormatVersions.UNSET_FORMAT_VERSION;
        Object sfvObj = map.get(STATE_FORMAT_VERSION_KEY);
        if (sfvObj != null) {
            if (!(sfvObj instanceof Number)) {
                throw unsupportedFormatVersion(map, formatVersion, -1);
            }
            stateFormatVersion = ((Number) sfvObj).intValue();
            if (stateFormatVersion != formatVersion || stateFormatVersion > CURRENT_FORMAT_VERSION) {
                throw unsupportedFormatVersion(map, formatVersion, stateFormatVersion);
            }
            if (stateFormatVersion < CURRENT_FORMAT_VERSION) {
                LOG.debug("Epoch manifest carries older state format version {} (current={}) — backward-compatible",
                        stateFormatVersion, CURRENT_FORMAT_VERSION);
            }
        }
        return stateFormatVersion;
    }

    /**
     * Verifies the manifest integrity checksum. Present means verify (typed
     * fail-fast on mismatch), absent means a legacy manifest without a checksum
     * field (tolerated skip, debug-logged like the legacy format-version tolerance).
     *
     * @return the stored checksum string when present, {@code null} for legacy manifests.
     */
    private static String verifyManifestChecksum(Map<String, Object> map) {
        String storedChecksum = null;
        Object checksumObj = map.get(CHECKSUM_KEY);
        if (checksumObj != null) {
            if (!(checksumObj instanceof String)) {
                throw checkpointChecksumMismatch(map, String.valueOf(checksumObj), "non-string checksum value");
            }
            storedChecksum = (String) checksumObj;
            Map<String, Object> payloadOnly = new LinkedHashMap<>(map);
            payloadOnly.remove(CHECKSUM_KEY);
            String recomputed = computeManifestChecksumHex(payloadOnly);
            if (!storedChecksum.equals(recomputed)) {
                throw checkpointChecksumMismatch(map, storedChecksum, recomputed);
            }
        } else {
            LOG.debug("Epoch manifest carries no checksum (pre-Stage-51 legacy bytes) — skipping integrity verification");
        }
        return storedChecksum;
    }

    /**
     * Deserializes the {@code taskSnapshots} field: a map of TaskLocation keys (parsed
     * via {@link #stringToTaskLocation}, with a jobId/pipelineId/vertexId/0 fallback on
     * unparseable keys) to {@link TaskStateSnapshot} values. Absent field → empty map.
     */
    private static Map<TaskLocation, TaskStateSnapshot> deserializeTaskSnapshots(Map<String, Object> map,
                                                                                 String jobId, String pipelineId) {
        Map<TaskLocation, TaskStateSnapshot> taskSnapshots = new LinkedHashMap<>();
        Map<String, Object> taskSnapshotsMap = map.get("taskSnapshots") instanceof Map
                ? (Map<String, Object>) map.get("taskSnapshots") : null;
        if (taskSnapshotsMap != null) {
            for (Map.Entry<String, Object> entry : taskSnapshotsMap.entrySet()) {
                TaskLocation taskLocation;
                try {
                    taskLocation = stringToTaskLocation(entry.getKey());
                } catch (Exception e) {
                    LOG.warn("Failed to parse TaskLocation from key '{}' in epoch manifest, using fallback", entry.getKey(), e);
                    taskLocation = new TaskLocation(jobId, pipelineId, entry.getKey(), 0);
                }
                if (!(entry.getValue() instanceof Map)) {
                    LOG.warn("Skipping non-map task snapshot for key '{}' in epoch manifest", entry.getKey());
                    continue;
                }
                Map<String, Object> stateMap = (Map<String, Object>) entry.getValue();
                TaskStateSnapshot snapshot = deserializeTaskStateSnapshot(stateMap, taskLocation);
                taskSnapshots.put(taskLocation, snapshot);
            }
        }
        return taskSnapshots;
    }

    /**
     * Deserializes the {@code streamModelFingerprint} field into a
     * {@link StreamModelFingerprint}. Absent field → {@code null}.
     */
    private static StreamModelFingerprint deserializeStreamModelFingerprint(Map<String, Object> map) {
        StreamModelFingerprint fingerprint = null;
        Map<String, Object> fpMap = (Map<String, Object>) map.get("streamModelFingerprint");
        if (fpMap != null) {
            StreamModelFingerprint.Builder fpBuilder = StreamModelFingerprint.builder();
            fpBuilder.version((String) fpMap.get("version"));
            fpBuilder.dagTopologyHash((String) fpMap.get("dagTopologyHash"));
            fpBuilder.requirementsHash((String) fpMap.get("requirementsHash"));
            fpBuilder.checkpointParticipantsHash((String) fpMap.get("checkpointParticipantsHash"));
            Map<String, String> compHashes = (Map<String, String>) fpMap.get("componentHashes");
            if (compHashes != null) {
                for (Map.Entry<String, String> e : compHashes.entrySet()) {
                    fpBuilder.addComponentHash(e.getKey(), e.getValue());
                }
            }
            fingerprint = fpBuilder.build();
        }
        return fingerprint;
    }

    /**
     * Typed enum/cast resolution for corrupt documents (audit 2026-12-30): the same
     * class converts every structural anomaly into {@code ERR_STREAM_CHECKPOINT_*}
     * typed failures — an unknown enum constant (format written by a newer minor) or
     * a wrongly-typed field in a tampered/truncated document must answer through the
     * same discipline, not as a bare {@link IllegalArgumentException}/
     * {@link ClassCastException} without jobId/epoch context.
     */
    private static CheckpointType parseCheckpointType(Map<String, Object> map, String name) {
        try {
            return CheckpointType.valueOf(name);
        } catch (IllegalArgumentException e) {
            throw corruptCheckpointRecord(map, java.util.List.of("checkpointType"),
                    "unknown checkpointType '" + name + "' — the record was written by an"
                            + " incompatible version or is corrupted");
        }
    }

    private static EpochState parseEpochState(Map<String, Object> map, String name) {
        try {
            return EpochState.valueOf(name);
        } catch (IllegalArgumentException e) {
            throw corruptCheckpointRecord(map, java.util.List.of("state"),
                    "unknown epoch state '" + name + "' — the record was written by an"
                            + " incompatible version or is corrupted");
        }
    }

    /**
     * Deserializes the {@code segments} field into {@link StateSegmentDescriptor}s
     * (schemaVersion defaults to 1 when absent/non-numeric). Absent field → empty list.
     */
    private static java.util.List<StateSegmentDescriptor> deserializeSegments(Map<String, Object> map) {
        java.util.List<StateSegmentDescriptor> segments = new java.util.ArrayList<>();
        Object raw = map.get("segments");
        if (raw != null && !(raw instanceof java.util.List)) {
            throw corruptCheckpointRecord(map, java.util.List.of("segments"),
                    "segments field is not a list (got " + raw.getClass().getName() + ")");
        }
        java.util.List<Map<String, Object>> segmentsList = (java.util.List<Map<String, Object>>) raw;
        if (segmentsList != null) {
            for (Map<String, Object> segMap : segmentsList) {
                segments.add(new StateSegmentDescriptor(
                        (String) segMap.get("segmentType"),
                        (String) segMap.get("path"),
                        (String) segMap.get("codec"),
                        (String) segMap.get("checksum"),
                        segMap.get("schemaVersion") instanceof Number ? ((Number) segMap.get("schemaVersion")).intValue() : 1
                ));
            }
        }
        return segments;
    }

    /**
     * Deserializes the per-source-vertex {@code sourceEnumeratorSnapshots}
     * field (Base64 {@code stateBytes} + version). Absent field → empty map
     * (backward compatible with legacy checkpoints).
     */
    private static Map<String, SourceEnumeratorSnapshot> deserializeSourceEnumeratorSnapshots(Map<String, Object> map) {
        Map<String, SourceEnumeratorSnapshot> enumeratorSnapshots = new LinkedHashMap<>();
        Map<String, Object> enumeratorMap = map.get("sourceEnumeratorSnapshots") instanceof Map
                ? (Map<String, Object>) map.get("sourceEnumeratorSnapshots") : null;
        if (enumeratorMap != null) {
            for (Map.Entry<String, Object> entry : enumeratorMap.entrySet()) {
                if (!(entry.getValue() instanceof Map)) {
                    LOG.warn("Skipping non-map source enumerator snapshot for key '{}'", entry.getKey());
                    continue;
                }
                Map<String, Object> snapMap = (Map<String, Object>) entry.getValue();
                int version = snapMap.get("version") instanceof Number ? ((Number) snapMap.get("version")).intValue() : 0;
                String b64 = (String) snapMap.get("stateBytes");
                byte[] stateBytes = (b64 != null)
                        ? java.util.Base64.getDecoder().decode(b64)
                        : new byte[0];
                enumeratorSnapshots.put(entry.getKey(), new SourceEnumeratorSnapshot(version, stateBytes));
            }
        }
        return enumeratorSnapshots;
    }

    /**
     * Typed fail-fast for an unreadable version face. Localization params carry
     * jobId/epochId (best-effort — garbage bytes may lack them) plus both version faces and
     * the current supported version.
     */
    private static io.nop.api.core.exceptions.NopException unsupportedFormatVersion(
            Map<String, Object> map, int formatVersion, int stateFormatVersion) {
        return new StreamException(ERR_STREAM_CHECKPOINT_FORMAT_VERSION_UNSUPPORTED)
                .param(ARG_JOB_ID, map.get("jobId") instanceof String ? map.get("jobId") : null)
                .param(ARG_EPOCH_ID, map.get("epochId") instanceof Number
                        ? ((Number) map.get("epochId")).longValue()
                        : (map.get("checkpointId") instanceof Number ? ((Number) map.get("checkpointId")).longValue() : -1L))
                .param(ARG_FORMAT_VERSION, formatVersion)
                .param(ARG_STATE_FORMAT_VERSION, stateFormatVersion)
                .param(ARG_CURRENT_FORMAT_VERSION, CURRENT_FORMAT_VERSION);
    }

    /**
     * Typed fail-fast for checksum verification failure ({@code stored}
     * value is what the document claimed, {@code recomputed} is what the restore path
     * calculated) — shared by the epoch manifest and the {@code .checkpoint} body paths.
     */
    private static io.nop.api.core.exceptions.NopException checkpointChecksumMismatch(
            Map<String, Object> map, String stored, String recomputed) {
        return new StreamException(ERR_STREAM_CHECKPOINT_CHECKSUM_MISMATCH)
                .param(ARG_JOB_ID, map.get("jobId") instanceof String ? map.get("jobId") : null)
                .param(ARG_EPOCH_ID, map.get("epochId") instanceof Number
                        ? ((Number) map.get("epochId")).longValue()
                        : (map.get("checkpointId") instanceof Number ? ((Number) map.get("checkpointId")).longValue() : -1L))
                .param(ARG_EXPECTED_CHECKSUM, stored)
                .param(ARG_ACTUAL_CHECKSUM, recomputed);
    }

    /**
     * ST-06: typed fail-fast for a checkpoint record that exists but cannot be
     * interpreted (missing required identity fields, or not a JSON object).
     * Carries whatever identity context the record still provides (jobId /
     * checkpointId) plus the concrete defect, so the corrupt row is attributable
     * instead of silently collapsing into "no checkpoint found".
     */
    private static io.nop.api.core.exceptions.NopException corruptCheckpointRecord(
            Map<String, Object> map, java.util.List<String> missingFields, String detail) {
        return new StreamException(ERR_STREAM_CHECKPOINT_DATA_CORRUPT)
                .param(ARG_JOB_ID, map != null && map.get("jobId") instanceof String ? (String) map.get("jobId") : null)
                .param(ARG_EPOCH_ID, map != null && map.get("checkpointId") instanceof Number
                        ? ((Number) map.get("checkpointId")).longValue() : -1L)
                .param(ARG_MISSING_FIELDS, String.join(", ", missingFields))
                .param(ARG_DETAIL, detail);
    }

    public static String taskLocationToString(TaskLocation loc) {
        return loc.getJobId() + "|" + loc.getPipelineId() + "|" + loc.getVertexId() + "|" + loc.getTaskIndex();
    }

    public static TaskLocation stringToTaskLocation(String str) {
        String[] parts = str.split("\\|");
        if (parts.length != 4) {
            throw new StreamException(ERR_STREAM_INVALID_ARG)
                    .param(ARG_ARG_NAME, "taskLocation")
                    .param(ARG_DETAIL, "Invalid TaskLocation string: " + str);
        }
        return new TaskLocation(parts[0], parts[1], parts[2], Integer.parseInt(parts[3]));
    }

    public static Map<String, Object> serializeTaskStateSnapshot(TaskStateSnapshot snapshot) {
        Map<String, Object> map = new LinkedHashMap<>();
        if (snapshot.getOperatorStates() != null && !snapshot.getOperatorStates().isEmpty()) {
            map.put("operatorStates", serializeOperatorStates(snapshot.getOperatorStates()));
        }
        if (snapshot.getKeyedStates() != null && !snapshot.getKeyedStates().isEmpty()) {
            map.put("keyedStates", snapshot.getKeyedStates());
        }
        // Persist key-group ownership metadata so a rescale restore
        // can read the recorded range instead of re-deriving it. Backward
        // compatible: absent on legacy checkpoints.
        if (snapshot instanceof TaskEpochSnapshot) {
            TaskEpochSnapshot epoch = (TaskEpochSnapshot) snapshot;
            if (epoch.isKeyGroupOwnershipMaterialized()) {
                map.put("parallelism", epoch.getParallelism());
                map.put("maxParallelism", epoch.getMaxParallelism());
                map.put("keyGroupRangeStart", epoch.getKeyGroupRangeStart());
                map.put("keyGroupRangeEnd", epoch.getKeyGroupRangeEnd());
            }
            // Persist unaligned-checkpoint channel state when present.
            // Absent on aligned checkpoints / legacy snapshots (backward compatible).
            ChannelState channelState = epoch.getChannelState();
            if (channelState != null) {
                Map<String, Object> csForm = channelState.toSerializableForm();
                if (csForm != null && !csForm.isEmpty()) {
                    map.put("channelState", csForm);
                }
            }
        }
        return map;
    }

    public static TaskStateSnapshot deserializeTaskStateSnapshot(Map<String, Object> map, TaskLocation taskLocation) {
        if (map == null) {
            return null;
        }
        TaskStateSnapshot snapshot = new TaskStateSnapshot(taskLocation);

        Map<String, Object> operatorStates = map.get("operatorStates") instanceof Map
                ? (Map<String, Object>) map.get("operatorStates") : null;
        if (operatorStates != null) {
            for (Map.Entry<String, Object> entry : operatorStates.entrySet()) {
                snapshot.putOperatorState(entry.getKey(),
                        deserializeOperatorState(entry.getValue()));
            }
        }

        Map<String, Object> keyedStates = map.get("keyedStates") instanceof Map
                ? (Map<String, Object>) map.get("keyedStates") : null;
        if (keyedStates != null) {
            for (Map.Entry<String, Object> entry : keyedStates.entrySet()) {
                snapshot.putKeyedState(entry.getKey(), entry.getValue());
            }
        }

        // Reload key-group ownership metadata when present.
        Object kgrs = map.get("keyGroupRangeStart");
        Object csObj = map.get("channelState");
        if (kgrs instanceof Number || csObj instanceof Map) {
            TaskEpochSnapshot epoch = TaskEpochSnapshot.fromTaskStateSnapshot(snapshot);
            if (kgrs instanceof Number) {
                epoch.setParallelism(intField(map, "parallelism", 1));
                epoch.setMaxParallelism(intField(map, "maxParallelism",
                        io.nop.stream.core.common.state.shard.KeyGroup.DEFAULT_MAX_PARALLELISM));
                epoch.setKeyGroupRangeStart(((Number) kgrs).intValue());
                Object kgre = map.get("keyGroupRangeEnd");
                if (kgre instanceof Number) {
                    epoch.setKeyGroupRangeEnd(((Number) kgre).intValue());
                }
            }
            // Reload unaligned-checkpoint channel state when present.
            if (csObj instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> csMap = (Map<String, Object>) csObj;
                epoch.setChannelState(ChannelState.fromSerializableForm(csMap));
            }
            return epoch;
        }

        return snapshot;
    }

    private static int intField(Map<String, Object> map, String key, int defaultValue) {
        Object v = map.get(key);
        return (v instanceof Number) ? ((Number) v).intValue() : defaultValue;
    }

    /**
     * Converts operator-state values that are not JSON-safe (not Nop {@code @DataBean}s)
     * into plain JSON-safe map forms, so the checkpoint JSON persist path can store them.
     * Currently handled: {@code HeapInternalTimerService.TimerSnapshot},
     * {@code WindowOperator.PaneTrackingSnapshot},
     * {@code WindowOperator.ActiveWindowSnapshot}, and {@code SimpleAccumulator} values
     * (trigger-accumulators map). Everything else passes through unchanged.
     */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> serializeOperatorStates(Map<String, Object> operatorStates) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : operatorStates.entrySet()) {
            Object value = entry.getValue();
            if (value instanceof io.nop.stream.core.operators.HeapInternalTimerService.TimerSnapshot) {
                result.put(entry.getKey(),
                        ((io.nop.stream.core.operators.HeapInternalTimerService.TimerSnapshot<?, ?>) value)
                                .toSerializableForm());
            } else if (value instanceof io.nop.stream.core.operators.windowing.WindowOperator.PaneTrackingSnapshot) {
                result.put(entry.getKey(),
                        ((io.nop.stream.core.operators.windowing.WindowOperator.PaneTrackingSnapshot) value)
                                .toSerializableForm());
            } else if (value instanceof io.nop.stream.core.operators.windowing.WindowOperator.ActiveWindowSnapshot) {
                // WI8 R-registry (plan 2332): the active-window registry rides the
                // operator-state transport as a self-describing form; without this
                // branch the JSON persist path cannot round-trip the registry and a
                // restored operator would re-announce OPEN for in-flight windows.
                result.put(entry.getKey(),
                        ((io.nop.stream.core.operators.windowing.WindowOperator.ActiveWindowSnapshot) value)
                                .toSerializableForm());
            } else if (value instanceof io.nop.stream.core.common.buffer.PerKeyOrderedBuffer) {
                // R5 KR-7: the join/over-window working views ride the
                // operator-state transport as a self-describing form; without
                // this branch the durable (only-data-bean) default throws at
                // persist and a degraded config silently restores an empty view.
                result.put(entry.getKey(),
                        ((io.nop.stream.core.common.buffer.PerKeyOrderedBuffer<?, ?>) value).toSerializableForm());
            } else if (isAccumulatorMap(value)) {
                Map<String, Object> accMap = (Map<String, Object>) value;
                Map<String, Object> accForms = new LinkedHashMap<>();
                for (Map.Entry<String, Object> accEntry : accMap.entrySet()) {
                    accForms.put(accEntry.getKey(), accumulatorToForm(
                            (io.nop.stream.core.common.accumulators.SimpleAccumulator<?>) accEntry.getValue()));
                }
                result.put(entry.getKey(), accForms);
            } else {
                result.put(entry.getKey(), value);
            }
        }
        return result;
    }

    private static boolean isAccumulatorMap(Object value) {
        if (!(value instanceof Map)) {
            return false;
        }
        Map<?, ?> map = (Map<?, ?>) value;
        if (map.isEmpty()) {
            return false;
        }
        for (Object v : map.values()) {
            if (!(v instanceof io.nop.stream.core.common.accumulators.SimpleAccumulator)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Rebuilds typed operator-state values from their JSON-safe forms (the inverse of
     * {@link #serializeOperatorStates}). Self-describing {@code "@type"} markers route
     * each form back to its original type; unknown / plain maps pass through unchanged.
     */
    @SuppressWarnings("unchecked")
    private static Object deserializeOperatorState(Object value) {
        if (!(value instanceof Map)) {
            return value;
        }
        Map<String, Object> form = (Map<String, Object>) value;
        Object type = form.get("@type");
        if ("TimerSnapshot".equals(type)) {
            return io.nop.stream.core.operators.HeapInternalTimerService.TimerSnapshot.fromSerializableForm(form);
        }
        if ("PaneTrackingSnapshot".equals(type)) {
            return io.nop.stream.core.operators.windowing.WindowOperator.PaneTrackingSnapshot.fromSerializableForm(form);
        }
        if ("ActiveWindowSnapshot".equals(type)) {
            return io.nop.stream.core.operators.windowing.WindowOperator.ActiveWindowSnapshot
                    .fromSerializableForm(form);
        }
        if ("PerKeyOrderedBuffer".equals(type)) {
            return io.nop.stream.core.common.buffer.PerKeyOrderedBuffer.fromSerializableForm(form);
        }
        if (isAccumulatorFormMap(form)) {
            Map<String, Object> accMap = new LinkedHashMap<>();
            for (Map.Entry<String, Object> accEntry : form.entrySet()) {
                accMap.put(accEntry.getKey(),
                        accumulatorFromForm((Map<String, Object>) accEntry.getValue()));
            }
            return accMap;
        }
        return value;
    }

    /**
     * Accumulator map form detection: every value is a self-describing
     * {@code {"@type": <accumulator class>, "localValue": ...}} map.
     */
    private static boolean isAccumulatorFormMap(Map<String, Object> form) {
        if (form.isEmpty()) {
            return false;
        }
        for (Object v : form.values()) {
            if (!(v instanceof Map)) {
                return false;
            }
            Object vt = ((Map<String, Object>) v).get("@type");
            if (!(vt instanceof String) || ((String) vt).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    /**
     * JSON-safe form of a {@code SimpleAccumulator}: the concrete class name plus the
     * accumulated local value (re-accumulated on restore via the no-arg constructor +
     * {@code add}).
     */
    private static Map<String, Object> accumulatorToForm(io.nop.stream.core.common.accumulators.SimpleAccumulator<?> acc) {
        Map<String, Object> form = new LinkedHashMap<>();
        form.put("@type", acc.getClass().getName());
        form.put("localValue", acc.getLocalValue());
        return form;
    }

    private static io.nop.stream.core.common.accumulators.SimpleAccumulator<?> accumulatorFromForm(Map<String, Object> form) {
        String typeName = (String) form.get("@type");
        io.nop.stream.core.common.accumulators.SimpleAccumulator<?> acc;
        try {
            io.nop.stream.core.util.ClassNameValidator.validateAccumulatorClass(typeName);
            acc = (io.nop.stream.core.common.accumulators.SimpleAccumulator<?>)
                    Class.forName(typeName).getDeclaredConstructor().newInstance();
        } catch (Exception e) {
            throw new StreamException(io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_STATE_ERROR, e)
                    .param(ARG_DETAIL, "Failed to recreate accumulator of type " + typeName);
        }
        Object localValue = form.get("localValue");
        if (localValue != null) {
            ((io.nop.stream.core.common.accumulators.SimpleAccumulator<Object>) acc).add(localValue);
        }
        return acc;
    }

    /**
     * Detect the format version from a deserialized JSON map. Absent
     * {@code formatVersion} field means legacy version {@code 1}; otherwise the explicit
     * integer value is used. Never throws — unknown / non-numeric values are treated as legacy.
     */
    private static int detectFormatVersion(Map<String, Object> map) {
        Object v = map.get(FORMAT_VERSION_KEY);
        if (v instanceof Number) {
            return ((Number) v).intValue();
        }
        return LEGACY_FORMAT_VERSION;
    }
}
