/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.assembly;

import io.nop.stream.core.checkpoint.TaskLocation;

/**
 * Per-subtask setup context handed to {@link OperatorProvider#setup(SubtaskCtx)} on
 * the assembly path (graph-ir design §3.5).
 *
 * <p>WI5 contract surface: the context carries the stable deployment identity of the
 * subtask. Providers use it to bind per-subtask identity into freshly constructed
 * operator instances (2PC commit ledger namespaces, metric scope keys, source shard
 * routing) — exactly what the removed serialization-copy identity pipeline carried.
 *
 * <p><strong>Scope decision (WI5 Open Question adjudication)</strong>: checkpoint
 * coordination state (barrier tracker, barrier alignment) is deliberately NOT part of
 * {@code SubtaskCtx}. Barrier alignment is a vertex-level concern wired by the
 * execution plan into the task invokable ({@code StreamTaskInvokable} / {@code
 * InputGate}), not a per-operator assembly input. Checkpoint callbacks remain
 * operator-level ({@code snapshotCallback}); only their <em>registration order</em>
 * is fixed by the assembly contract (see {@link OperatorProvider}).
 *
 * <p>Extension surface (wired with the IR-driven execution path, WI6): state backend
 * binding, bean container and the XPL compile cache become reachable from here once
 * {@code StreamJobBuilder} assembles providers directly from GraphIR.
 */
public class SubtaskCtx {

    private final TaskLocation location;

    public SubtaskCtx(TaskLocation location) {
        if (location == null) {
            throw new IllegalArgumentException("SubtaskCtx: location is null");
        }
        this.location = location;
    }

    /**
     * A context without deployment coordinates, for assembly points that run before
     * a deployment location exists (embedded/test usage, legacy
     * {@code StreamOperatorFactory#createStreamOperator} callers). The index is
     * negative — the same "no identity" sentinel the removed index-less copy path used.
     */
    public static SubtaskCtx anonymous() {
        return new SubtaskCtx(new TaskLocation("anonymous", "pipeline-0", "anonymous", -1));
    }

    public TaskLocation getLocation() {
        return location;
    }

    /**
     * The runtime subtask index (0..parallelism-1), stable across region restarts.
     * Negative on {@link #anonymous()}.
     */
    public int getSubtaskIndex() {
        return location.getTaskIndex();
    }

    @Override
    public String toString() {
        return "SubtaskCtx{" + location + "}";
    }
}
