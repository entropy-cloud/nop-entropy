/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import io.nop.constraint.model.RuleResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI8 skeletons: {@link CheckVerdict} values, {@link ProofResult} field positions and defensive
 * copies, and the {@link BranchStatus} record shape (witness slot typed, null until WI7).
 */
public class TestProofResultSkeleton {

    @Test
    public void testCheckVerdictValues() {
        assertEquals(3, CheckVerdict.values().length);
        assertEquals(CheckVerdict.PROVED, CheckVerdict.valueOf("PROVED"));
        assertEquals(CheckVerdict.VIOLATED, CheckVerdict.valueOf("VIOLATED"));
        assertEquals(CheckVerdict.UNPROVABLE, CheckVerdict.valueOf("UNPROVABLE"));
    }

    @Test
    public void testProofResultFieldShapeAndDefensiveCopies() {
        Origin origin = Origin.of(OriginRole.RULE, "root");
        List<BranchStatus> branches = new ArrayList<>();
        branches.add(new BranchStatus("root", origin, RuleResult.VIOLATED, null));
        ProofResult result = new ProofResult(CheckVerdict.VIOLATED, null, "ob-1", origin, branches,
                null, null, ProofResult.DEFAULT_ENGINE, ProofResult.DEFAULT_ENGINE_VERSION, null);
        assertEquals(CheckVerdict.VIOLATED, result.verdict());
        assertNullWitness(result);
        assertEquals("ob-1", result.obligationId());
        assertEquals(origin, result.origin());
        assertEquals(1, result.branchStatuses().size());
        assertTrue(result.assumptions().isEmpty());
        assertTrue(result.bounds().isEmpty());
        assertEquals(ProofResult.DEFAULT_ENGINE, result.engine());
        assertEquals(ProofResult.DEFAULT_ENGINE_VERSION, result.engineVersion());
        // defensive copies: mutating the input does not change the result
        branches.clear();
        assertEquals(1, result.branchStatuses().size());
        assertThrows(UnsupportedOperationException.class,
                () -> result.branchStatuses().add(new BranchStatus("x", origin, RuleResult.UNKNOWN,
                        null)));
    }

    private static void assertNullWitness(ProofResult result) {
        // witness stays null until WI7 constructs witnesses
        org.junit.jupiter.api.Assertions.assertNull(result.witness());
    }

    @Test
    public void testBranchStatusShape() {
        Origin origin = Origin.of(OriginRole.RULE, "root.anyOf[0]");
        BranchStatus status = new BranchStatus("root.anyOf[0]", origin, RuleResult.SATISFIED, null);
        assertEquals("root.anyOf[0]", status.obligationId());
        assertEquals(origin, status.origin());
        assertEquals(RuleResult.SATISFIED, status.result());
        assertEquals(null, status.witness());
        // result is mandatory
        assertThrows(IllegalArgumentException.class,
                () -> new BranchStatus("x", origin, null, null));
    }

    @Test
    public void testOriginChainNavigation() {
        Origin definition = Origin.of(OriginRole.REF_DEFINITION, "set:s");
        Origin use = new Origin(OriginRole.REF_USE, null, "root", definition);
        // parent chain navigation: root(), chain(), hasRole()
        assertEquals(definition, use.root());
        assertEquals(java.util.List.of(use, definition), use.chain());
        assertTrue(use.hasRole(OriginRole.REF_USE));
        assertTrue(use.hasRole(OriginRole.REF_DEFINITION));
        org.junit.jupiter.api.Assertions.assertFalse(use.hasRole(OriginRole.GUARD));
    }
}
