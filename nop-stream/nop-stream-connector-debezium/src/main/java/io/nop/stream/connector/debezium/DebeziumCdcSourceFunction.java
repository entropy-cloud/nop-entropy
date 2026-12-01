/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.connector.debezium;

import java.io.IOException;
import java.io.ObjectInputStream;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import io.nop.api.core.util.ICancellable;
import io.nop.credential.api.ICredentialProvider;
import io.nop.message.debezium.ChangeEvent;
import io.nop.message.debezium.DebeziumConfig;
import io.nop.message.debezium.DebeziumMessageSource;
import io.nop.message.debezium.engine.DebeziumEngineWrapper;
import io.nop.message.debezium.engine.NopStreamOffsetBackingStore;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.nop.stream.core.checkpoint.OperatorSnapshotResult;
import io.nop.stream.core.checkpoint.TaskStateSnapshot;
import io.nop.stream.core.common.functions.source.CheckpointedSourceFunction;
import io.nop.stream.core.common.functions.source.SourceConsistencyCapability;
import io.nop.stream.core.common.functions.source.SourceFunction;
import io.nop.stream.core.common.functions.source.SubtaskShardedSourceFunction;
import io.nop.stream.core.connector.ConnectivityCheckable;
import io.nop.stream.core.connector.DrainableSource;
import io.nop.stream.core.credentials.StreamCredentialSupport;
import io.nop.stream.core.exceptions.StreamException;

import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_ARG_NAME;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_STATE_NAME;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_CONFIG_ERROR;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_JOB_EXECUTE_FAILED;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_NULL_ARG;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_STATE_ERROR;

/**
 * CDC source function wrapping the embedded Debezium engine.
 *
 * <p>Implements {@link CheckpointedSourceFunction} so the CDC consumption offset participates in
 * the nop-stream checkpoint protocol. On checkpoint the Debezium offset map held by a
 * {@link NopStreamOffsetBackingStore} is snapshotted into the operator state under key
 * {@value #CDC_OFFSETS_KEY}; on recovery the offset map is restored into a freshly created store
 * so the engine resumes from the checkpointed position (no duplicates, no data loss).
 *
 * <p>See {@code ai-dev/design/nop-stream/connector-design.md} §5.4 for the full design rationale.
 */
public class DebeziumCdcSourceFunction implements SubtaskShardedSourceFunction<ChangeEvent>,
        DrainableSource<ChangeEvent>,
        CheckpointedSourceFunction<ChangeEvent>, ConnectivityCheckable {

    private static final long serialVersionUID = 1L;

    private static final Logger LOG = LoggerFactory.getLogger(DebeziumCdcSourceFunction.class);

    /**
     * CRA 8.44 R4-04 W-02 (C3-006; adjudication B.1): in-scope live-name claim registry —
     * {@code totalParallelism <= 1} instances register failure listeners under the bare
     * base name, so two same-named pipelines co-resident in one JVM used to let the
     * second {@code registerFailureListener} overwrite the first (failure events then
     * cross-route: the failing pipeline stays alive-looking, the healthy one dies
     * looking). The claim makes the second run fail typed BEFORE it enters the
     * try/finally — the rejected instance therefore owns no finally and can never
     * unregister the healthy instance's listener (M1 ownership argument). Values are
     * per-run claim tokens held by the owning run for its whole lifetime; removal is
     * always the two-arg conditional form. The carrier registry
     * ({@code DebeziumEngineWrapper.FAILURE_LISTENERS} put semantics) is deliberately
     * untouched — that face belongs to plan R4-24 (batch-external module, zero-diff red
     * line); the in-scope guard makes the overwriting call chain unreachable for every
     * caller that registers through this class.
     */
    private static final ConcurrentHashMap<String, Object> LIVE_CONNECTOR_CLAIMS =
            new ConcurrentHashMap<>();

    /**
     * Operator-state key under which the CDC offset map is persisted in the checkpoint snapshot.
     */
    public static final String CDC_OFFSETS_KEY = "cdc-offsets";

    /**
     * C3-014 ② (plan 2503 Phase 3): bounded budget for the engine terminality verification
     * applied after every in-scope stop face (aligned with the reader close chain's 5s join).
     */
    static final long ENGINE_TERMINATION_VERIFY_BUDGET_MILLIS = 5000L;

    /**
     * Debezium connector configuration. No longer {@code transient}: {@link DebeziumConfig}
     * implements {@link java.io.Serializable}, so the connection info survives cross-JVM recovery.
     * Credential fields may hold {@code credential:{id}#{field}} REFERENCES — the reference
     * string (not plaintext) is what persists here and in every serialization path (D4).
     */
    private DebeziumConfig config;

    /**
     * Item 20 (P-REQ-14, D4): the platform credential decryption point, injected per
     * JVM assembly (constructor or {@link #setCredentialProvider}). {@code transient}
     * on purpose: the function's Java-serialization path (deployment descriptor /
     * checkpoint recovery) must not carry the provider; each JVM re-injects it. When
     * the config carries credential references and this field is null, decryption
     * fails closed (typed error, never silent empty).
     */
    private transient volatile ICredentialProvider credentialProvider;

    private volatile boolean running = true;
    private volatile boolean draining = false;
    private final AtomicBoolean runEntered = new AtomicBoolean(false);
    private transient volatile CountDownLatch completionLatch;
    private volatile DebeziumMessageSource source;
    private volatile ICancellable subscription;
    /**
     * R5-CON-02/CON-03: first error observed on the CDC path — either the downstream
     * collector throwing inside the subscription consumer (previously swallowed by the
     * upstream dispatcher, silently dropping the event while its offset still advanced)
     * or a terminal Debezium engine failure (previously only an ERROR log line, leaving
     * the task RUNNING with a dead CDC stream). {@code run()} rethrows it after the wait
     * loop exits so the task is recognized as FAILED and the checkpoint offset is not
     * advanced past the failure.
     */
    private transient volatile Throwable pendingError;

    /**
     * Offset backing store backing the checkpoint round-trip. {@code transient} because it is
     * rebuilt by {@link #initializeState(TaskStateSnapshot)} on recovery (the offset data itself
     * is carried in the checkpoint, not in the serialized source instance).
     */
    private transient NopStreamOffsetBackingStore offsetStore;

    /**
     * Plan 2511 C8-001 (adjudication ⑥, legacy face): per-server last-emitted positions
     * recorded AFTER the downstream collector returns for each event, closing the same
     * store-leads-emission window the FLIP-27 reader closes (here the skew is ≈1 record —
     * the collect-直连 path). Non-transient: the table survives the deployment
     * serialization path so a checkpoint right after restore still carries positions.
     */
    private final LastEmittedOffsetTracker lastEmittedTracker = new LastEmittedOffsetTracker();

    /**
     * WI9 data-migration contract (ai-dev/design/nop-orm-data-migration-pipeline-design.md §4.2):
     * first-run CDC offset seeding. When non-null and the job has NO prior checkpoint
     * ({@code state == null}), the offset store is seeded with these entries AFTER the AR-03
     * stale-registry clear, so the engine resumes from the orchestrator-pinned position P0
     * (with {@code snapshot.mode=never}) instead of starting fresh. Serialized form is
     * {@code NopStreamOffsetBackingStore.toSerializable} (base64 key/value), which survives
     * Java serialization of this function. On recovery paths ({@code state != null}) the seed
     * is ignored — the checkpoint remains the single source of truth.
     */
    private Map<String, String> initialOffsets;

    /**
     * B-layer sharding identity (cdc-design.md §3.3): this copy's subtask index and the
     * total parallelism recorded at {@link #validateParallelism(int)} time. Defaults to the
     * single-instance identity (0, 1) — every pre-existing single-instance behavior is the
     * {@code totalParallelism == 1} path.
     */
    private int subtaskIndex;
    private int totalParallelism = 1;

    public DebeziumCdcSourceFunction(DebeziumConfig config) {
        this(config, null);
    }

    /**
     * Item 20 (P-REQ-14, D4): full constructor with the platform credential provider.
     * The provider decrypts {@code credential:{id}#{field}} references on the
     * engine-side transient path only — the original config (and therefore every
     * serialization/checkpoint path) keeps the reference string, never plaintext.
     */
    public DebeziumCdcSourceFunction(DebeziumConfig config, ICredentialProvider credentialProvider) {
        if (config == null) {
            throw new StreamException(ERR_STREAM_NULL_ARG).param(ARG_ARG_NAME, "config");
        }
        this.config = config;
        this.credentialProvider = credentialProvider;
        this.completionLatch = new CountDownLatch(1);
    }

    /**
     * Per-JVM (re-)injection point for the credential provider, e.g. after Java
     * deserialization of the deployment pipeline spec (the transient field is null
     * on the deserialized instance until the host injects it).
     */
    public void setCredentialProvider(ICredentialProvider credentialProvider) {
        this.credentialProvider = credentialProvider;
    }

    /** Test visibility: the persistent config (credential REFERENCE strings, not plaintext). */
    DebeziumConfig getConfigForTest() {
        return config;
    }

    /** Test visibility: the transient per-JVM credential provider. */
    ICredentialProvider getCredentialProviderForTest() {
        return credentialProvider;
    }

    private void readObject(ObjectInputStream in) throws IOException, ClassNotFoundException {
        in.defaultReadObject();
        if (config == null) {
            config = new DebeziumConfig();
        }
        completionLatch = new CountDownLatch(1);
    }

    /**
     * Returns the offset store currently bound to this source (may be null before
     * {@link #initializeState(TaskStateSnapshot)} runs). Primarily for tests.
     */
    public NopStreamOffsetBackingStore getOffsetStore() {
        return offsetStore;
    }

    /**
     * WI9 first-run offset seeding (data-migration pipeline, design §4.2). The serialized map
     * is injected before deployment; it only takes effect on the true first run (no prior
     * checkpoint), keeping the AR-03 no-stale-inheritance semantics intact.
     */
    public void setInitialOffsets(Map<String, String> initialOffsets) {
        this.initialOffsets = initialOffsets;
    }

    /** Test visibility: the persistent first-run seed (may be null). */
    Map<String, String> getInitialOffsetsForTest() {
        return initialOffsets;
    }

    /**
     * Always creates a fresh completion latch. Reusing the previous run's latch is
     * unsafe: {@link #cancel()} already counted it down, so {@code await} would return
     * immediately and the run loop would exit (silent EOS) on a region-restart re-run.
     */
    private void initCompletionLatch() {
        this.completionLatch = new CountDownLatch(1);
    }

    /**
     * Creates the {@link DebeziumMessageSource} used by {@link #run(SourceContext)}. Protected so
     * tests can inject a mock/test-double source without spinning up a real Debezium engine.
     *
     * @param config      the Debezium configuration
     * @param offsetStore the offset store (may be null on first run with no prior checkpoint)
     * @return a new message source wired to the offset store
     */
    protected DebeziumMessageSource createMessageSource(DebeziumConfig config,
                                                        NopStreamOffsetBackingStore offsetStore) {
        return new DebeziumMessageSource(config, offsetStore);
    }

    @Override
    public void run(SourceContext<ChangeEvent> ctx) throws Exception {
        if (!runEntered.compareAndSet(false, true)) {
            // W-04 (C3-011; CRA 8.44 R4-04; adjudication B.2): the guard must never
            // translate a DETECTED anomaly into a silent fake EOS. Typed rejection with
            // runEntered still true: ownership stays with the in-flight run (same
            // semantics the silent return declared) and this rejected thread never
            // enters the finally (no cleanup face is touched — same M1 argument as W-02).
            throw new StreamException(ERR_STREAM_STATE_ERROR)
                    .param(ARG_DETAIL, "run() re-entered while a previous run is still active"
                            + " — refusing silent EOS (typed rejection, recovery path owns the retry)");
        }
        // Reset lifecycle state: a region restart reuses this instance (the rebuilt
        // operator chain shares the source function) after cancel() set running=false.
        // Without this reset the loop below exits immediately and the CDC source is
        // silently treated as EOS (missed changes, no error).
        this.running = true;
        this.draining = false;
        this.pendingError = null;
        initCompletionLatch();
        String connectorName;
        try {
            connectorName = resolveConnectorName();
        } catch (StreamException e) {
            // MJ-1 (adjudication B.1): every pre-try throw after a successful CAS resets
            // runEntered so the instance stays reusable — otherwise a rejected or
            // misconfigured run would leave the guard stuck true and a region-restart
            // retry would be falsely rejected by the W-04 guard.
            runEntered.set(false);
            throw e;
        }
        // W-02 (C3-006; CRA 8.44 R4-04; adjudication B.1 decision 2): claim the live
        // connector name BEFORE entering the try/finally — a duplicate is rejected typed
        // (AR-03 alignment: same ERR_STREAM_CONFIG_ERROR + configuration-guidance shape
        // as resolveConnectorName's unnamed branch, a NEW face: same-name non-unnamed),
        // never registers, and owns no finally that could unregister the healthy
        // instance's listener.
        Object claim = new Object();
        if (LIVE_CONNECTOR_CLAIMS.putIfAbsent(connectorName, claim) != null) {
            runEntered.set(false); // MJ-1 pre-try throw reset (see above)
            throw new StreamException(ERR_STREAM_CONFIG_ERROR)
                    .param(ARG_DETAIL, "duplicate live connector name '" + connectorName
                            + "': another pipeline is running with the same DebeziumConfig.name"
                            + " in this JVM — failure listeners would cross-route (use a unique"
                            + " name or per-instance sharding)");
        }

        try {
            // R5-CON-03: a terminal engine failure (run() threw / CompletionCallback
            // success=false) must fail THIS task instead of leaving it RUNNING with a
            // silently dead CDC stream. The engine failure surfaces through the wrapper's
            // connector-name-keyed failure listener; it lands in pendingError and the wait
            // loop below exits and rethrows (same path as collector errors, R5-CON-02).
            DebeziumEngineWrapper.registerFailureListener(connectorName, error -> {
                if (pendingError == null) {
                    pendingError = error;
                }
                CountDownLatch latch = this.completionLatch;
                if (latch != null) {
                    latch.countDown();
                }
            });

            source = createMessageSource(effectiveEngineConfig(), offsetStore);
            try {
                subscription = source.subscribe(event -> {
                    try {
                        ctx.collect(event);
                        // C8-001: the event is emitted once collect returns — record its
                        // position AFTER the dispatch so snapshotState snapshots at most
                        // this boundary (typed failure on a position-less event)
                        lastEmittedTracker.onEmitted(event);
                    } catch (Exception e) {
                        // R5-CON-02: capture-and-rethrow. The upstream dispatcher swallows
                        // consumer exceptions by design; recording the first one here and
                        // failing run() keeps the declared REPLAYABLE semantics — the task
                        // fails and restarts from the last CHECKPOINTED offset instead of
                        // silently advancing past a dropped event.
                        if (pendingError == null) {
                            pendingError = e;
                        }
                        CountDownLatch latch = this.completionLatch;
                        if (latch != null) {
                            latch.countDown();
                        }
                    }
                });
            } catch (Exception e) {
                source.stop();
                throw e;
            }

            while (running && !draining) {
                if (pendingError != null) {
                    break;
                }
                if (completionLatch.await(1, TimeUnit.SECONDS)) {
                    break;
                }
            }

            if (pendingError != null) {
                // Rethrow after the finally block has unsubscribed and stopped the
                // source, so cleanup never races the failure propagation.
                throwPendingError();
            }
        } finally {
            // W-02 (adjudication B.1 decision 3): FIRST release this run's own claim with
            // the two-arg CONDITIONAL remove (only when the mapping still holds THIS run's
            // token — never by bare name), THEN the existing engine-side unregister
            // (call shape untouched; carrier zero-diff red line maintained).
            LIVE_CONNECTOR_CLAIMS.remove(connectorName, claim);
            DebeziumEngineWrapper.unregisterFailureListener(connectorName);
            if (subscription != null) {
                try {
                    subscription.cancel();
                } catch (Exception e) {
                    // cleanup path: never masks the primary result, but stays observable
                    LOG.warn("Failed to cancel CDC subscription during cleanup", e);
                }
                subscription = null;
            }
            if (source != null) {
                try {
                    source.stop();
                    // C3-014 ②: stop contract =「已终止」— ERROR ghost declaration (cleanup
                    // must never mask the primary result of run())
                    verifyEmbeddedEngineTerminated("run-finally", false);
                } catch (Exception e) {
                    // cleanup path: never masks the primary result, but stays observable
                    LOG.warn("Failed to stop Debezium message source during cleanup", e);
                }
                source = null;
            }
            runEntered.set(false);
        }
    }

    /**
     * C3-014 ② (plan 2503 Phase 3): engine terminality verification after a stop face —
     * the stop contract is「引擎已终止」, not「stop 已发出」. Polls the embedded message
     * source's engine termination signal within {@link #ENGINE_TERMINATION_VERIFY_BUDGET_MILLIS}.
     *
     * <p>{@code throwOnGhost} selects the visible-failure shape per face: typed
     * {@link StreamException} where the face's signature carries failures to the caller
     * (reader close / truncateForDrain); explicit ERROR ghost-risk declaration where cleanup
     * must never mask a primary result (run finally / cancel). Both shapes are rule-24
     * visible — never silent.
     */
    void verifyEmbeddedEngineTerminated(String stopFace, boolean throwOnGhost) throws StreamException {
        DebeziumMessageSource msgSource = this.source;
        if (msgSource == null) {
            // nothing launched under this face — vacuously terminated
            return;
        }
        long deadline = System.currentTimeMillis() + ENGINE_TERMINATION_VERIFY_BUDGET_MILLIS;
        while (!msgSource.isEngineTerminated()) {
            if (System.currentTimeMillis() >= deadline) {
                String detail = "embedded Debezium engine did not terminate within "
                        + ENGINE_TERMINATION_VERIFY_BUDGET_MILLIS + "ms of " + stopFace
                        + " - ghost engine risk (live binlog connection; offset writes may "
                        + "continue until JVM exit)";
                if (throwOnGhost) {
                    throw new StreamException(ERR_STREAM_JOB_EXECUTE_FAILED)
                            .param(ARG_DETAIL, detail);
                }
                LOG.error("nop.stream.debezium.engine-ghost-risk:face={} - {}", stopFace, detail);
                return;
            }
            try {
                Thread.sleep(50L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private void throwPendingError() throws Exception {
        Throwable error = pendingError;
        if (error instanceof Exception) {
            throw (Exception) error;
        }
        throw new StreamException(ERR_STREAM_STATE_ERROR).param(ARG_DETAIL,
                "Debezium CDC engine failed: " + error);
    }

    @Override
    public void cancel() {
        running = false;
        if (completionLatch != null) {
            completionLatch.countDown();
        }
        ICancellable sub = this.subscription;
        if (sub != null) {
            sub.cancel();
        }
        DebeziumMessageSource msgSource = this.source;
        if (msgSource != null) {
            msgSource.stop();
            // C3-014 ②: terminality verification with ERROR ghost declaration — cancel()
            // must not throw into framework teardown, but the ghost risk stays visible
            verifyEmbeddedEngineTerminated("cancel", false);
        }
    }

    @Override
    public SourceConsistencyCapability getSourceConsistency() {
        return SourceConsistencyCapability.REPLAYABLE;
    }

    @Override
    public void truncateForDrain() throws Exception {
        draining = true;
        ICancellable sub = this.subscription;
        if (sub != null) {
            sub.cancel();
            subscription = null;
        }
        DebeziumMessageSource msgSource = this.source;
        if (msgSource != null) {
            msgSource.stop();
            // C3-014 ②: typed failure on ghost risk (the drain contract carries failures)
            verifyEmbeddedEngineTerminated("truncateForDrain", true);
            source = null;
        }
        if (completionLatch != null) {
            completionLatch.countDown();
        }
    }

    public boolean isDraining() {
        return draining;
    }

    // ---- CheckpointedSourceFunction ----

    @Override
    public OperatorSnapshotResult snapshotState(long checkpointId) throws Exception {
        OperatorSnapshotResult result = new OperatorSnapshotResult();
        result.setCheckpointId(checkpointId);

        NopStreamOffsetBackingStore store = this.offsetStore;
        if (store == null) {
            // No offset store bound (e.g. snapshot before run/initializeState). Persist an empty
            // offset map so restore sees a well-formed entry rather than a missing one.
            result.putOperatorState(CDC_OFFSETS_KEY, new java.util.TreeMap<>());
            return result;
        }

        if (lastEmittedTracker.hasPositions()) {
            // C8-001: snapshot the last-EMITTED boundary, not the store's (possibly
            // one record fresher) value
            result.putOperatorState(CDC_OFFSETS_KEY, lastEmittedTracker.synthesizeOffsetMap());
            return result;
        }
        Map<java.nio.ByteBuffer, java.nio.ByteBuffer> offsets = store.getOffsets();
        result.putOperatorState(CDC_OFFSETS_KEY, NopStreamOffsetBackingStore.toSerializable(offsets));
        return result;
    }

    @Override
    @SuppressWarnings("unchecked")
    public void initializeState(TaskStateSnapshot state) throws Exception {
        if (state == null) {
            // First run: no prior checkpoint. Clear any stale static-registry offset left by a
            // previous run in the same JVM (crashed run / redeploy / another pipeline reusing
            // the connector name), then create an empty store so the engine starts fresh.
            this.offsetStore = newFreshOffsetStore();
            // WI9 data-migration seeding (design §4.2): after the AR-03 stale clear, seed the
            // orchestrator-pinned position P0 so the engine resumes from P0 (snapshot.mode=never)
            // instead of starting fresh. Only the "no CDC offset truth" runs consume the seed.
            seedOffsetStoreIfPresent();
            return;
        }

        Object raw = state.getOperatorState(CDC_OFFSETS_KEY);
        if (raw == null) {
            // Prior checkpoint existed but carried no CDC offset entry. Start fresh rather than
            // silently dropping the offset: clear stale static-registry offsets and bind an
            // empty store.
            this.offsetStore = newFreshOffsetStore();
            // WI9 seeding applies here too: the core runtime's first-run path passes a NON-null
            // empty TaskStateSnapshot (StreamSourceOperator builds one when no prior checkpoint
            // exists), so the seed must be honored on every "no CDC offset truth" path.
            seedOffsetStoreIfPresent();
            return;
        }

        if (!(raw instanceof Map)) {
            throw new StreamException(ERR_STREAM_STATE_ERROR)
                    .param(ARG_STATE_NAME, CDC_OFFSETS_KEY)
                    .param(ARG_DETAIL, "CDC offset state is not a Map: " + raw.getClass().getName());
        }

        Map<String, String> serialized = (Map<String, String>) raw;
        // C8-001: seed the last-emitted table from the restored maps (numeric-min per
        // server for last-emitted-marker maps; legacy engine-format maps are ignored)
        lastEmittedTracker.seedFromOffsetMap(serialized);
        Map<java.nio.ByteBuffer, java.nio.ByteBuffer> restored =
                NopStreamOffsetBackingStore.fromSerializable(serialized);

        this.offsetStore = NopStreamOffsetBackingStore.forConnector(resolveConnectorName());
        this.offsetStore.setOffsets(restored);
    }

    /**
     * AR-03: first-run paths must never inherit the static offset registry entry left by a
     * previous run in the same JVM. Clearing the entry before binding forces the engine to start
     * from the beginning (fresh snapshot) instead of silently resuming from a stale offset.
     */
    private NopStreamOffsetBackingStore newFreshOffsetStore() {
        String name = resolveConnectorName();
        NopStreamOffsetBackingStore.clearConnector(name);
        return NopStreamOffsetBackingStore.forConnector(name);
    }

    /**
     * WI9 data-migration seeding (design §4.2 contract): apply the injected P0 seed to the
     * freshly-cleared first-run store. {@code NopStreamOffsetBackingStore.setOffsets} has REPLACE
     * semantics, so the seed deterministically supersedes any stale same-JVM registry leftovers.
     * Restore paths with a real checkpoint offset never reach this (seed ignored there — the
     * checkpoint is the single source of truth).
     */
    private void seedOffsetStoreIfPresent() {
        if (initialOffsets == null || initialOffsets.isEmpty())
            return;
        this.offsetStore.setOffsets(NopStreamOffsetBackingStore.fromSerializable(initialOffsets));
        LOG.info("cdc.offset-seeded-on-first-run:connector={},entries={}", resolveConnectorName(),
                initialOffsets.size());
    }

    private String resolveConnectorName() {
        DebeziumConfig cfg = this.config;
        if (cfg != null && cfg.getName() != null && !cfg.getName().isEmpty()) {
            return instanceName(cfg.getName());
        }
        // AR-03: unnamed connectors silently share the "_default_" offset bucket and overwrite
        // each other's offsets in the same JVM. Fail fast with configuration guidance.
        throw new StreamException(ERR_STREAM_CONFIG_ERROR)
                .param(ARG_DETAIL,
                        "Debezium connector name is required: set DebeziumConfig.name so the offset "
                                + "registry bucket is unique per connector (unnamed connectors share "
                                + "the '_default_' bucket and silently overwrite each other's offsets)");
    }

    // ------------------------------------------------------------------
    // B-layer subtask sharding (cdc-design.md §3.3): deterministic table routing
    // ------------------------------------------------------------------

    /**
     * Deployment-time parallelism validation on the TEMPLATE instance, invoked by the
     * execution-plan builders before any subtask copy exists. Records the parallelism so
     * {@link #forSubtaskIndex(int)} copies route deterministically, and simulates the hash
     * routing so an instance that would receive zero tables fails at deployment instead of
     * starting a silent idle engine.
     */
    @Override
    public void validateParallelism(int parallelism) {
        if (parallelism <= 1) {
            this.totalParallelism = 1;
            this.subtaskIndex = 0;
            return;
        }
        List<String> tables = includeListEntries(config.getTableIncludeList());
        if (tables.isEmpty()) {
            throw new StreamException(ERR_STREAM_CONFIG_ERROR)
                    .param(ARG_DETAIL, "DebeziumConfig.tableIncludeList is required when the CDC source"
                            + " parallelism > 1: table sharding is the B-layer routing domain"
                            + " (single-table parallel snapshot: use snapshotMaxThreads, layer A)");
        }
        if (tables.size() < parallelism) {
            throw new StreamException(ERR_STREAM_CONFIG_ERROR)
                    .param(ARG_DETAIL, "CDC source parallelism " + parallelism
                            + " exceeds tableIncludeList size " + tables.size()
                            + ": route at most one parallelism per table; for intra-table parallel"
                            + " snapshot use snapshotMaxThreads (layer A)");
        }
        for (int shard = 0; shard < parallelism; shard++) {
            if (route(tables, parallelism, shard).isEmpty()) {
                throw new StreamException(ERR_STREAM_CONFIG_ERROR)
                        .param(ARG_DETAIL, "table routing would leave subtask " + shard
                                + " with zero tables (hash collision at parallelism " + parallelism
                                + "): adjust the table list or reduce the parallelism");
            }
        }
        this.totalParallelism = parallelism;
    }

    /**
     * Per-subtask copy via a serialization round-trip of this (serializable) function, then
     * bound to the shard for {@code subtaskIndex}. The original template instance is never
     * mutated; each copy owns its own config object.
     */
    @Override
    public SubtaskShardedSourceFunction<ChangeEvent> forSubtaskIndex(int subtaskIndex) {
        DebeziumCdcSourceFunction copy = serializationRoundTripCopy(this);
        copy.credentialProvider = null;
        copy.subtaskIndex = subtaskIndex;
        copy.totalParallelism = Math.max(1, this.totalParallelism);
        return copy;
    }

    /**
     * The shard of a table entry: floor-mod of the entry's {@code String.hashCode()}
     * (stable across JVMs by JLS) over the total parallelism — deterministic and
     * negative-safe.
     */
    static int shardOf(String tableEntry, int totalParallelism) {
        return DebeziumSourceSupport.shardOf(tableEntry, totalParallelism);
    }

    private List<String> includeListEntries(String includeList) {
        return DebeziumSourceSupport.includeListEntries(includeList);
    }

    static List<String> route(List<String> tables, int totalParallelism, int subtaskIndex) {
        return DebeziumSourceSupport.route(tables, totalParallelism, subtaskIndex);
    }

    /**
     * The include list THIS instance passes to its Debezium engine: the full list when
     * single-instance, otherwise the hash-routed subset for {@link #subtaskIndex}.
     */
    private String routedIncludeList() {
        if (totalParallelism <= 1) {
            return config.getTableIncludeList();
        }
        List<String> routed = route(includeListEntries(config.getTableIncludeList()),
                totalParallelism, subtaskIndex);
        return String.join(",", routed);
    }

    /**
     * The engine-visible connector identity: the base name when single-instance, otherwise
     * {@code name-<subtaskIndex>} so the offset registry, the failure-listener registry and
     * the Debezium {@code name} property are unique per instance (AR-03 lifecycle applies
     * per instance name).
     */
    private String instanceName(String baseName) {
        return DebeziumSourceSupport.instanceName(baseName, subtaskIndex, totalParallelism);
    }

    int getSubtaskIndexForTest() {
        return subtaskIndex;
    }

    int getTotalParallelismForTest() {
        return totalParallelism;
    }

    String instanceConnectorNameForTest() {
        return resolveConnectorName();
    }

    String routedIncludeListForTest() {
        return routedIncludeList();
    }

    DebeziumConfig effectiveEngineConfigForTest() {
        return effectiveEngineConfig();
    }

    /**
     * Item 20 (P-REQ-13, D3-⑤): pre-submit probe at construction/parameter level —
     * validates that the connector is fully parameterized (connector name present,
     * {@link #resolveConnectorName()} typed fail-fast) and that any credential
     * references on the connection fields are resolvable (D4, fail-closed). It does
     * NOT start the Debezium engine and does NOT open a database connection: the
     * Debezium connection semantics belong to the engine startup phase and cannot be
     * reached without invasive side effects (design adjudication; {@code run()}+
     * {@code cancel()} was rejected because it spins up a real engine).
     */
    @Override
    public void checkConnection() {
        if (config == null) {
            throw new StreamException(ERR_STREAM_NULL_ARG).param(ARG_ARG_NAME, "config");
        }
        resolveConnectorName();
        DebeziumSourceSupport.verifyCredentialReferences(config, credentialProvider);
    }

    // ------------------------------------------------------------------
    // Credential reference handling (D4: reference persists, transient decrypt)
    // ------------------------------------------------------------------

    private boolean hasCredentialReferences() {
        return DebeziumSourceSupport.hasCredentialReferences(config);
    }

    /**
     * Credential reachability check for dry-run (D4): a successful decryption IS the
     * reachability verdict — deliberately NOT {@code testCredential()} (the platform
     * stub always returns {@code success=false}; depending on it would produce a
     * systematic false negative). Plaintext is never logged or reported.
     */
    private String resolveIfReference(String value, String field) {
        return DebeziumSourceSupport.resolveIfReference(value, field, credentialProvider);
    }

    /**
     * The config handed to the engine: the ORIGINAL config when it carries no
     * credential references; otherwise a TRANSIENT DECRYPTED COPY (built via
     * serialization round-trip so every field survives) whose credential-reference
     * fields are resolved plaintext. The plaintext lives only inside this method's local
     * path and the engine instance it constructs — the original config object and
     * every serialization path keep the reference string (D4: reference persists,
     * decrypt is engine-side transient).
     */
    private DebeziumConfig effectiveEngineConfig() {
        DebeziumConfig cfg = this.config;
        DebeziumConfig result;
        if (!hasCredentialReferences()) {
            result = cfg;
        } else {
            result = DebeziumSourceSupport.decryptedCopyIfReferenced(cfg, credentialProvider);
        }
        if (totalParallelism > 1) {
            // B-layer routing: the engine of THIS instance only sees its own identity and
            // table shard. The original config object is never mutated (it is shared by the
            // template instance and every serialization path).
            if (result == cfg) {
                result = serializationRoundTripCopy(cfg);
            }
            String instance = instanceName(resolveBaseName());
            result.setName(instance);
            result.setTableIncludeList(routedIncludeList());
            // serverName 同步实例化：它决定 Debezium 指标 MBean 的 ObjectName 与 topic 前缀，
            // 同 JVM 双实例共享 serverName 会让后注册者卡死在 JmxUtils.registerMXBean 重试循环
            result.setServerName(instance);
            qualifySchemaHistoryPerInstance(result, instance);
        }
        return result;
    }

    /**
     * Schema history MUST be instance-qualified in B-layer parallel mode: two instances
     * sharing one history store adopt each other's DDL records during recovery (the
     * second connector sees "storage was found, use pre-existing storage" and stalls
     * against the first instance's state). File history gets an instance-prefixed file
     * name under the same directory; JDBC history gets an instance-suffixed table name.
     */
    private static void qualifySchemaHistoryPerInstance(DebeziumConfig config, String instance) {
        DebeziumSourceSupport.qualifySchemaHistoryPerInstance(config, instance);
    }

    private String resolveBaseName() {
        DebeziumConfig cfg = this.config;
        if (cfg != null && cfg.getName() != null && !cfg.getName().isEmpty()) {
            return cfg.getName();
        }
        throw new StreamException(ERR_STREAM_CONFIG_ERROR)
                .param(ARG_DETAIL, "Debezium connector name is required");
    }

    private static <X> X serializationRoundTripCopy(X obj) {
        return DebeziumSourceSupport.serializationRoundTripCopy(obj);
    }
}
