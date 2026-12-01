/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.assembly;

import java.util.HashMap;
import java.util.Map;

import io.nop.stream.core.model.graph.GraphNode;

/**
 * Assembly context handed to {@link StreamJobBuilder} (graph-ir design §3.5): the
 * bean container / function resolver face the builder dereferences IR declarations
 * (bean names, expression source) against. The IR itself never carries resolved
 * function objects — dereferencing happens here, at assembly time.
 *
 * <p>WI5 contract surface: function resolution goes through the
 * {@link FunctionResolver} SPI (bridged from the flow module's
 * {@code BeanFunctionResolver} by higher layers). The XPL compile cache rides the
 * resolver implementation; the state backend stays task-level (provisioned in
 * {@code open()} per subtask as today) and checkpoint coordination stays vertex-level
 * (WI5 Open Question adjudication — see {@link SubtaskCtx}).
 */
public class AssemblyContext {

    /**
     * Resolves IR function references to executable function instances:
     * bean names against the bean container, expression source against the XPL
     * compiler (implementations cache compiled functions by source hash, per
     * design §3.5).
     */
    public interface FunctionResolver {
        /**
         * @param ref the declaration reference (bean name or expression source as
         *            written in the DSL — the IR carries it verbatim)
         * @param expectedType the functional interface the resolved object must
         *                     implement (e.g. MapFunction); implementors fail typed
         *                     on mismatch
         * @return the function instance (shared across subtasks unless its own
         *         contract declares per-subtask instantiation)
         */
        Object resolve(String ref, Class<?> expectedType);
    }

    private final FunctionResolver functionResolver;

    /**
     * Connector catalog (WI6): resolves IR source/sink spec connector names to
     * endpoint functions. Null = bean-ref-only assembly (connector kinds fail typed).
     */
    private final io.nop.stream.core.connector.registry.StreamConnectorCatalog connectorCatalog;

    /**
     * Extra kind-specific options keyed by IR node id (e.g. type information the
     * resolver cannot derive); unknown keys are ignored by the builder.
     */
    private final Map<String, Object> nodeOptions = new HashMap<>();

    /**
     * Pre-resolved functions keyed by IR node id (WI6 launcher): the compiled-model
     * launch path (IrStreamLauncher) binds each transform's compiled user function
     * (xdef-fn decoded from the DSL) under its node id — the compiler prefers these
     * over the raw declaration refs in params.
     */
    private final Map<String, Object> functionsById = new HashMap<>();

    public AssemblyContext functionById(String nodeId, Object fn) {
        functionsById.put(nodeId, fn);
        return this;
    }

    public Object functionById(String nodeId) {
        return functionsById.get(nodeId);
    }

    /**
     * WI6 S-E2: whether any registered sink is a TwoPhaseCommitSinkFunction — set
     * by the API-face IR accumulator; copied onto the JobGraph by the compiler so
     * the runtime 2PC gate works on provider-held vertices (empty template chains).
     */
    private boolean twoPhaseSink;

    public AssemblyContext twoPhaseSink(boolean twoPhaseSink) {
        this.twoPhaseSink = twoPhaseSink;
        return this;
    }

    public boolean isTwoPhaseSink() {
        return twoPhaseSink;
    }

    /** CEP pattern declarations (patternRef → canonical pattern XML), WI6. */
    private final Map<String, String> patternXml = new HashMap<>();

    /** WI8：多 pattern cep 节点的输出通道（operatorId → as 通道名列表）；null=单 pattern。 */
    private final Map<String, java.util.List<String>> multiPatternChannels = new HashMap<>();

    public AssemblyContext multiPatternChannels(String operatorId, java.util.List<String> channels) {
        multiPatternChannels.put(operatorId, channels);
        return this;
    }

    /** @return 该 cep 节点的多 pattern 输出通道；null = 非 multi-pattern 节点。 */
    public java.util.List<String> multiPatternChannels(String operatorId) {
        return multiPatternChannels.get(operatorId);
    }

    public AssemblyContext patternXml(String patternRef, String xml) {
        patternXml.put(patternRef, xml);
        return this;
    }

    public String patternXml(String patternRef) {
        return patternXml.get(patternRef);
    }

    public AssemblyContext(FunctionResolver functionResolver) {
        this(functionResolver, null);
    }

    public AssemblyContext(FunctionResolver functionResolver,
                           io.nop.stream.core.connector.registry.StreamConnectorCatalog connectorCatalog) {
        if (functionResolver == null) {
            throw new IllegalArgumentException("AssemblyContext: functionResolver is null");
        }
        this.functionResolver = functionResolver;
        this.connectorCatalog = connectorCatalog;
    }

    public io.nop.stream.core.connector.registry.StreamConnectorCatalog getConnectorCatalog() {
        return connectorCatalog;
    }

    public FunctionResolver getFunctionResolver() {
        return functionResolver;
    }

    public AssemblyContext nodeOption(String nodeId, Object value) {
        nodeOptions.put(nodeId, value);
        return this;
    }

    public Object nodeOption(String nodeId) {
        return nodeOptions.get(nodeId);
    }

    /**
     * Probes a bean class for the {@code ParallelismCheckable} deployment contract
     * WITHOUT instantiating it (design §3.5: the class is on the classpath — a type
     * probe suffices). Used by the builder to turn the UDF shardability question
     * into a declarative spec attribute.
     */
    public boolean implementsParallelismCheckable(Class<?> beanClass) {
        return io.nop.stream.core.common.functions.source.ParallelismCheckable.class
                .isAssignableFrom(beanClass);
    }
}
