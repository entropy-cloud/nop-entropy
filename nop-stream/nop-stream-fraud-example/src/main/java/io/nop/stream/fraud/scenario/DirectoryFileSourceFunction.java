/*
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.fraud.scenario;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import io.nop.stream.core.checkpoint.OperatorSnapshotResult;
import io.nop.stream.core.checkpoint.TaskStateSnapshot;
import io.nop.stream.core.common.functions.source.CheckpointedSourceFunction;
import io.nop.stream.core.common.functions.source.SourceFunction;
import io.nop.stream.core.exceptions.StreamException;

import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_STATE_NAME;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_STATE_ERROR;

/**
 * S2 bounded file source adapter (composite-scenario-design.md §3.2.2): a
 * {@link SourceFunction} that streams the lines of every file in a directory in
 * stable (sorted) order, checkpointing a per-file byte cursor so a recovered run
 * resumes from the checkpointed position — the same per-split cursor semantics as
 * the FLIP-27 {@code FileSource}/{@code FileSourceReader} pair, exposed in the
 * SourceFunction shape the flow DSL source declaration consumes.
 *
 * <p>Checkpoint contract (operator state under {@value #CURSORS_KEY}):
 * a map of {@code absolute file path -> next byte offset to read}. Because the
 * runtime shares one source-function instance across the subtasks of the source
 * vertex, every subtask snapshots the SAME full cursor map; on restore a subtask
 * only applies non-empty restored state, so whichever subtask wins the read race
 * resumes from the checkpointed cursors (deterministic under parallelism rescale).
 */
public class DirectoryFileSourceFunction implements SourceFunction<String>,
        CheckpointedSourceFunction<String>,
        io.nop.stream.core.common.functions.source.RecoveryTailResumeSource {

    private static final long serialVersionUID = 1L;

    public static final String CURSORS_KEY = "file-cursors";

    private final String directoryPath;
    private final long lineDelayMs;
    /**
     * Park time after all files are consumed before {@link #run(SourceContext)}
     * returns: gives the engine's periodic checkpoint scheduler time to durably
     * commit the rows fired by the end-of-input watermarks (bounded-run
     * determinism for scenario tests).
     */
    private final long finishLingerMs;

    /**
     * WI6 gated-drill option: post-drain hold window keeping the task in its main
     * loop (see the 4-arg constructor javadoc). Not final — serialized with the
     * deployment descriptor like the other fixture fields.
     */
    private long holdOpenMs;

    /**
     * Shared across subtask copies (the runtime shares the source UDF). Guarded by
     * its own monitor because snapshot/restore run on task threads while the reader
     * thread advances cursors.
     */
    private final TreeMap<String, Long> cursors = new TreeMap<>();

    /**
     * Shared across subtask copies (the runtime shares the source UDF).
     *
     * <p>Item 14 (distributed): {@code transient} + re-initialized in
     * {@code readObject} — this source UDF crosses JVM boundaries inside the
     * deployment descriptor's JobGraph (Java serialization), and a deserialized
     * instance with a null guard would NPE in {@code run()}. Non-final because
     * readObject cannot assign final fields.
     */
    private transient java.util.concurrent.atomic.AtomicBoolean runEntered =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private volatile boolean cancelled;

    public DirectoryFileSourceFunction(String directoryPath) {
        this(directoryPath, 0L, 0L);
    }

    public DirectoryFileSourceFunction(String directoryPath, long lineDelayMs, long finishLingerMs) {
        this(directoryPath, lineDelayMs, finishLingerMs, 0L);
    }

    /**
     * WI6 gated-drill option (graph-ir plan 2591): {@code holdOpenMs} > 0 parks the
     * task in its main loop for that window after all files are consumed (and before
     * the finish linger). Kill drills fire MID-HOLD so the coordinator's recovery
     * trigger model has live tasks to act on — a fully drained bounded fixture makes
     * the fencing-rotation acceptance point unsatisfiable. 0 = off.
     */
    public DirectoryFileSourceFunction(String directoryPath, long lineDelayMs,
                                       long finishLingerMs, long holdOpenMs) {
        if (directoryPath == null || directoryPath.isEmpty()) {
            throw new StreamException(io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_NULL_ARG)
                    .param("argName", "directoryPath");
        }
        this.directoryPath = directoryPath;
        this.lineDelayMs = lineDelayMs;
        this.finishLingerMs = finishLingerMs;
        this.holdOpenMs = holdOpenMs;
    }

    private void readObject(java.io.ObjectInputStream in)
            throws java.io.IOException, ClassNotFoundException {
        in.defaultReadObject();
        // Re-initialize the transient concurrency guard after cross-JVM
        // deserialization (Rule #24 — the un-initialized path must not NPE).
        this.runEntered = new java.util.concurrent.atomic.AtomicBoolean(false);
    }

    public String getDirectoryPath() {
        return directoryPath;
    }

    @Override
    public void run(SourceContext<String> ctx) throws Exception {
        // Parallel-subtask guard: the shared UDF must be read by exactly one subtask,
        // otherwise every subtask would re-emit the whole directory (duplicates).
        if (!runEntered.compareAndSet(false, true)) {
            // CRA 8.45 R4-05 W-06 (1.3-C1-003): typed rejection, NOT a silent
            // zero-event return. A loser inside the guard-held window (deployTask
            // slot replacement does not wait for the old thread) used to end as a
            // fake EOS and truncate a bounded-source recovery attempt — the guard
            // must never translate a DETECTED concurrency anomaly into silent
            // success (the same doctrine as the parent-family typed guards). The
            // rejected thread never held the guard, so it enters no cleanup path
            // and performs no reset; the in-flight run keeps ownership and the
            // recovery path owns the retry (attempt-3 re-enters after attempt-1
            // releases). Mirrors DebeziumCdcSourceFunction's run-entry guard form.
            throw new StreamException(ERR_STREAM_STATE_ERROR).param(ARG_DETAIL,
                    "run() re-entered while a previous run is still active — refusing silent "
                            + "zero-event EOS (typed rejection, recovery path owns the retry)");
        }
        // Plan 2512 C6-007 (design adjudication 4): the runtime may reuse the same
        // source-function instance across region restarts, so a stale cancellation
        // flag from the previous run must not silently starve the new run (zero
        // events, false EOS success). Reset right after winning the CAS and before
        // the first loop read; a cancel racing inside this window is re-issued by
        // teardown (StreamSourceOperator.close always calls cancel()).
        this.cancelled = false;
        try {
            for (File file : discoverFiles()) {
                if (cancelled) {
                    return;
                }
                emitRemaining(file, ctx);
            }
            if (holdOpenMs > 0 && !cancelled) {
                long deadline = System.currentTimeMillis() + holdOpenMs;
                long idleWatermark = 0L;
                while (!cancelled && System.currentTimeMillis() < deadline) {
                    // WI6 (plan 2591): an emission point is the ONLY control-plane
                    // drain point on the source task — a hold window that only
                    // sleeps would starve checkpoint triggering (mail never
                    // drained, epochs time out, no post-recovery commits). Emit a
                    // monotonically increasing idle watermark each slice: no data
                    // change, but checkpoint mail keeps flowing.
                    ctx.emitWatermark(++idleWatermark);
                    Thread.sleep(Math.min(lineDelayMs > 0 ? lineDelayMs : 100L, 500L));
                }
            }
            if (finishLingerMs > 0 && !cancelled) {
                Thread.sleep(finishLingerMs);
            }
        } finally {
            runEntered.set(false);
        }
    }

    private File[] listInputFiles() {
        File dir = new File(directoryPath);
        File[] files = dir.listFiles(File::isFile);
        if (files == null) {
            // Bounded source over a missing directory is a fixture error, not an
            // empty stream: fail fast instead of silently completing.
            throw new IllegalStateException("Transaction log directory does not exist: " + directoryPath);
        }
        return files;
    }

    private List<File> discoverFiles() {
        File[] files = listInputFiles();
        List<File> sorted = new ArrayList<>(Arrays.asList(files));
        sorted.sort((a, b) -> a.getName().compareTo(b.getName()));
        return sorted;
    }

    /**
     * Reads {@code file} from the checkpointed cursor and emits each line through
     * {@code ctx}, advancing the per-file byte cursor after every line terminator
     * (LF, CRLF and lone CR are all recognized; the fixture line format is ASCII —
     * one byte per character, matching the {@code userId,amount,eventTime} format).
     */
    /**
     * CRA 8.45 R4-05 W-06 test seam (design B.2 seam ruling): widened from private
     * to protected with zero logic change so a test subclass can hold the guard-held
     * window deterministically (park AFTER the super call = reads done, finally
     * reset not yet run).
     */
    protected void emitRemaining(File file, SourceContext<String> ctx) throws Exception {
        long cursor = currentCursor(file);
        if (cursor >= file.length()) {
            return;
        }

        byte[] buffer = new byte[8192];
        StringBuilder line = new StringBuilder();
        try (InputStream in = new FileInputStream(file)) {
            long skipped = in.skip(cursor);
            if (skipped != cursor) {
                throw new IOException("Failed to seek to cursor " + cursor + " of " + file);
            }
            long offset = cursor;
            boolean lineHasContent = false;
            boolean pendingCr = false;
            int read;
            while ((read = in.read(buffer)) != -1) {
                if (cancelled) {
                    return;
                }
                for (int i = 0; i < read; i++) {
                    if (cancelled) {
                        return;
                    }
                    byte b = buffer[i];
                    if (pendingCr) {
                        // the previous '\r' already ended the line and advanced the cursor
                        pendingCr = false;
                        if (b == '\n') {
                            offset++;
                            advanceCursor(file, offset);
                            continue;
                        }
                        // not CRLF: fall through and treat this byte normally
                    }
                    offset++;
                    if (b == '\n' || b == '\r') {
                        emitLine(line, lineHasContent, ctx);
                        lineHasContent = false;
                        advanceCursor(file, offset);
                        pendingCr = b == '\r';
                    } else {
                        line.append((char) b);
                        lineHasContent = true;
                    }
                }
            }
            if (lineHasContent) {
                // final line without terminator
                emitLine(line, true, ctx);
                advanceCursor(file, offset);
            }
        }
    }

    private void emitLine(StringBuilder line, boolean hasContent, SourceContext<String> ctx)
            throws InterruptedException {
        if (hasContent) {
            ctx.collect(line.toString());
            if (lineDelayMs > 0) {
                Thread.sleep(lineDelayMs);
            }
        }
        line.setLength(0);
    }

    private long currentCursor(File file) {
        synchronized (cursors) {
            return cursors.getOrDefault(file.getAbsolutePath(), 0L);
        }
    }

    private void advanceCursor(File file, long offset) {
        synchronized (cursors) {
            cursors.put(file.getAbsolutePath(), offset);
        }
    }

    @Override
    public void cancel() {
        cancelled = true;
    }

    /**
     * Parallel2Pc recovery protocol (see
     * {@link io.nop.stream.core.common.functions.source.RecoveryTailResumeSource}):
     * on the distributed restore path the durable edge queues are the
     * authoritative recovery replay face — every record this source emitted
     * entered a durable queue synchronously before its cursor advanced, so the
     * queue backlog replay covers all post-cut records exactly once. This
     * source therefore advances every file cursor to the file's end (no
     * re-emission) while the run loop / hold-open window stays alive for the
     * recovery window. The LOCAL in-memory topology never calls this — there,
     * source replay is the ONLY face and stays authoritative.
     */
    @Override
    public void resumeAtTail() {
        File[] files = listInputFiles();
        if (files == null) {
            return;
        }
        synchronized (cursors) {
            for (File file : files) {
                cursors.put(file.getAbsolutePath(), file.length());
            }
        }
    }

    /**
     * The source is replayable: per-file byte cursors are checkpointed into
     * operator state and a recovered run resumes from the checkpointed position,
     * so {@code STRICT_EXACTLY_ONCE} pipelines may use it.
     */
    @Override
    public io.nop.stream.core.common.functions.source.SourceConsistencyCapability getSourceConsistency() {
        return io.nop.stream.core.common.functions.source.SourceConsistencyCapability.REPLAYABLE;
    }

    // ---- CheckpointedSourceFunction ----

    @Override
    public OperatorSnapshotResult snapshotState(long checkpointId) {
        OperatorSnapshotResult result = new OperatorSnapshotResult();
        result.setCheckpointId(checkpointId);
        TreeMap<String, Long> snapshot;
        synchronized (cursors) {
            snapshot = new TreeMap<>(cursors);
        }
        result.putOperatorState(CURSORS_KEY, snapshot);
        return result;
    }

    @Override
    @SuppressWarnings("unchecked")
    public void initializeState(TaskStateSnapshot state) {
        if (state == null) {
            return;
        }
        Object raw = state.getOperatorState(CURSORS_KEY);
        if (raw == null) {
            return;
        }
        if (!(raw instanceof Map)) {
            throw new StreamException(ERR_STREAM_STATE_ERROR)
                    .param(ARG_STATE_NAME, CURSORS_KEY)
                    .param(ARG_DETAIL, "file cursor state is not a Map: " + raw.getClass().getName());
        }
        Map<String, Long> restored = (Map<String, Long>) raw;
        if (restored.isEmpty()) {
            // A subtask whose snapshot carried no cursors must NOT wipe cursors a
            // sibling subtask already restored into the shared map (a scale-up
            // subtask restores empty state).
            return;
        }
        synchronized (cursors) {
            putAllCursors(restored);
        }
    }

    /**
     * Plan 2512 C3-008 (design adjudication 2): incremental merge-max restore
     * instead of the previous clear+putAll REPLACE. The runtime shares one
     * source-function instance across subtasks and across region restarts, so a
     * sibling subtask may already have restored or advanced cursors in the shared
     * map when a lagging checkpoint is replayed here; a REPLACE would wipe those
     * newer positions and make every later checkpoint lag behind emitted progress
     * (recovery then replays windows already reflected downstream).
     *
     * <p>Per-file cursor monotonicity: {@link #advanceCursor} only fires after a
     * line is emitted, so any position already present in the shared map marks a
     * prefix that was certainly emitted. Taking the max of the restored position
     * and the existing position therefore merges the union of emitted prefixes:
     * no loss (never rewind behind an emitted boundary) and no duplication (never
     * jump past one) at once. For a cold cross-process restore the shared map is
     * empty and the merge degenerates to a plain write — same code path.
     */
    private void putAllCursors(Map<String, Long> restored) {
        for (Map.Entry<String, ?> entry : restored.entrySet()) {
            Object value = entry.getValue();
            long offset;
            if (value instanceof Number) {
                offset = ((Number) value).longValue();
            } else {
                offset = Long.parseLong(String.valueOf(value));
            }
            cursors.merge(String.valueOf(entry.getKey()), offset, Math::max);
        }
    }
}
