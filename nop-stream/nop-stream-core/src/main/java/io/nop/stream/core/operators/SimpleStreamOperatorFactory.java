/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.operators;

import java.io.Serializable;

import io.nop.stream.core.common.typeinfo.TypeInformation;
import io.nop.stream.core.exceptions.StreamException;
import static io.nop.stream.core.operators.ChainingStrategy.ALWAYS;

public class SimpleStreamOperatorFactory<OUT> implements StreamOperatorFactory<OUT>, Serializable {
    
    private static final long serialVersionUID = 1L;

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(SimpleStreamOperatorFactory.class);
    
    private final StreamOperator<OUT> operator;
    private final String name;
    private final int parallelism;
    private ChainingStrategy chainingStrategy = ALWAYS;
    
    public SimpleStreamOperatorFactory(StreamOperator<OUT> operator, String name, int parallelism) {
        this.operator = operator;
        this.name = name;
        this.parallelism = parallelism;
    }
    
    public SimpleStreamOperatorFactory(StreamOperator<OUT> operator, String name) {
        this(operator, name, 1);
    }

    public SimpleStreamOperatorFactory(StreamOperator<OUT> operator, String name, int parallelism,
                                       ChainingStrategy chainingStrategy) {
        this(operator, name, parallelism);
        this.chainingStrategy = chainingStrategy;
    }
    
    /**
     * WI5 (graph-ir design §3.5): the Java-serialization copy branch is removed.
     * Per-subtask instances come from the wrapped operator's provider; shareable
     * operators return the shared instance. Operators that declare neither a
     * provider nor shareability fail typed (No-Silent-No-Op) — the same contract
     * the removed serialization branch enforced, now via {@code provider()}.
     *
     * <p><strong>Identity caveat (F-nop-stream-core-part2-02)</strong>: this public
     * SPI has no deployment coordinates, so the provider setups run with
     * {@code SubtaskCtx.anonymous()} (subtaskIndex = -1). Functions implementing
     * {@code PerSubtaskFactory} that derive per-subtask identity (2PC ledger keys,
     * shard routing) MUST NOT be deployed through this factory with parallelism
     * &gt; 1 — use the IR assembly path ({@code IrJobGraphCompiler}) which hands
     * each subtask its real {@link io.nop.stream.core.assembly.SubtaskCtx}.
     */
    @Override
    public StreamOperator<OUT> createStreamOperator(TypeInformation<OUT> outputType) {
        if (operator.isShareable()) {
            LOG.warn("Operator '{}' is shareable; returning shared instance across subtasks. "
                    + "Ensure operator holds no per-subtask mutable state.", name);
            return operator;
        }
        return (StreamOperator<OUT>) operator.provider()
                .setup(io.nop.stream.core.assembly.SubtaskCtx.anonymous());
    }

    public StreamOperator<OUT> getRawOperator() {
        return operator;
    }
    
    @Override
    public int getParallelism() {
        return parallelism;
    }
    
    @Override
    public String getName() {
        return name;
    }

    @Override
    public ChainingStrategy getChainingStrategy() {
        return chainingStrategy;
    }

    public void setChainingStrategy(ChainingStrategy chainingStrategy) {
        this.chainingStrategy = chainingStrategy;
    }
}
