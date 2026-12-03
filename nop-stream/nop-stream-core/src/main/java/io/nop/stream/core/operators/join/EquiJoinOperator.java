/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.operators.join;

import io.nop.stream.core.common.buffer.PerKeyOrderedBuffer;
import io.nop.stream.core.common.state.MapState;
import io.nop.stream.core.common.state.MapStateDescriptor;
import io.nop.stream.core.checkpoint.OperatorSnapshotResult;
import io.nop.api.core.exceptions.NopException;
import io.nop.stream.core.exceptions.NopStreamErrors;
import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.core.model.JoinMatch;
import io.nop.stream.core.model.JoinSideRecord;
import io.nop.stream.core.model.JoinType;
import io.nop.stream.core.operators.AbstractStreamOperator;
import io.nop.stream.core.operators.OneInputStreamOperator;
import io.nop.stream.core.streamrecord.StreamRecord;
import io.nop.stream.core.metrics.StreamMetricsRegistries;

import io.micrometer.core.instrument.Counter;
import io.nop.stream.core.streamrecord.watermark.Watermark;
import io.nop.stream.core.streamrecord.watermark.WatermarkStatus;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * WI13: the dual-stream equi-join operator (join-operator.md §3/§4). Consumes the
 * union of both side-tagged inputs (each element is a {@link JoinSideRecord}
 * carrying its pre-computed equi-key, produced by the DSL builder's per-side tag
 * map after {@code union → keyBy(equiKey)}), and joins them per key. Event-time
 * semantics (D6=(a)); D1=(a) final-value output — pairs and outer completions emit
 * exactly once, no retract markers.
 *
 * <p>Two forms:
 *
 * <ul>
 *   <li><b>hash join</b> ({@code windowDuration == null}): a matching pair emits
 *       eagerly when its later element arrives; at each watermark advance, records
 *       with ts ≤ watermark that never matched are completed with a null other side
 *       (LEFT/RIGHT/FULL only — INNER emits nothing unmatched), then all elements
 *       up to the watermark are trimmed. Matching lifetime ends at the watermark
 *       frontier: a later element does not match an already-trimmed record
 *       (bounded state per join-operator.md §7 — no unbounded hash buffer).</li>
 *   <li><b>window join</b> ({@code windowDuration != null}, tumbling event-time):
 *       pairs match only within the same window; the window fires at
 *       {@code windowEnd + timeout} (timeout = the D9-released lateness grace),
 *       unmatched records on the completion side (LEFT only — the builder rejects
 *       RIGHT/FULL window joins) are completed, and the window's entries are
 *       dropped (bounded state). Records arriving after their window fired are
 *       dropped on sight.</li>
 * </ul>
 *
 * <p>State design (roadmap §十 binding — "join 缓冲同规则", no self-managed map as
 * the durable authority): a {@link PerKeyOrderedBuffer} (WI12's reusable ordered
 * buffer, relocated to core so both the window and join operators share it) is the
 * in-memory working view; every buffered element is ALSO persisted into keyed
 * MapState (one entry per element, entry key {@code bufferKey\0ts\0seq}). Buffer
 * key = {@code equiKey\0L|R} plus {@code \0windowStart} in the window form; the
 * equi-key must not contain the {@code \u0000} separator character. The
 * {@code matched} flag lives in the buffered {@link JoinSideRecord} (working view)
 * and its durable copy is rewritten when a pair emits, so a restored buffer never
 * double-completes. The keyed backend is self-provisioned in {@link #open()} per
 * the ProcessOperator precedent; restore flows through the keyed lineage while the
 * operator-state entry carries the working view across the boundary (WI12 pattern —
 * note the engine's keyed MapState reads are scoped to the CURRENT key, so the
 * whole-key-set view transport is what restores computation state).
 */
public class EquiJoinOperator<L, R> extends AbstractStreamOperator<JoinMatch<L, R>>
        implements OneInputStreamOperator<JoinSideRecord<Object>, JoinMatch<L, R>> {

    private static final long serialVersionUID = 1L;

    /**
     * Reserved buffer-key form for a NULL equi-key (P1-2.8-001, plan 2389). SQL join
     * semantics: NULL never equals NULL (nor anything else), so null-keyed records must
     * never match — not even each other. {@code String.valueOf(null)} is the string
     * {@code "null"}, which would collide with a legitimate string equi-key {@code "null"}
     * and produce phantom matches. The sentinel deliberately avoids {@code SEP}
     * ({@code \u0000}) so the side/window parsing remains well-formed.
     */
    static final String NULL_EQUI_KEY_BUFFER_PREFIX = "\u0001null\u0001";

    // R6 plan 2324: the literal lives in TimerStateKeys so the rescale guard and
    // the operator cannot drift apart.
    private static final String BUFFER_STATE = io.nop.stream.core.operators.TimerStateKeys.EQUI_JOIN_BUFFER;
    private static final char SEP = '\u0000';
    private static final String LEFT_TAG = "L";
    private static final String RIGHT_TAG = "R";

    private final JoinType joinType;
    private final Long windowDuration;
    private final long timeout;

    /**
     * WI27: per-side grace beyond the window end. Non-negative; the symmetric
     * {@code timeout} form maps both sides to the same value. The pairing set is
     * invariant under asymmetry (a record is accepted iff it arrives before its own
     * side's fire point, so pairing ≡ symmetric min(leftTimeout, rightTimeout)) —
     * the asymmetry decouples the LEFT completion instant and the long-side state
     * retention only.
     */
    private final long leftTimeout;
    private final long rightTimeout;

    /** working view: bufferKey → ordered entries (restored through the operator-state transport). */
    private transient PerKeyOrderedBuffer<String, JoinSideRecord<Object>> buffer;
    /** R5 KR-7: captured in restoreState (before open), applied deferredly in open(). */
    private transient PerKeyOrderedBuffer<String, JoinSideRecord<Object>> restoredBuffer;

    /** test-visible (cross-package test): restoreState ran before open() and the captured buffer is not yet applied. */
    public boolean hasPendingRestoredBuffer() {
        return restoredBuffer != null;
    }
    /** durable copy: one keyed-state entry per buffered element. */
    private transient MapState<String, JoinSideRecord<Object>> bufferState;

    private static final String JOIN_OUTPUTS_METRIC_NAME = "numJoinOutputsEmitted";

    /**
     * WI22 (observability operator layer): per-instance counter for emitted join
     * outputs (match pairs + outer completions). Registered in {@link #open()}
     * against the process metrics registry (StreamMetricsRegistries) under a
     * STABLE scope key (W-15, CRA 8.41 R4-01 ruling E.3): the deployment
     * {@code TaskLocation} (jobId|vertexId|subtaskIndex) wired from the provider
     * setup context, else the runtime subtask identity —
     * never {@code identityHashCode} (the pre-fix tag minted a fresh meter on
     * every redeploy and the counter fleet grew with every restart).
     */
    private transient Counter joinOutputsCounter;

    /** W-15: deployment scope for the stable metric key (null = identity fallback). */
    private transient io.nop.stream.core.checkpoint.TaskLocation metricLocation;

    /** W-15: index-only fallback identity (no-location usage; default 0). */
    private transient int metricSubtaskIdentity;

    private long currentWatermark;

    public EquiJoinOperator(JoinType joinType, Long windowDuration, long timeout) {
        this(joinType, windowDuration, timeout, timeout);
    }

    /**
     * WI27: per-side asymmetric grace. {@code leftTimeout}/{@code rightTimeout} are
     * each side's fire point offset past the window end; the twin-side unconditional
     * purge of the symmetric form is gone — each side's window is fired and dropped
     * at its own fire point by {@link #fireReachedWindows()}.
     */
    public EquiJoinOperator(JoinType joinType, Long windowDuration, long leftTimeout,
                            long rightTimeout) {
        this.joinType = joinType;
        this.windowDuration = windowDuration;
        this.timeout = leftTimeout;
        this.leftTimeout = leftTimeout;
        this.rightTimeout = rightTimeout;
    }

    /**
     * Fresh instance per subtask (constructor-based provider — the keyed backend is
     * provisioned per task in {@code open()}, so parallel subtasks never share state,
     * WI12 audit B-2 pattern). W-15: the deployment {@code TaskLocation} flows in from
     * the setup context as the stable metric scope key.
     */
    @Override
    public io.nop.stream.core.assembly.OperatorProvider provider() {
        return ctx -> {
            EquiJoinOperator<L, R> copy =
                    new EquiJoinOperator<>(joinType, windowDuration, leftTimeout, rightTimeout);
            copy.metricLocation = ctx.getLocation();
            return copy;
        };
    }

    /**
     * W-15 stable scope key: {@code jobId|vertexId|subtaskIndex} under a wired
     * {@link #metricLocation}, else the injected subtask identity fallback
     * (stable across redeploys; the no-location path is the isolated-test shape —
     * registered deviation from ruling E.3's {@code vertexId|subtaskIndex} since
     * the operator has no vertexId source without a deployment location).
     */
    private String metricScopeKey() {
        if (metricLocation != null) {
            return metricLocation.getJobId() + "|" + metricLocation.getVertexId()
                    + "|" + metricLocation.getTaskIndex();
        }
        return String.valueOf(metricSubtaskIdentity);
    }

    private int metricSubtaskTag() {
        if (metricLocation != null) {
            return metricLocation.getTaskIndex();
        }
        return metricSubtaskIdentity;
    }

    @Override
    public void open() throws Exception {
        super.open();
        // ProcessOperator precedent: self-provision the keyed backend so the
        // buffer's durable copy lives in keyed state lineage
        if (keyedStateBackend == null && stateBackend != null) {
            keyedStateBackend = stateBackend.createKeyedStateBackend(Object.class);
            applyPendingRestoreState();
        }
        buffer = new PerKeyOrderedBuffer<>();
        // R5 KR-7/CC-11: apply the buffer captured by restoreState (deferred —
        // restoreState runs before open() creates the working buffer).
        if (restoredBuffer != null) {
            buffer.putAll(restoredBuffer);
            restoredBuffer = null;
        }
        if (keyedStateBackend != null) {
            bufferState = rawKeyedBackend().getMapState(
                    new MapStateDescriptor(BUFFER_STATE, String.class, JoinSideRecord.class));
        }
        // W-15 (CRA 8.41 R4-01, ruling E.3): stable scope key — the pre-fix
        // identityHashCode tag minted a fresh meter on every redeploy (counter
        // fleet growth); close() now removes the meter (matched removal below).
        joinOutputsCounter = StreamMetricsRegistries.registry()
                .counter(JOIN_OUTPUTS_METRIC_NAME,
                        "operator", metricScopeKey(),
                        "subtask", String.valueOf(metricSubtaskTag()));
    }

    @Override
    public OperatorSnapshotResult snapshotState(io.nop.stream.core.checkpoint.StateSnapshotContext context) throws Exception {
        // super carries the keyed-state lineage (§十 durable channel); the
        // operator-state entry is the working-view restore transport (WI12 pattern).
        // R6 ST-02 (plan 2323): the entry carries a point-in-time frozen copy —
        // the async persist thread serializes it after processBarrier returns, so
        // handing out the live buffer let post-barrier emitMatches mutations
        // (in-place matched flags / new buffered rows) tear the durable snapshot
        // and resurface as duplicated buffer entries after restore.
        OperatorSnapshotResult result = super.snapshotState(context);
        result.putOperatorState(BUFFER_STATE, buffer == null ? null : buffer.freeze());
        return result;
    }

    @Override
    @SuppressWarnings("unchecked")
    public void restoreState(OperatorSnapshotResult snapshotResult) throws Exception {
        super.restoreState(snapshotResult);
        // restoreState may rebuild the backend's state objects (MemoryStateSerDe
        // clears and re-creates them per state name) — re-acquire the handle so
        // this operator's field binds to the restored state object, not an
        // orphaned pre-restore instance (writes through an orphan would bypass
        // the snapshot lineage entirely)
        if (keyedStateBackend != null) {
            bufferState = rawKeyedBackend().getMapState(
                    new MapStateDescriptor(BUFFER_STATE, String.class, JoinSideRecord.class));
        }
        if (snapshotResult != null) {
            // R5 KR-7/CC-11: engine order is restore-before-open (buffer null —
            // capture for deferred application in open()); direct-call order
            // (open then restore, e.g. operator-level tests) applies immediately.
            Object restored = snapshotResult.getOperatorState(BUFFER_STATE);
            if (restored instanceof PerKeyOrderedBuffer) {
                PerKeyOrderedBuffer<String, JoinSideRecord<Object>> typed =
                        (PerKeyOrderedBuffer<String, JoinSideRecord<Object>>) restored;
                if (buffer != null) {
                    buffer.putAll(typed);
                } else {
                    this.restoredBuffer = typed;
                }
            }
        }
    }


    @Override
    public void processElement(StreamRecord<JoinSideRecord<Object>> element) throws Exception {
        JoinSideRecord<Object> rec = element.getValue();
        long ts = element.hasTimestamp() ? element.getTimestamp() : 0L;
        setCurrentKey(rec.getEquiKey());
        if (windowDuration != null && isLateForWindow(ts, rec.isLeft())) {
            // the window already fired and dropped: late records are dropped on
            // sight (fire-and-update semantics — no completion, no state growth)
            return;
        }
        emitMatches(rec, ts);
        String bufferKey = bufferKey(rec, ts);
        long[] tsKey = buffer.add(bufferKey, ts, rec);
        persistCurrent(bufferKey, tsKey, rec);
    }

    @Override
    public void processWatermark(Watermark mark) throws Exception {
        currentWatermark = mark.getTimestamp();
        if (windowDuration == null) {
            completeAndTrimHash();
        } else {
            fireReachedWindows();
        }
        output.emitWatermark(mark);
    }

    @Override
    public void processWatermarkStatus(WatermarkStatus status) {
        output.emitWatermarkStatus(status);
    }

    // ----------------------------------------------------------------
    // hash form
    // ----------------------------------------------------------------

    private void completeAndTrimHash() throws Exception {
        for (String key : snapshotKeys()) {
            // keyed MapState ops are scoped to (namespace, CURRENT key) — re-scope
            // to this buffer key's equiKey before its durable ops, or every
            // non-current key's entries would leak (audit MAJ-1)
            scopeToEquiKey(key);
            if (isCompletionSide(sideOf(key))) {
                completeUnmatched(key);
            }
            trimToWatermark(key, currentWatermark);
        }
    }

    /**
     * Re-scopes the keyed backend to the equiKey that owns this buffer key. The
     * key OBJECT comes from the buffered records — the exact value the write path
     * passed to {@code setCurrentKey} (the buffer key's string form is not
     * route-stable for composite keys).
     */
    private void scopeToEquiKey(String key) {
        List<JoinSideRecord<Object>> view = buffer.sortedView(key);
        if (!view.isEmpty()) {
            setCurrentKey(view.get(0).getEquiKey());
        }
    }

    // ----------------------------------------------------------------
    // window form
    // ----------------------------------------------------------------

    private boolean isLateForWindow(long ts, boolean left) {
        return currentWatermark >= windowStart(ts) + windowDuration + timeoutOf(left);
    }

    /** WI27: this side's grace past the window end. */
    private long timeoutOf(boolean left) {
        return left ? leftTimeout : rightTimeout;
    }

    private long windowStart(long ts) {
        return Math.floorDiv(ts, windowDuration) * windowDuration;
    }

    private void fireReachedWindows() throws Exception {
        for (String key : snapshotKeys()) {
            long winStart = windowStartOf(key);
            boolean left = LEFT_TAG.equals(sideOf(key));
            // WI27: each side's window fires at its own fire point (winStart +
            // windowDuration + side timeout) — the symmetric form's twin-side
            // unconditional purge is gone, so the longer side retains its buffered
            // records until its own fire point.
            if (currentWatermark >= winStart + windowDuration + timeoutOf(left)) {
                scopeToEquiKey(key);
                fireWindow(key, winStart);
            }
        }
    }

    /**
     * Fires one side's window: completes unmatched records when the completion side
     * fires, then drops that side's entries. The twin side keeps its entries for its
     * own fire point.
     */
    private void fireWindow(String key, long winStart) throws Exception {
        if (isCompletionSide(sideOf(key))) {
            completeUnmatched(key);
        }
        dropAll(key);
    }

    // ----------------------------------------------------------------
    // matching
    // ----------------------------------------------------------------

    private void emitMatches(JoinSideRecord<Object> rec, long ts) throws Exception {
        // P1-2.8-001 (plan 2389): SQL join semantics — a NULL equi-key matches nothing
        // (not even another NULL). The record still buffers and completes as unmatched
        // on OUTER forms; String.valueOf(null) would otherwise collide with the literal
        // "null" key and emit phantom pairs.
        if (rec.getEquiKey() == null) {
            return;
        }
        String otherKey = bufferKeyOf(rec.getEquiKey(), !rec.isLeft(), ts);
        // sortedEntries: one snapshot pass gives key + value (entrySet iteration
        // order == comparator order) instead of sortedTimestamps + O(log n) valueAt
        // per entry. The value reference is the same object valueAt returned, so
        // the matched-flag mutation + persist below behave identically.
        for (Map.Entry<long[], JoinSideRecord<Object>> entry : buffer.sortedEntries(otherKey)) {
            long[] tsKey = entry.getKey();
            JoinSideRecord<Object> other = entry.getValue();
            if (windowDuration != null && windowStart(ts) != windowStart(tsKey[0])) {
                continue;
            }
            output.collect(new StreamRecord<>(matchOf(rec, other), ts));
            incOutputs();
            rec.setMatched(true);
            other.setMatched(true);
            // both durable copies flip in lockstep so a restored buffer never
            // re-completes a matched record (the arriving record's own durable
            // copy is written after this loop, already flipped)
            persistCurrent(otherKey, tsKey, other);
        }
    }

    private void completeUnmatched(String key) throws Exception {
        for (Map.Entry<long[], JoinSideRecord<Object>> entry : buffer.sortedEntries(key)) {
            // P1-2.8-003 (plan 2389): completion frontier is the watermark. Without this
            // filter, hash-form completion (run before trim) would complete out-of-order
            // records with ts > watermark prematurely AND leave them buffered — the later
            // arriving partner then pairs with them again = double emission. Records
            // beyond the frontier stay buffered and complete exactly once when the
            // watermark passes them.
            long[] tsKey = entry.getKey();
            if (tsKey[0] > currentWatermark) {
                continue;
            }
            JoinSideRecord<Object> rec = entry.getValue();
            if (!rec.isMatched()) {
                output.collect(new StreamRecord<>(completionOf(sideOf(key), rec), tsKey[0]));
                incOutputs();
            }
        }
    }

    @SuppressWarnings("unchecked")
    private JoinMatch<L, R> matchOf(JoinSideRecord<Object> a, JoinSideRecord<Object> b) {
        JoinSideRecord<Object> left = a.isLeft() ? a : b;
        JoinSideRecord<Object> right = a.isLeft() ? b : a;
        return new JoinMatch<>((L) left.getPayload(), (R) right.getPayload());
    }

    @SuppressWarnings("unchecked")
    private JoinMatch<L, R> completionOf(String side, JoinSideRecord<Object> rec) {
        return LEFT_TAG.equals(side)
                ? new JoinMatch<>((L) rec.getPayload(), null)
                : new JoinMatch<>(null, (R) rec.getPayload());
    }

    private boolean isCompletionSide(String side) {
        if (JoinType.LEFT == joinType) {
            return LEFT_TAG.equals(side);
        }
        if (JoinType.RIGHT == joinType) {
            return RIGHT_TAG.equals(side);
        }
        if (JoinType.FULL == joinType) {
            return true;
        }
        return false; // INNER never completes
    }

    // ----------------------------------------------------------------
    // state plumbing
    // ----------------------------------------------------------------

    private void trimToWatermark(String key, long watermark) throws Exception {
        removeDurable(key, buffer.trimToWatermarkWithKeys(key, watermark));
    }

    private void dropAll(String key) throws Exception {
        removeDurable(key, buffer.trimToWatermarkWithKeys(key, Long.MAX_VALUE));
    }

    private void removeDurable(String key, List<long[]> trimmed) throws Exception {
        if (bufferState == null) {
            return;
        }
        for (long[] tsKey : trimmed) {
            try {
                bufferState.remove(durableKey(key, tsKey[0], tsKey[1]));
            } catch (Exception e) {
                throw stateError("failed to remove equi-join buffer entry from keyed state", e);
            }
        }
    }

    private void persistCurrent(String bufferKey, long[] tsKey, JoinSideRecord<Object> rec) throws Exception {
        if (bufferState == null) {
            return;
        }
        try {
            bufferState.put(durableKey(bufferKey, tsKey[0], tsKey[1]), rec);
        } catch (Exception e) {
            throw stateError("failed to persist equi-join buffer entry into keyed state", e);
        }
    }

    private static String durableKey(String bufferKey, long ts, long seq) {
        return bufferKey + SEP + ts + SEP + seq;
    }

    private String bufferKey(JoinSideRecord<?> rec, long ts) {
        return bufferKeyOf(rec.getEquiKey(), rec.isLeft(), ts);
    }

    private String bufferKeyOf(Object equiKey, boolean left, long ts) {
        // null equi-key uses the reserved sentinel form (see NULL_EQUI_KEY_BUFFER_PREFIX)
        String key = (equiKey == null ? NULL_EQUI_KEY_BUFFER_PREFIX : String.valueOf(equiKey))
                + SEP + (left ? LEFT_TAG : RIGHT_TAG);
        if (windowDuration != null) {
            key = key + SEP + windowStart(ts);
        }
        return key;
    }

    private String twinWindowKey(String key, long winStart) {
        // key = equiKey + SEP + side (+ SEP + winStart in the window form)
        String side = sideOf(key);
        String equiKey = equiKeyOf(key);
        String twinSide = LEFT_TAG.equals(side) ? RIGHT_TAG : LEFT_TAG;
        return windowDuration == null
                ? equiKey + SEP + twinSide
                : equiKey + SEP + twinSide + SEP + winStart;
    }

    private String equiKeyOf(String bufferKey) {
        String withoutWin = windowDuration == null ? bufferKey : bufferKey.substring(0, bufferKey.lastIndexOf(SEP));
        int idx = withoutWin.lastIndexOf(SEP);
        return withoutWin.substring(0, idx);
    }

    private String sideOf(String bufferKey) {
        String withoutWin = windowDuration == null ? bufferKey : bufferKey.substring(0, bufferKey.lastIndexOf(SEP));
        return withoutWin.substring(withoutWin.lastIndexOf(SEP) + 1);
    }

    private long windowStartOf(String bufferKey) {
        return Long.parseLong(bufferKey.substring(bufferKey.lastIndexOf(SEP) + 1));
    }

    /** buffer keys at call time (watermark processing must not iterate a mutating view). */
    private List<String> snapshotKeys() {
        List<String> keys = new ArrayList<>();
        for (String key : buffer.keys()) {
            keys.add(key);
        }
        return keys;
    }

    private NopException stateError(String detail, Exception e) {
        NopException ex = new StreamException(NopStreamErrors.ERR_STREAM_STATE_ERROR, e);
        ex.param("detail", detail);
        return ex;
    }

    // ----------------------------------------------------------------
    // test/diagnostic surface
    // ----------------------------------------------------------------

    private void incOutputs() {
        if (joinOutputsCounter != null) {
            joinOutputsCounter.increment();
        }
    }

    /** test/diagnostic: the keyed state size visible to this operator. */
    public int keyedBufferEntries() {
        if (bufferState == null) {
            return 0;
        }
        int n = 0;
        for (Map.Entry<String, JoinSideRecord<Object>> ignored : bufferState.entries()) {
            n++;
        }
        return n;
    }

    /**
     * test/diagnostic: whether any durable entry in the CURRENT key's scope carries
     * {@code matched=true} (call {@code setCurrentKey(equiKey)} first — the engine's
     * keyed MapState reads are scoped to the current key).
     */
    public boolean keyedAnyMatched() {
        if (bufferState == null) {
            return false;
        }
        for (Map.Entry<String, JoinSideRecord<Object>> e : bufferState.entries()) {
            if (e.getValue().isMatched()) {
                return true;
            }
        }
        return false;
    }

    /** test/diagnostic: total buffered (working view) entries across all keys. */
    public int bufferedCount() {
        int n = 0;
        for (String key : buffer.keys()) {
            n += buffer.size(key);
        }
        return n;
    }

    /** the keyed state name carrying the durable buffer copy. */
    public static String bufferStateName() {
        return BUFFER_STATE;
    }

    /**
     * W-15 (CRA 8.41 R4-01, ruling E.3): removes this instance's registered
     * counter from the metrics registry on close — matched removal, idempotent.
     */
    @Override
    public void close() throws Exception {
        if (joinOutputsCounter != null) {
            StreamMetricsRegistries.registry().remove(joinOutputsCounter.getId());
            joinOutputsCounter = null;
        }
        super.close();
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private io.nop.stream.core.common.state.backend.IKeyedStateBackend<String> rawKeyedBackend() {
        return (io.nop.stream.core.common.state.backend.IKeyedStateBackend) keyedStateBackend;
    }
}
