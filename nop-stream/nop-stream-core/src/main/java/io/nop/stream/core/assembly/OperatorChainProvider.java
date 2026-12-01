/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.assembly;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import io.nop.stream.core.common.functions.KeySelector;
import io.nop.stream.core.jobgraph.OperatorChain;
import io.nop.stream.core.operators.StreamOperator;

/**
 * Provider-level form of an {@link OperatorChain} (graph-ir design §3.5): the chain
 * spec holds one {@link OperatorProvider} per fused operator plus the chain's key
 * selectors, and produces a live {@link OperatorChain} per subtask via
 * {@link #setup(SubtaskCtx)}.
 *
 * <p>This is the unit the execution plan carries per vertex — the per-subtask chain
 * instantiation no longer goes through {@code deepCopy}'s Java-serialization path.
 * Providers are obtained from assembled template operators via
 * {@link OperatorChain#toProvider()} today, and from GraphIR via
 * {@code StreamJobBuilder} once the IR-driven path lands (WI6).
 */
public class OperatorChainProvider {

    private final List<OperatorProvider> operators;
    private final List<KeySelector<?, ?>> keySelectors;

    public OperatorChainProvider(List<OperatorProvider> operators, List<KeySelector<?, ?>> keySelectors) {
        if (operators == null || operators.isEmpty()) {
            throw new IllegalArgumentException("OperatorChainProvider: operators is null or empty");
        }
        this.operators = new ArrayList<>(operators);
        this.keySelectors = keySelectors != null ? new ArrayList<>(keySelectors) : Collections.emptyList();
    }

    /**
     * Instantiates the chain for the given subtask: every operator provider runs its
     * {@code setup} in list order, producing a chain with fresh per-subtask operator
     * state. Key selectors are shared by reference (they are stateless value objects).
     */
    public OperatorChain setup(SubtaskCtx ctx) {
        List<StreamOperator<?>> ops = new ArrayList<>(operators.size());
        for (OperatorProvider provider : operators) {
            ops.add(provider.setup(ctx));
        }
        return new OperatorChain(ops, new ArrayList<>(keySelectors));
    }

    public List<OperatorProvider> getOperatorProviders() {
        return Collections.unmodifiableList(operators);
    }

    public int getNumberOfOperators() {
        return operators.size();
    }
}
