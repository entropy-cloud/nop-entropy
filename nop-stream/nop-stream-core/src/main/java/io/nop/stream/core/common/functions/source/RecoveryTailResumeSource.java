/*
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.common.functions.source;

/**
 * Parallel2Pc recovery protocol (2026-11-29 residual fix): a replayable source
 * that can suppress its own recovery replay when the durable input channels are
 * the authoritative replay face.
 *
 * <p><strong>Protocol semantics</strong> — a distributed recovery has TWO
 * candidate replay faces and exactly one may deliver:
 * <ol>
 *   <li><em>Source replay</em>: the source resumes from its checkpointed cursor
 *       and re-emits records emitted after the durable epoch.</li>
 *   <li><em>Durable-queue replay</em>: the intermediate edge queues re-deliver
 *       their post-cut backlog from the checkpointed per-channel consumption
 *       cursors.</li>
 * </ol>
 * Both faces cover the SAME post-cut records (every record the source emitted
 * after the cut entered a durable queue synchronously before its cursor
 * advanced), so delivering both double-derives downstream outputs — the
 * duplicate-commit face of the Parallel2Pc convergence failure. The queue face
 * is strictly more complete (it also re-delivers records sitting unconsumed in
 * an edge queue when a consumer died — records the source would never
 * re-emit), so on the distributed restore path the queue face is authoritative
 * and the source MUST resume at tail without re-emitting.
 *
 * <p>Implementations advance their internal replay position to end-of-input
 * (already-emitted boundary) while keeping the task's main loop / hold-open
 * behavior alive — recovery still needs live tasks. Only the remote restore
 * path invokes this (LOCAL in-memory topologies keep source replay as their
 * only face and must NOT call it).
 */
public interface RecoveryTailResumeSource {

    /**
     * Suppresses this source's recovery replay: the internal replay position
     * advances to the end-of-input boundary so a resumed run emits no
     * already-emitted records. Idempotent; called once on the recovery restore
     * path before {@link SourceFunction#run} starts.
     */
    void resumeAtTail();
}
