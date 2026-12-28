/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import io.nop.constraint.model.BoolExpr;

import java.util.ArrayList;
import java.util.List;

/**
 * Fills the WI8 traceability slots of obligations emitted by the WI6 lowerer: every obligation of
 * a {@link LoweringResult.Obligations} result is wrapped in a {@link Traced} decorator carrying
 * the stable {@code obligationId} and {@link Origin} queried from the model's
 * {@link TraceIndex} by node identity.
 *
 * <p>This decorator is the single WI8 fill point (instead of mutating the WI6 lowerer internals)
 * so the public obligation shapes and equality semantics of the lowering suite stay untouched.
 * Policy for nodes without a trace entry (models assembled outside the compiler): the obligation
 * id and origin stay null — documented, never silently faked. The one lowerer-synthesized wrapper
 * without an authored node counterpart, {@code IsNull -> Not(NotNull)}, gets a
 * {@link OriginRole#GENERATED} origin chained to the authored {@code IsNull} node.</p>
 */
public final class ProofTracer {

    private ProofTracer() {
    }

    /**
     * Traces every obligation of a lowering result against the model node that produced it.
     * {@link LoweringResult.Unprovable} results carry no obligation and are returned unchanged.
     */
    public static LoweringResult trace(LoweringResult result, Object node, TraceIndex index) {
        if (result == null)
            throw new IllegalArgumentException("result must not be null");
        if (index == null)
            throw new IllegalArgumentException("index must not be null");
        if (!(result instanceof LoweringResult.Obligations obligations))
            return result;
        List<ConstraintObligation> traced = new ArrayList<>(obligations.obligations().size());
        for (ConstraintObligation obligation : obligations.obligations())
            traced.add(traceObligation(obligation, node, index));
        return new LoweringResult.Obligations(traced);
    }

    /**
     * Traces a single obligation emitted for the given model node.
     */
    public static ConstraintObligation traceObligation(ConstraintObligation obligation, Object node,
                                                       TraceIndex index) {
        if (obligation == null)
            throw new IllegalArgumentException("obligation must not be null");
        if (obligation instanceof Traced)
            return obligation;
        String id = index.obligationIdOf(node);
        Origin origin = index.originOf(node);
        if (obligation instanceof ConstraintObligation.Not && node instanceof BoolExpr.IsNull) {
            // the lowerer synthesizes Not(NotNull) for IsNull: the emitted wrapper has no authored
            // counterpart of its own, so it carries GENERATED chained to the authored node origin
            // (which stays null when the node itself is untraced, per the documented null policy)
            Origin authored = index.originOf(node);
            String nodeId = "generated:not-null";
            if (authored != null)
                nodeId = nodeId + "<-" + authored.nodeId();
            origin = new Origin(OriginRole.GENERATED, authored == null ? null : authored.source(),
                    nodeId, authored);
            id = nodeId;
        }
        return new Traced(obligation, id, origin);
    }
}
