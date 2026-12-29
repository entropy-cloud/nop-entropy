/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import io.nop.constraint.core.ConstraintModelCompiler;
import io.nop.constraint.model.ConstraintModel;
import io.nop.constraint.model.ConstraintModelDraft;
import io.nop.constraint.model.ConstraintModels;
import io.nop.constraint.model.ConstraintRule;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Shared fixtures for the WI7 proof-adapter tests: traced compiled models (WI2 compiler + WI8
 * trace index) so witnesses carry real obligation ids and replay through the engine.
 */
final class ProofAdapterTestSupport {

    private ProofAdapterTestSupport() {
    }

    /** A mutable map value (plain-object schema target). */
    static Map<String, Object> mapValue(Object... pairs) {
        Map<String, Object> value = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2)
            value.put((String) pairs[i], pairs[i + 1]);
        return value;
    }

    /** Wraps an obligation with a synthetic WI8 trace identity. */
    static ConstraintObligation traced(ConstraintObligation obligation, String id) {
        Object node = new Object();
        TraceIndex.Builder builder = TraceIndex.builder();
        builder.add(node, id, new Origin(OriginRole.RULE, null, id, null));
        return ProofTracer.traceObligation(obligation, node, builder.build());
    }

    /**
     * Compiles a model whose root rule carries the given trace id; engine diagnostics for the
     * root rule then carry that obligationId, so witnesses replay against real ids.
     */
    static ConstraintModel tracedModel(ConstraintRule rootRule, String rootId,
                                       Map<String, Object> params) {
        ConstraintModelDraft draft = new ConstraintModelDraft();
        draft.setTargetType("test.Object");
        for (Map.Entry<String, Object> entry : params.entrySet())
            draft.putParam(entry.getKey(), entry.getValue());
        draft.setRootRule(rootRule);
        ConstraintModel model = new ConstraintModelCompiler().compile(draft);
        TraceIndex.Builder builder = TraceIndex.builder();
        builder.add(rootRule, rootId, new Origin(OriginRole.RULE, null, rootId, null));
        return ConstraintModels.withTrace(model, builder.build());
    }
}
