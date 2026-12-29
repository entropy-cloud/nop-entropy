/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import io.nop.constraint.core.ConstraintModelCompiler;
import io.nop.constraint.core.ConstraintValidationContext;
import io.nop.constraint.model.CompareOp;
import io.nop.constraint.model.ConstraintModel;
import io.nop.constraint.model.ConstraintModelBuilder;
import io.nop.constraint.model.ConstraintModels;
import io.nop.constraint.model.ConstraintRule;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static io.nop.constraint.model.ConstraintModelBuilder.boolLit;
import static io.nop.constraint.model.ConstraintModelBuilder.check;
import static io.nop.constraint.model.ConstraintModelBuilder.compare;
import static io.nop.constraint.model.ConstraintModelBuilder.lit;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * WI7 integration: full chain compile (WI2) &rarr; lower (WI6) &rarr; solve (WI7 adapter) &rarr;
 * ProofResult carrying the WI8 TraceIndex obligationId/origin, closed by witness replay through
 * the WI3 engine.
 */
public class TestProofAdapterIntegration {

    private record Chain(ConstraintModel model, ConstraintObligation obligation,
                         ConstraintRule rootRule, String rootId) {
    }

    private Chain chain(ConstraintRule.Check rootCheck, String rootId) {
        io.nop.constraint.model.ConstraintModelDraft draft = new io.nop.constraint.model.ConstraintModelDraft();
        draft.setTargetType("test.Object");
        draft.setRootRule(rootCheck);
        ConstraintModel compiled = new ConstraintModelCompiler().compile(draft);
        TraceIndex.Builder builder = TraceIndex.builder();
        builder.add(rootCheck, rootId, new Origin(OriginRole.RULE, null, rootId, null));
        ConstraintModel model = ConstraintModels.withTrace(compiled, builder.build());
        LoweringResult lowered = new ConstraintObligationLowerer(model).lowerRoot();
        LoweringResult traced = ProofTracer.trace(lowered, rootCheck, builder.build());
        LoweringResult.Obligations obligations = assertInstanceOf(LoweringResult.Obligations.class,
                traced);
        assertEquals(1, obligations.obligations().size());
        return new Chain(model, obligations.obligations().get(0), rootCheck, rootId);
    }

    @Test
    public void testFullChainProvesTracedInvariant() {
        Chain chain = chain(check(boolLit(true)), "ob-root");
        assertEquals("ob-root", chain.obligation().obligationId());
        assertNotNull(chain.obligation().origin());
        assertEquals(OriginRole.RULE, chain.obligation().origin().role());
        ProofResult result = new ReferenceProofAdapter().solve(chain.obligation(),
                ProofAssumptions.ofGroundDomain(List.of(Map.of("x", 1))), ProofBounds.DEFAULT);
        assertEquals(CheckVerdict.PROVED, result.verdict());
        assertEquals("ob-root", result.obligationId());
        assertNotNull(result.origin());
        assertNull(result.reason());
    }

    @Test
    public void testFullChainViolatesAndReplays() {
        Chain chain = chain(check(compare(CompareOp.EQ, lit(1), lit(2))), "ob-root");
        ProofResult result = new ReferenceProofAdapter().solve(chain.obligation(),
                ProofAssumptions.ofGroundDomain(List.of(Map.of())), ProofBounds.DEFAULT);
        assertEquals(CheckVerdict.VIOLATED, result.verdict());
        assertEquals("ob-root", result.obligationId());
        ProofWitness witness = assertInstanceOf(ProofWitness.class, result.witness());
        assertEquals("ob-root", witness.obligationId());
        // the witness replays against the same compiled model: the VIOLATED diagnostic recurs
        ProofResult replayed = WitnessReplay.replay(result, chain.model(),
                ConstraintValidationContext.builder().build());
        assertEquals(CheckVerdict.VIOLATED, replayed.verdict());
        assertNull(replayed.reason());
    }

    @Test
    public void testLowererCombinationSemanticsStayIntact() {
        // a When with a literal-false guard lowers and solves to NOT_APPLICABLE points -> PROVED
        ConstraintRule.When when = ConstraintModelBuilder.whenRule(boolLit(false),
                check(compare(CompareOp.EQ, lit(1), lit(2))));
        io.nop.constraint.model.ConstraintModelDraft draft = new io.nop.constraint.model.ConstraintModelDraft();
        draft.setTargetType("test.Object");
        draft.setRootRule(when);
        ConstraintModel compiled = new ConstraintModelCompiler().compile(draft);
        TraceIndex.Builder builder = TraceIndex.builder();
        builder.add(when, "ob-root", new Origin(OriginRole.RULE, null, "ob-root", null));
        ConstraintModel model = ConstraintModels.withTrace(compiled, builder.build());
        LoweringResult traced = ProofTracer.trace(new ConstraintObligationLowerer(model).lowerRoot(),
                when, builder.build());
        ConstraintObligation obligation = assertInstanceOf(LoweringResult.Obligations.class, traced)
                .obligations().get(0);
        ProofResult result = new ReferenceProofAdapter().solve(obligation,
                ProofAssumptions.ofGroundDomain(List.of(Map.of())), ProofBounds.DEFAULT);
        // guard false -> the body is NOT_APPLICABLE at every point; the forall goal is proved
        assertEquals(CheckVerdict.PROVED, result.verdict());
    }
}
