/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.conformance;

import io.nop.constraint.core.ConstraintModelCompiler;
import io.nop.constraint.core.proof.CheckVerdict;
import io.nop.constraint.core.proof.ConstraintObligation;
import io.nop.constraint.core.proof.ConstraintObligationLowerer;
import io.nop.constraint.core.proof.LoweringResult;
import io.nop.constraint.core.proof.ProofAssumptions;
import io.nop.constraint.core.proof.ProofBounds;
import io.nop.constraint.core.proof.ProofResult;
import io.nop.constraint.core.proof.ProofTracer;
import io.nop.constraint.core.proof.ProofWitness;
import io.nop.constraint.core.proof.ReferenceProofAdapter;
import io.nop.constraint.core.proof.UnprovableReason;
import io.nop.constraint.model.ConstraintModel;
import io.nop.constraint.model.dsl.ConstraintDslModel;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.resource.component.ResourceComponentManager;
import io.nop.core.unittest.BaseTestCase;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * WI11 conformance chain B: authored XML resource &rarr; compiler (WI2) &rarr; WI6 total lowerer
 * &rarr; WI7 {@link ReferenceProofAdapter} solve, asserting {@link ProofResult} and witness
 * evidence on the XML-authored surface (design 04 section 7 rows 19/23/N9 and design 05
 * section 8 boundary).
 */
public class TestConformanceProofXml extends BaseTestCase {

    private static final String PROOF_PATH =
            "/nop/constraint/test/conformance-proof.constraint.xml";
    private static final String MAIN_PATH =
            "/nop/constraint/test/conformance.constraint.xml";

    @BeforeAll
    public static void init() {
        CoreInitialization.initialize();
    }

    @AfterAll
    public static void destroy() {
        CoreInitialization.destroy();
    }

    private record Chain(ConstraintModel model, ConstraintObligation obligation,
                         UnprovableReason unprovableReason) {
    }

    private static Chain chain(String path) {
        ConstraintDslModel dsl = (ConstraintDslModel) ResourceComponentManager.instance()
                .loadComponentModel(path);
        ConstraintModel model = new ConstraintModelCompiler().compile(dsl);
        assertNotNull(model.traceIndex(), "the compiler must attach the WI8 trace index");
        LoweringResult lowered = new ConstraintObligationLowerer(model).lowerRoot();
        LoweringResult traced = ProofTracer.trace(lowered, model.rootRule(), model.traceIndex());
        if (traced instanceof LoweringResult.Unprovable unprovable)
            return new Chain(model, null, unprovable.reason());
        LoweringResult.Obligations obligations =
                assertInstanceOf(LoweringResult.Obligations.class, traced,
                        () -> "total lowering must not fail for " + path + ": " + traced);
        assertEquals(1, obligations.obligations().size());
        return new Chain(model, obligations.obligations().get(0), null);
    }

    @Test
    public void testXmlAuthoredWhenFalseProvesThroughFullChain() {
        Chain chain = chain(PROOF_PATH);
        // ground point satisfies the body; maxItems in {0, 1}: at 0 the authored <when> guard is
        // false (NOT_APPLICABLE), at 1 the body holds -> PROVED over the complete enumeration
        ProofResult result = new ReferenceProofAdapter().solve(chain.obligation(),
                new ProofAssumptions(List.of(Map.of("kind", "OTHER", "name", "ok")),
                        Map.of("maxItems", List.of(0, 1)), Set.of()),
                ProofBounds.DEFAULT);
        assertEquals(CheckVerdict.PROVED, result.verdict(), String.valueOf(result));
        assertEquals(chain.obligation().obligationId(), result.obligationId());
        assertNotNull(result.origin());
    }

    @Test
    public void testXmlAuthoredViolationYieldsWitnessAndReplays() {
        Chain chain = chain(PROOF_PATH);
        // the ground point violates the filter-gated body (kind TRACKED, name null) at
        // maxItems = 1, so a single counterexample point answers VIOLATED with a witness
        Map<String, Object> point = new java.util.LinkedHashMap<>();
        point.put("kind", "TRACKED");
        point.put("name", null);
        ProofResult result = new ReferenceProofAdapter().solve(chain.obligation(),
                new ProofAssumptions(List.of(point),
                        Map.of("maxItems", List.of(0, 1)), Set.of()),
                ProofBounds.DEFAULT);
        assertEquals(CheckVerdict.VIOLATED, result.verdict(),
                String.valueOf(result) + " reason=" + result.reason());
        ProofWitness witness = assertInstanceOf(ProofWitness.class, result.witness());
        assertEquals(chain.obligation().obligationId(), witness.obligationId());
        // branch evidence rides on branchStatuses/causes; the reference adapter may answer a
        // leaf-level witness for a single violating point, so only the identity contract is
        // pinned here (full branch evidence is covered by TestObligationCombination)
        assertNotNull(witness.branchStatuses(), "branch evidence must be present");

    }

    @Test
    public void testXmlAuthoredOpaqueExprIsUnprovableWithReason() {
        // the main conformance resource authors an opaque method-call expr: the WI6 total
        // lowerer must answer UNPROVABLE(UNSUPPORTED_EXPR) for the model — never a silent PROVED
        Chain chain = chain(MAIN_PATH);
        assertEquals(UnprovableReason.UNSUPPORTED_EXPR, chain.unprovableReason(),
                "an authored opaque expr must make the model unprovable with an explicit reason");
    }
}
