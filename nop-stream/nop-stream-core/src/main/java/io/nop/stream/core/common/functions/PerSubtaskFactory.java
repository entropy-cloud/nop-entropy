/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.common.functions;

import java.io.Serializable;

/**
 * Explicit per-subtask instantiation contract for stateful user functions
 * (graph-ir design §3.5, WI5): a function that carries per-instance mutable state
 * AND must stay parallel-safe declares HOW each subtask's instance is built, instead
 * of relying on the removed Java-serialization copy.
 *
 * <p>The wrapping operator's {@code OperatorProvider} invokes
 * {@link #forSubtask(io.nop.stream.core.assembly.SubtaskCtx)} inside
 * {@code setup(SubtaskCtx)}: each subtask gets a fresh instance with its own
 * mutable state, wired with the same immutable configuration as the template bean.
 * Instances must not share mutable state; configuration (lookup clients, DSL
 * parameters) is shared by reference.
 *
 * <p>The dual face (the object is both the template function and its factory) keeps
 * the bean-declaration path unchanged: the DSL resolves one bean, and the resolved
 * instance doubles as the factory.
 *
 * @param <F> the function type produced per subtask (the implementing class itself)
 */
public interface PerSubtaskFactory<F> extends Serializable {

    /**
     * Produces the function instance for the subtask identified by {@code ctx}
     * (carries the deployment {@code TaskLocation} and subtask index, for functions
     * that key external state by identity).
     *
     * @param ctx the per-subtask setup context (non-null)
     * @return an independent function instance for the subtask
     */
    F forSubtask(io.nop.stream.core.assembly.SubtaskCtx ctx);
}
