/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import io.nop.constraint.model.BoolExpr;
import io.nop.constraint.model.CompareOp;
import io.nop.constraint.model.PresencePolicy;
import io.nop.constraint.model.SortComparator;
import io.nop.constraint.model.SortDirection;
import io.nop.constraint.model.SortNullPolicy;
import io.nop.constraint.model.TypeRef;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.nop.constraint.model.ConstraintModelBuilder.boolLit;
import static io.nop.constraint.model.ConstraintModelBuilder.compare;
import static io.nop.constraint.model.ConstraintModelBuilder.lit;
import static io.nop.constraint.model.ConstraintModelBuilder.valVar;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI7 Phase 1: per-atom positive/negative solving of {@link ReferenceProofAdapter} on a concrete
 * ground value with field assertions on the produced {@link ProofResult}/{@link ProofWitness}.
 */
public class TestReferenceAtomSolving {

    private final ReferenceProofAdapter adapter = new ReferenceProofAdapter();

    private ProofResult solve(ConstraintObligation obligation, Object value) {
        return adapter.solve(obligation, ProofAssumptions.ofGroundDomain(List.of(value)),
                ProofBounds.DEFAULT);
    }

    private void assertProved(ConstraintObligation obligation, Object value) {
        ProofResult result = solve(obligation, value);
        assertEquals(CheckVerdict.PROVED, result.verdict(), obligation.toString());
        assertNull(result.witness());
        assertNull(result.reason());
    }

    private ProofWitness assertViolated(ConstraintObligation obligation, Object value) {
        ProofResult result = solve(obligation, value);
        assertEquals(CheckVerdict.VIOLATED, result.verdict(), obligation.toString());
        ProofWitness witness = assertInstanceOf(ProofWitness.class, result.witness(),
                obligation.toString());
        assertEquals(value, witness.groundValue(), obligation.toString());
        return witness;
    }

    private final Map<String, Object> value = ProofAdapterTestSupport.mapValue(
            "name", "a", "count", 3, "items", List.of("x", "y", "x"));

    @Test
    public void testPresentPolicies() {
        assertProved(new ConstraintObligation.Present("name", PresencePolicy.EXISTS), value);
        assertProved(new ConstraintObligation.Present("name", PresencePolicy.NOT_NULL), value);
        assertProved(new ConstraintObligation.Present("name", PresencePolicy.NOT_BLANK), value);
        assertViolated(new ConstraintObligation.Present("missing", PresencePolicy.EXISTS), value);
        // engine NOT_EMPTY semantics: scalars follow NOT_NULL (no measurable size -> not empty)
        assertProved(new ConstraintObligation.Present("name", PresencePolicy.NOT_EMPTY), value);
    }

    @Test
    public void testAbsent() {
        assertProved(new ConstraintObligation.Absent("missing"), value);
        ProofWitness witness = assertViolated(new ConstraintObligation.Absent("name"), value);
        assertEquals("$this", witness.dataPath().value());
    }

    @Test
    public void testNotNull() {
        assertProved(new ConstraintObligation.NotNull("name"), value);
        assertViolated(new ConstraintObligation.NotNull("missing"), value);
    }

    @Test
    public void testAnyPresent() {
        assertProved(new ConstraintObligation.AnyPresent(List.of("missing", "name")), value);
        assertViolated(new ConstraintObligation.AnyPresent(List.of("missing", "absent")), value);
    }

    @Test
    public void testEq() {
        assertProved(new ConstraintObligation.Eq(new ValueCarrier.PathValue("name"),
                new ValueCarrier.LiteralValue("a")), value);
        ProofWitness witness = assertViolated(new ConstraintObligation.Eq(
                new ValueCarrier.PathValue("name"), new ValueCarrier.LiteralValue("b")), value);
        assertEquals("$this", witness.dataPath().value());
    }

    @Test
    public void testArithEqPrecisionAndTolerance() {
        assertProved(new ConstraintObligation.ArithEq(new ValueCarrier.PathValue("count"),
                new ValueCarrier.LiteralValue(3), null, null, null), value);
        // 3 vs 5 within tolerance 2
        assertProved(new ConstraintObligation.ArithEq(new ValueCarrier.PathValue("count"),
                new ValueCarrier.LiteralValue(5), null, null, new ValueCarrier.LiteralValue(2)),
                value);
        assertViolated(new ConstraintObligation.ArithEq(new ValueCarrier.PathValue("count"),
                new ValueCarrier.LiteralValue(4), null, null, null), value);
    }

    @Test
    public void testIn() {
        assertProved(new ConstraintObligation.In("count", List.of(
                new ValueCarrier.LiteralValue(1), new ValueCarrier.LiteralValue(3))), value);
        assertViolated(new ConstraintObligation.In("count", List.of(
                new ValueCarrier.LiteralValue(4))), value);
    }

    @Test
    public void testTypeOf() {
        assertProved(new ConstraintObligation.TypeOf("name", TypeRef.of("string")), value);
        assertProved(new ConstraintObligation.TypeOf("count", TypeRef.DYNAMIC), value);
        assertViolated(new ConstraintObligation.TypeOf("name", TypeRef.of("int")), value);
    }

    @Test
    public void testSize() {
        assertProved(new ConstraintObligation.Size("items", 1, 5), value);
        assertProved(new ConstraintObligation.Size("items", 3, 3), value);
        assertViolated(new ConstraintObligation.Size("items", 5, 10), value);
        // a missing collection is NOT_APPLICABLE, which a proved goal accepts
        assertProved(new ConstraintObligation.Size("missing", 1, 2), value);
    }

    @Test
    public void testUnique() {
        assertProved(new ConstraintObligation.Unique("name", null, true,
                io.nop.constraint.model.KeyMissingPolicy.IGNORE,
                io.nop.constraint.model.KeyEquivalence.VALUE), value);
        assertViolated(new ConstraintObligation.Unique("items", null, true,
                io.nop.constraint.model.KeyMissingPolicy.IGNORE,
                io.nop.constraint.model.KeyEquivalence.VALUE), value);
    }

    @Test
    public void testSorted() {
        Map<String, Object> ordered = ProofAdapterTestSupport.mapValue("nums", List.of(1, 2, 3));
        Map<String, Object> unordered = ProofAdapterTestSupport.mapValue("nums", List.of(2, 1));
        assertProved(new ConstraintObligation.Sorted("nums", SortComparator.NATURAL,
                SortDirection.ASC, SortNullPolicy.IGNORE), ordered);
        assertViolated(new ConstraintObligation.Sorted("nums", SortComparator.NATURAL,
                SortDirection.ASC, SortNullPolicy.IGNORE), unordered);
        assertProved(new ConstraintObligation.Sorted("nums", SortComparator.NATURAL,
                SortDirection.DESC, SortNullPolicy.IGNORE), unordered);
    }

    @Test
    public void testDistinct() {
        Map<String, Object> distinct = ProofAdapterTestSupport.mapValue("nums", List.of(1, 2, 3));
        Map<String, Object> duplicated = ProofAdapterTestSupport.mapValue("nums", List.of(1, 1));
        assertProved(new ConstraintObligation.Distinct("nums"), distinct);
        assertViolated(new ConstraintObligation.Distinct("nums"), duplicated);
    }

    @Test
    public void testInvariant() {
        BoolExpr holds = compare(CompareOp.EQ, lit(1), lit(1));
        BoolExpr fails = compare(CompareOp.EQ, lit(1), lit(2));
        assertProved(new ConstraintObligation.Invariant(holds), value);
        assertViolated(new ConstraintObligation.Invariant(fails), value);
        // invariant over a resolved variable: params participate through the assignment
        BoolExpr varCheck = compare(CompareOp.EQ, valVar("p"), lit(1));
        ProofResult proved = adapter.solve(new ConstraintObligation.Invariant(varCheck),
                new ProofAssumptions(List.of(ProofAdapterTestSupport.mapValue()),
                        Map.of("p", List.of(1)), Set.of()),
                ProofBounds.DEFAULT);
        assertEquals(CheckVerdict.PROVED, proved.verdict());
    }

    @Test
    public void testFactAssumption() {
        ConstraintObligation.Fact fact = new ConstraintObligation.Fact("f", List.of());
        ProofResult assumed = adapter.solve(fact,
                new ProofAssumptions(List.of(ProofAdapterTestSupport.mapValue()), Map.of(),
                        Set.of("f")),
                ProofBounds.DEFAULT);
        assertEquals(CheckVerdict.PROVED, assumed.verdict());
        ProofResult unassumed = solve(fact, value);
        assertEquals(CheckVerdict.UNPROVABLE, unassumed.verdict());
        assertEquals(UnprovableReason.MISSING_FACT, unassumed.reason());
    }

    @Test
    public void testInvariantUnknownExpressionIsExplicitlyUnprovable() {
        // an opaque boolean expression is never silently true or false
        BoolExpr opaque = io.nop.constraint.model.ConstraintModelBuilder.opaqueBool("1 == 1",
                TypeRef.of("boolean"));
        ProofResult result = solve(new ConstraintObligation.Invariant(opaque), value);
        assertEquals(CheckVerdict.UNPROVABLE, result.verdict());
        assertEquals(UnprovableReason.UNSUPPORTED_EXPR, result.reason());
    }

    @Test
    public void testWitnessCarriesAssignment() {
        ProofResult result = adapter.solve(new ConstraintObligation.Eq(
                new ValueCarrier.VarValue("p"), new ValueCarrier.LiteralValue(2)),
                new ProofAssumptions(List.of(ProofAdapterTestSupport.mapValue()),
                        Map.of("p", List.of(1)), Set.of()),
                ProofBounds.DEFAULT);
        assertEquals(CheckVerdict.VIOLATED, result.verdict());
        ProofWitness witness = assertInstanceOf(ProofWitness.class, result.witness());
        // the assignment captured by the witness is the complete point assignment
        assertEquals(1, witness.assignment().get("p"));
    }
}
