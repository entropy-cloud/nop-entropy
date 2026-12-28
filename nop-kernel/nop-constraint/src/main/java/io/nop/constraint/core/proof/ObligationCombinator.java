/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import java.util.List;

/**
 * Four-valued combination table for obligation trees, row-for-row identical to the engine's
 * composition table (design {@code ai-dev/design/nop-constraint/02-model-semantics.md} section
 * 5.2; reference implementation {@code io.nop.constraint.core.engine.RuleEvaluator}).
 *
 * <p>This is a parallel table pinned by row-level tests in the style of
 * {@code io.nop.constraint.core.engine.TestCombinationTable}; no engine internals are imported.
 * The WI3 evaluator interleaves combination with engine state (package-private, EngineState
 * coupled), so direct reuse is not feasible; semantic equality is enforced by the mirrored tests
 * (plan decision, recorded in the WI6 plan).</p>
 *
 * <p>Sound short-circuits: any violated child of an {@code AllOf}, any satisfied child of an
 * {@code AnyOf}, and two or more satisfied children of an {@code ExactlyOne} decide the composite.
 * Composite violations of {@code AnyOf}/{@code ExactlyOne} require a common witness via the
 * {@link WitnessProvider} seam; without one the result is
 * {@code UNPROVABLE(COMMON_WITNESS_UNAVAILABLE)} &mdash; never a fabricated violation.</p>
 *
 * <p>{@code UNPROVABLE} child values normalize to UNKNOWN for combination (a proof failure is not
 * a truth value) but never to satisfied/violated.</p>
 */
public final class ObligationCombinator {

    private ObligationCombinator() {
    }

    /**
     * {@code AllOf}: any violated child wins; otherwise any unknown; otherwise all
     * not-applicable (non-empty); otherwise satisfied. The empty AllOf is satisfied.
     */
    public static PointwiseResult combineAllOf(List<PointwiseResult> children) {
        boolean sawUnknown = false;
        int notApplicable = 0;
        for (PointwiseResult child : children) {
            if (child instanceof PointwiseResult.Violated)
                return child;
            if (child instanceof PointwiseResult.UnprovablePoint || child instanceof PointwiseResult.Unknown)
                sawUnknown = true;
            if (child instanceof PointwiseResult.NotApplicable)
                notApplicable++;
        }
        if (sawUnknown)
            return PointwiseResult.Unknown.INSTANCE;
        if (!children.isEmpty() && notApplicable == children.size())
            return PointwiseResult.NotApplicable.INSTANCE;
        return PointwiseResult.Satisfied.INSTANCE;
    }

    /**
     * {@code AnyOf}: any satisfied child wins; otherwise any unknown; otherwise all
     * not-applicable (non-empty); otherwise violated &mdash; a composite violation needs a common
     * witness, so without one the result is {@code UNPROVABLE(COMMON_WITNESS_UNAVAILABLE)}. The
     * empty AnyOf is violated.
     */
    public static PointwiseResult combineAnyOf(List<PointwiseResult> children,
                                               WitnessProvider witnesses) {
        boolean sawUnknown = false;
        int notApplicable = 0;
        for (PointwiseResult child : children) {
            if (child instanceof PointwiseResult.Satisfied)
                return child;
            if (child instanceof PointwiseResult.UnprovablePoint || child instanceof PointwiseResult.Unknown)
                sawUnknown = true;
            if (child instanceof PointwiseResult.NotApplicable)
                notApplicable++;
        }
        if (sawUnknown)
            return PointwiseResult.Unknown.INSTANCE;
        if (!children.isEmpty() && notApplicable == children.size())
            return PointwiseResult.NotApplicable.INSTANCE;
        return compositeViolation(children, witnesses);
    }

    /**
     * {@code ExactlyOne}: more than one satisfied child is violated; exactly one satisfied with no
     * unknown is satisfied; exactly one satisfied with unknown is unknown; zero satisfied with
     * unknown is unknown; zero satisfied with all not-applicable is not-applicable; otherwise
     * violated &mdash; via the common-witness seam for the composite cases.
     */
    public static PointwiseResult combineExactlyOne(List<PointwiseResult> children,
                                                    WitnessProvider witnesses) {
        int satisfied = 0;
        int unknown = 0;
        int notApplicable = 0;
        for (PointwiseResult child : children) {
            if (child instanceof PointwiseResult.Satisfied) {
                satisfied++;
            } else if (child instanceof PointwiseResult.Violated) {
                // violated branches do not count as satisfied
            } else if (child instanceof PointwiseResult.UnprovablePoint
                    || child instanceof PointwiseResult.Unknown) {
                unknown++;
            } else {
                notApplicable++;
            }
        }
        if (satisfied > 1)
            return compositeViolation(children, witnesses);
        if (satisfied == 1)
            return unknown > 0 ? PointwiseResult.Unknown.INSTANCE : PointwiseResult.Satisfied.INSTANCE;
        if (unknown > 0)
            return PointwiseResult.Unknown.INSTANCE;
        if (!children.isEmpty() && notApplicable == children.size())
            return PointwiseResult.NotApplicable.INSTANCE;
        return compositeViolation(children, witnesses);
    }

    /**
     * {@code Not} over a pure predicate: satisfied and violated flip, unknown and
     * not-applicable pass through, unprovable stays unprovable (never a truth value).
     */
    public static PointwiseResult combineNot(PointwiseResult child) {
        if (child instanceof PointwiseResult.Satisfied)
            return PointwiseResult.Violated.INSTANCE;
        if (child instanceof PointwiseResult.Violated)
            return PointwiseResult.Satisfied.INSTANCE;
        return child;
    }

    /**
     * {@code When}: guard violated (false) is not-applicable, guard unknown/unprovable is unknown,
     * guard satisfied (true) is the body result. A not-applicable guard carries no truth, so it
     * is unknown (never silently satisfied).
     */
    public static PointwiseResult combineWhen(PointwiseResult guard, PointwiseResult body) {
        if (guard instanceof PointwiseResult.Satisfied)
            return body;
        if (guard instanceof PointwiseResult.Violated)
            return PointwiseResult.NotApplicable.INSTANCE;
        return PointwiseResult.Unknown.INSTANCE;
    }

    /**
     * {@code Cases}: more than one true guard is violated; otherwise any unknown guard is
     * unknown; otherwise the matched branch body runs; otherwise the else body; otherwise (no
     * else) violated.
     *
     * @param guardResults pointwise results of the guards
     * @param matchedBody  result of the single matched branch body, null when no guard is true
     * @param elseResult   result of the else body, null when the cases have no else branch
     */
    public static PointwiseResult combineCases(List<PointwiseResult> guardResults,
                                               PointwiseResult matchedBody, PointwiseResult elseResult) {
        int trueGuards = 0;
        boolean sawUnknown = false;
        for (PointwiseResult guard : guardResults) {
            if (guard instanceof PointwiseResult.Satisfied) {
                trueGuards++;
            } else if (guard instanceof PointwiseResult.UnprovablePoint
                    || guard instanceof PointwiseResult.Unknown) {
                sawUnknown = true;
            }
        }
        if (trueGuards > 1)
            return PointwiseResult.Violated.INSTANCE;
        if (sawUnknown)
            return PointwiseResult.Unknown.INSTANCE;
        if (matchedBody != null)
            return matchedBody;
        if (elseResult != null)
            return elseResult;
        return PointwiseResult.Violated.INSTANCE;
    }

    /**
     * Rule-level universal ({@code ForEach}/{@code RuleForAll}): missing/null selection is
     * not-applicable; empty selection is satisfied; element results combine like AllOf.
     */
    public static PointwiseResult combineRuleForAll(Selection selection,
                                                    List<PointwiseResult> elementResults) {
        if (selection.status() != null && selection.status().isAbsentCollection())
            return PointwiseResult.NotApplicable.INSTANCE;
        if (selection.status() == SelectionStatus.EMPTY || elementResults.isEmpty())
            return PointwiseResult.Satisfied.INSTANCE;
        return combineAllOf(elementResults);
    }

    /**
     * Boolean quantifiers: missing/null selection is the {@code UNPROVABLE(MISSING_DOMAIN)} path
     * (incomplete domain, never vacuous truth); empty selection is vacuous per kind
     * (ALL satisfied, ANY violated, NONE satisfied); non-empty selections combine per kind.
     */
    public static PointwiseResult combineQuantifier(Selection selection, QuantifierPosition kind,
                                                    WitnessProvider witnesses,
                                                    List<PointwiseResult> elementResults) {
        if (selection.status() != null && selection.status().isAbsentCollection())
            return new PointwiseResult.UnprovablePoint(UnprovableReason.MISSING_DOMAIN);
        if (selection.status() == SelectionStatus.EMPTY || elementResults.isEmpty()) {
            return switch (kind) {
                case FOR_ALL -> PointwiseResult.Satisfied.INSTANCE;
                case EXISTS -> PointwiseResult.Violated.INSTANCE;
                case NONE -> PointwiseResult.Satisfied.INSTANCE;
            };
        }
        return switch (kind) {
            case FOR_ALL -> combineAllOf(elementResults);
            case EXISTS -> combineAnyOf(elementResults, witnesses);
            case NONE -> combineNone(elementResults);
        };
    }

    /**
     * Position of a quantifier obligation: the boolean {@code ALL}/{@code ANY}/{@code NONE}
     * kinds of the canonical quantifier.
     */
    public enum QuantifierPosition {
        FOR_ALL, EXISTS, NONE
    }

    /**
     * {@code NONE} over elements: any satisfied element refutes the quantifier, any unknown is
     * unknown, otherwise satisfied.
     */
    public static PointwiseResult combineNone(List<PointwiseResult> elementResults) {
        boolean sawUnknown = false;
        for (PointwiseResult element : elementResults) {
            if (element instanceof PointwiseResult.Satisfied)
                return PointwiseResult.Violated.INSTANCE;
            if (element instanceof PointwiseResult.UnprovablePoint
                    || element instanceof PointwiseResult.Unknown)
                sawUnknown = true;
        }
        if (sawUnknown)
            return PointwiseResult.Unknown.INSTANCE;
        return PointwiseResult.Satisfied.INSTANCE;
    }

    private static PointwiseResult compositeViolation(List<PointwiseResult> branches,
                                                      WitnessProvider witnesses) {
        Object witness = witnesses.commonWitness(branches);
        if (witness == null)
            return new PointwiseResult.UnprovablePoint(UnprovableReason.COMMON_WITNESS_UNAVAILABLE);
        return new PointwiseResult.Violated(witness);
    }
}
