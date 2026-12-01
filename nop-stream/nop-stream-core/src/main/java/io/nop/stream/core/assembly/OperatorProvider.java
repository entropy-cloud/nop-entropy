/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.assembly;

import io.nop.stream.core.operators.Shareable;
import io.nop.stream.core.operators.StreamOperator;

/**
 * Provider contract for stream operators (graph-ir design §3.5): an operator enters
 * assembly as a <em>provider</em>, not as a shared live instance. Each parallel
 * subtask receives its own operator instance created by {@link #setup(SubtaskCtx)} —
 * there is no Java-serialization copy anywhere on this path.
 *
 * <p>The contract replaces the removed per-instance copy trio (WI5):
 * constructor-based providers give every subtask a fresh operator whose transient
 * state (output wiring, keyed state backend, watermark tracking, NFA, collectors,
 * timer services) is left empty and re-initialized by {@code open()}. User functions
 * that hold per-subtask state declare their own per-subtask instantiation (e.g.
 * {@code TwoPhaseCommitSinkFunction#forTaskLocation},
 * {@code SubtaskShardedSourceFunction#forSubtaskIndex}) and the wrapping operator's
 * provider invokes it inside {@link #setup}.
 *
 * <p><strong>Fixed assembly order</strong> (cross-cutting concerns, design §3.5):
 * within {@code setup}, a provider constructs the operator and binds, in this order:
 * <ol>
 *   <li>function resolution / bean dereference (per-subtask function instantiation
 *       where the function contract declares it)</li>
 *   <li>deployment-identity binding (metric scope keys, 2PC ledger namespaces —
 *       from {@link SubtaskCtx#getLocation()})</li>
 *   <li>state declarations are carried as configuration only; the keyed/operator
 *       state backend is provisioned per subtask in {@code open()} as before</li>
 * </ol>
 * Timer/watermark services are injected by the task invokable after setup; checkpoint
 * callback registration order is the task-level wiring contract and is unchanged.
 *
 * <p>Operators that are safe to share across subtasks (annotated {@link Shareable})
 * may return the same instance from every {@code setup} call.
 */
@FunctionalInterface
public interface OperatorProvider {

    /**
     * Produces the operator instance for the subtask identified by {@code ctx}.
     *
     * @param ctx the per-subtask setup context (non-null; carries the deployment
     *            {@link SubtaskCtx#getLocation() TaskLocation} and subtask index)
     * @return a fresh operator instance for the subtask (transient fields empty until
     *         {@code open()}), or the shared instance for {@link Shareable} operators
     */
    StreamOperator<?> setup(SubtaskCtx ctx);
}
