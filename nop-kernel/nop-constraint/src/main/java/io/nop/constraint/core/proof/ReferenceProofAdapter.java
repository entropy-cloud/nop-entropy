/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import io.nop.constraint.core.spi.IPropertyResolver;
import io.nop.constraint.core.spi.plain.PlainObjectPropertyResolver;
import io.nop.constraint.model.AggregateKind;
import io.nop.constraint.model.ArithOp;
import io.nop.constraint.model.BoolExpr;
import io.nop.constraint.model.CompareOp;
import io.nop.constraint.model.DataPath;
import io.nop.constraint.model.KeyEquivalence;
import io.nop.constraint.model.KeyMissingPolicy;
import io.nop.constraint.model.PathSegment;
import io.nop.constraint.model.PresencePolicy;
import io.nop.constraint.model.RuleResult;
import io.nop.constraint.model.SortComparator;
import io.nop.constraint.model.SortDirection;
import io.nop.constraint.model.SortNullPolicy;
import io.nop.constraint.model.TypeRef;
import io.nop.constraint.model.ValueExpr;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/**
 * The v1 reference implementation of {@link ConstraintProofAdapter} (design
 * {@code ai-dev/design/nop-constraint/05-proof-and-traceability.md} sections 4, 5 and 8).
 *
 * <p>Semantics:</p>
 * <ul>
 *   <li>The proof goal is {@code forall p, x}. The {@code x} dimension comes from the finite
 *       enumerated {@code groundDomain} in the assumptions; the {@code p} dimension from the
 *       finite enumerated {@code paramDomains} of every parameter the obligation references. A
 *       missing ground domain answers {@code UNPROVABLE(MISSING_DOMAIN)}; a referenced parameter
 *       without an enumerated domain answers {@code UNPROVABLE(MISSING_PARAM)}; an enumeration
 *       beyond the bounds answers {@code UNPROVABLE(BOUND_EXCEEDED)}. {@code PROVED} is answered
 *       only after a complete enumeration whose every point is {@code SATISFIED} or
 *       {@code NOT_APPLICABLE} (completeness=true by construction); partial search paths answer
 *       only {@code VIOLATED}/{@code UNPROVABLE}. A single provided parameter value is never
 *       treated as a proof of a universally quantified parameter.</li>
 *   <li>Atoms (presence, comparison, arithmetic equality, membership, type, collection checks,
 *       invariants) are evaluated pointwise against the concrete ground value through the property
 *       resolver (plain objects by default); value carriers (literals, variables, paths,
 *       arithmetic, lists, select comprehensions) are evaluated in the adapter's own closure.</li>
 *   <li>{@code Invariant} obligations evaluate the canonical {@link BoolExpr} with the adapter's
 *       own closed interpreter (the engine's {@code ExprEvaluator} is package-private and not
 *       reachable from this package); quantifier, aggregate-compare, fact-boolean and opaque
 *       boolean nodes are answered {@code UNPROVABLE(UNSUPPORTED_CONSTRUCT)},
 *       {@code (MISSING_FACT)} or {@code (UNSUPPORTED_EXPR)} &mdash; never silently treated as
 *       true or false. This is the documented policy for the inaccessible engine expression
 *       path.</li>
 *   <li>Composites ({@code And}/{@code Or}/{@code ExactlyOne}/{@code Not}/{@code When}/
 *       {@code Cases}/quantifiers/{@code ForEach}) are combined through the WI6
 *       {@link ObligationCombinator} with a closure-backed {@link WitnessProvider}: a composite
 *       violation yields one common {@link ProofWitness} built on the SAME complete assignment
 *       (params plus element variables) at the violating point; independently built branch
 *       witnesses are never stitched.</li>
 *   <li>A top-level {@code And} is split: each part is routed to the adapter returned by the part
 *       router (this adapter by default), so capability-partitioned adapter sets solve different
 *       parts of the same conjunction.</li>
 * </ul>
 *
 * <p>The adapter consumes only the proof IR and the property resolver; it never reads XML,
 * filter beans or QueryBeans.</p>
 */
public final class ReferenceProofAdapter implements ConstraintProofAdapter {

    private static final Set<Class<? extends ConstraintObligation>> SUPPORTED = Set.of(
            ConstraintObligation.And.class, ConstraintObligation.Or.class,
            ConstraintObligation.Not.class, ConstraintObligation.ExactlyOne.class,
            ConstraintObligation.When.class, ConstraintObligation.Cases.class,
            ConstraintObligation.RuleForAll.class, ConstraintObligation.QuantifierForAll.class,
            ConstraintObligation.QuantifierExists.class, ConstraintObligation.Let.class,
            ConstraintObligation.Focus.class, ConstraintObligation.Present.class,
            ConstraintObligation.Absent.class, ConstraintObligation.AnyPresent.class,
            ConstraintObligation.NotNull.class, ConstraintObligation.TypeOf.class,
            ConstraintObligation.In.class, ConstraintObligation.Eq.class,
            ConstraintObligation.ArithEq.class, ConstraintObligation.Size.class,
            ConstraintObligation.Unique.class, ConstraintObligation.Sorted.class,
            ConstraintObligation.Distinct.class, ConstraintObligation.Invariant.class,
            ConstraintObligation.Fact.class);

    /** Marker for null keys in uniqueness sets (identity-distinct from any real value). */
    private static final Object NULL_KEY = new Object() {
        @Override
        public String toString() {
            return "NULL";
        }
    };

    private final IPropertyResolver resolver;
    private final Function<ConstraintObligation, ConstraintProofAdapter> partRouter;

    public ReferenceProofAdapter() {
        this(PlainObjectPropertyResolver.instance());
    }

    public ReferenceProofAdapter(IPropertyResolver resolver) {
        this(resolver, null);
    }

    /**
     * @param partRouter routes each top-level {@code And} part to the adapter that solves it
     *                   (null for the default self-routing); used for capability-partitioned
     *                   adapter sets
     */
    public ReferenceProofAdapter(IPropertyResolver resolver,
                                 Function<ConstraintObligation, ConstraintProofAdapter> partRouter) {
        this.resolver = resolver == null ? PlainObjectPropertyResolver.instance() : resolver;
        this.partRouter = partRouter;
    }

    // ----- SPI -----

    @Override
    public Set<Class<? extends ConstraintObligation>> supportedConstructors() {
        return SUPPORTED;
    }

    /** The WI8 trace decorator is non-semantic: capability and evaluation see through it. */
    private static ConstraintObligation unwrap(ConstraintObligation obligation) {
        return obligation instanceof Traced traced ? traced.obligation() : obligation;
    }

    @Override
    public boolean canSolve(ConstraintObligation obligation, ProofAssumptions assumptions) {
        if (obligation == null)
            return false;
        obligation = unwrap(obligation);
        if (obligation instanceof ConstraintObligation.And and) {
            // a top-level conjunction is solved part by part, each through the part router
            for (ConstraintObligation part : and.parts())
                if (!partAdapter(part).canSolve(part, assumptions))
                    return false;
            return true;
        }
        return supportedRecursive(obligation);
    }

    @Override
    public ProofResult solve(ConstraintObligation obligation, ProofAssumptions assumptions,
                             ProofBounds bounds) {
        ProofAssumptions safeAssumptions = assumptions == null ? ProofAssumptions.empty()
                : assumptions;
        ProofBounds safeBounds = bounds == null ? ProofBounds.DEFAULT : bounds;
        String obligationId = obligation.obligationId();
        Origin origin = obligation.origin();
        obligation = unwrap(obligation);
        if (!canSolve(obligation, safeAssumptions))
            return unprovable(obligationId, origin, UnprovableReason.UNSUPPORTED_CONSTRUCT,
                    safeAssumptions, safeBounds);

        Set<String> paramNames = new LinkedHashSet<>();
        collectParamVars(obligation, new HashSet<>(), paramNames);
        if (safeAssumptions.groundDomain() == null || safeAssumptions.groundDomain().isEmpty())
            return unprovable(obligationId, origin, UnprovableReason.MISSING_DOMAIN, safeAssumptions,
                    safeBounds);
        List<Map<String, Object>> paramPoints = enumerateParams(paramNames, safeAssumptions);
        if (paramPoints == null)
            return unprovable(obligationId, origin, UnprovableReason.MISSING_PARAM, safeAssumptions,
                    safeBounds);
        long total = (long) safeAssumptions.groundDomain().size() * paramPoints.size();
        if (total > safeBounds.maxEnumeration())
            return unprovable(obligationId, origin, UnprovableReason.BOUND_EXCEEDED, safeAssumptions,
                    safeBounds);

        for (Object groundValue : safeAssumptions.groundDomain()) {
            for (Map<String, Object> params : paramPoints) {
                if (deadlineExceeded(safeBounds))
                    return unprovable(obligationId, origin, UnprovableReason.TIMEOUT, safeAssumptions,
                            safeBounds);
                EvalPoint point = new EvalPoint(groundValue, groundValue,
                        Collections.unmodifiableMap(new LinkedHashMap<>(params)), "$this");
                PointwiseResult result = evaluate(obligation, point,
                        new EvalContext(obligationId, origin, safeAssumptions,
                                new Budget(safeBounds.maxEnumeration())));
                if (result instanceof PointwiseResult.Violated violated) {
                    Witness witness = violated.witness() instanceof Witness w ? w
                            : witnessAt(new EvalContext(obligationId, origin, safeAssumptions,
                                    new Budget(1)), point);
                    return new ProofResult(CheckVerdict.VIOLATED, witness,
                            obligationId, origin, List.of(),
                            safeAssumptions.toRecord(), safeBounds.toRecord(),
                            ProofResult.DEFAULT_ENGINE, ProofResult.DEFAULT_ENGINE_VERSION, null);
                }
                if (result instanceof PointwiseResult.UnprovablePoint unprovable)
                    return unprovable(obligationId, origin, unprovable.reason(), safeAssumptions, safeBounds);
                if (result instanceof PointwiseResult.Unknown)
                    return unprovable(obligationId, origin, UnprovableReason.ENGINE_ERROR, safeAssumptions,
                            safeBounds);
                // Satisfied and NotApplicable points advance the completeness enumeration
            }
        }
        return new ProofResult(CheckVerdict.PROVED, null, obligationId, origin, List.of(),
                safeAssumptions.toRecord(), safeBounds.toRecord(), ProofResult.DEFAULT_ENGINE,
                ProofResult.DEFAULT_ENGINE_VERSION, null);
    }

    private ConstraintProofAdapter partAdapter(ConstraintObligation part) {
        return partRouter == null ? this : partRouter.apply(part);
    }

    private boolean supportedRecursive(ConstraintObligation obligation) {
        obligation = unwrap(obligation);
        if (!SUPPORTED.contains(obligation.getClass()))
            return false;
        for (ConstraintObligation child : children(obligation))
            if (!supportedRecursive(child))
                return false;
        return true;
    }

    private List<ConstraintObligation> children(ConstraintObligation obligation) {
        obligation = unwrap(obligation);
        if (obligation instanceof ConstraintObligation.And node)
            return node.parts();
        if (obligation instanceof ConstraintObligation.Or node)
            return node.parts();
        if (obligation instanceof ConstraintObligation.ExactlyOne node)
            return node.parts();
        if (obligation instanceof ConstraintObligation.Not node)
            return List.of(node.part());
        if (obligation instanceof ConstraintObligation.When node)
            return List.of(node.guard(), node.body());
        if (obligation instanceof ConstraintObligation.Cases node) {
            List<ConstraintObligation> nested = new ArrayList<>();
            for (ConstraintObligation.Cases.GuardedObligation branch : node.branches()) {
                nested.add(branch.guard());
                nested.add(branch.body());
            }
            if (node.elseBody() != null)
                nested.add(node.elseBody());
            return nested;
        }
        if (obligation instanceof ConstraintObligation.RuleForAll node)
            return List.of(node.body());
        if (obligation instanceof ConstraintObligation.QuantifierForAll node)
            return List.of(node.body());
        if (obligation instanceof ConstraintObligation.QuantifierExists node)
            return List.of(node.body());
        if (obligation instanceof ConstraintObligation.Let node)
            return List.of(node.body());
        if (obligation instanceof ConstraintObligation.Focus node)
            return List.of(node.body());
        return List.of();
    }

    /** Embedded obligation carriers (select comprehensions) participate in capability decisions. */
    private void collectCarrierObligations(ValueCarrier carrier, List<ConstraintObligation> into) {
        if (carrier instanceof ValueCarrier.ArithValue node) {
            collectCarrierObligations(node.left(), into);
            collectCarrierObligations(node.right(), into);
        } else if (carrier instanceof ValueCarrier.ListValue node) {
            for (ValueCarrier item : node.items())
                collectCarrierObligations(item, into);
        } else if (carrier instanceof ValueCarrier.ObligationValue node) {
            into.add(node.obligation());
            into.addAll(children(node.obligation()));
        }
    }

    private boolean deadlineExceeded(ProofBounds bounds) {
        return bounds.deadlineMillis() > 0 && System.currentTimeMillis() > bounds.deadlineMillis();
    }

    private ProofResult unprovable(String obligationId, Origin origin, UnprovableReason reason,
                                   ProofAssumptions assumptions, ProofBounds bounds) {
        return new ProofResult(CheckVerdict.UNPROVABLE, null, obligationId, origin, List.of(),
                assumptions.toRecord(), bounds.toRecord(), ProofResult.DEFAULT_ENGINE,
                ProofResult.DEFAULT_ENGINE_VERSION, reason);
    }

    private List<Map<String, Object>> enumerateParams(Set<String> paramNames,
                                                      ProofAssumptions assumptions) {
        List<Map<String, Object>> points = new ArrayList<>();
        points.add(new LinkedHashMap<>());
        for (String name : paramNames) {
            List<Object> domain = assumptions.paramDomains().get(name);
            if (domain == null || domain.isEmpty())
                return null;
            List<Map<String, Object>> next = new ArrayList<>();
            for (Map<String, Object> point : points) {
                for (Object value : domain) {
                    Map<String, Object> extended = new LinkedHashMap<>(point);
                    extended.put(name, value);
                    next.add(extended);
                }
            }
            points = next;
        }
        return points;
    }

    // ----- free parameter collection (the forall-p dimension) -----

    private void collectParamVars(ConstraintObligation obligation, Set<String> bound,
                                  Set<String> into) {
        obligation = unwrap(obligation);
        if (obligation instanceof ConstraintObligation.And node)
            node.parts().forEach(part -> collectParamVars(part, bound, into));
        else if (obligation instanceof ConstraintObligation.Or node)
            node.parts().forEach(part -> collectParamVars(part, bound, into));
        else if (obligation instanceof ConstraintObligation.ExactlyOne node)
            node.parts().forEach(part -> collectParamVars(part, bound, into));
        else if (obligation instanceof ConstraintObligation.Not node)
            collectParamVars(node.part(), bound, into);
        else if (obligation instanceof ConstraintObligation.When node) {
            collectParamVars(node.guard(), bound, into);
            collectParamVars(node.body(), bound, into);
        } else if (obligation instanceof ConstraintObligation.Cases node) {
            for (ConstraintObligation.Cases.GuardedObligation branch : node.branches()) {
                collectParamVars(branch.guard(), bound, into);
                collectParamVars(branch.body(), bound, into);
            }
            if (node.elseBody() != null)
                collectParamVars(node.elseBody(), bound, into);
        } else if (obligation instanceof ConstraintObligation.RuleForAll node) {
            Set<String> innerBound = boundWith(node.elementVar(), bound);
            if (node.indexVar() != null)
                innerBound = boundWith(node.indexVar(), innerBound);
            collectValueVars(node.selection().collection(), bound, into);
            collectParamVars(node.body(), innerBound, into);
        } else if (obligation instanceof ConstraintObligation.QuantifierForAll node) {
            Set<String> innerBound = boundWith(node.elementVar(), bound);
            collectValueVars(node.selection().collection(), bound, into);
            collectParamVars(node.body(), innerBound, into);
        } else if (obligation instanceof ConstraintObligation.QuantifierExists node) {
            Set<String> innerBound = boundWith(node.elementVar(), bound);
            collectValueVars(node.selection().collection(), bound, into);
            collectParamVars(node.body(), innerBound, into);
        } else if (obligation instanceof ConstraintObligation.Let node) {
            collectValueVars(node.value(), bound, into);
            collectParamVars(node.body(), boundWith(node.name(), bound), into);
        } else if (obligation instanceof ConstraintObligation.Focus node) {
            collectParamVars(node.body(), bound, into);
        } else if (obligation instanceof ConstraintObligation.In node) {
            node.values().forEach(value -> collectCarrierVars(value, bound, into));
        } else if (obligation instanceof ConstraintObligation.Eq node) {
            collectCarrierVars(node.left(), bound, into);
            collectCarrierVars(node.right(), bound, into);
        } else if (obligation instanceof ConstraintObligation.ArithEq node) {
            collectCarrierVars(node.left(), bound, into);
            collectCarrierVars(node.right(), bound, into);
            if (node.tolerance() != null)
                collectCarrierVars(node.tolerance(), bound, into);
        } else if (obligation instanceof ConstraintObligation.Unique node) {
            collectValueVars(node.key(), bound, into);
        } else if (obligation instanceof ConstraintObligation.Invariant node) {
            collectBoolVars(node.expr(), bound, into);
        }
        // Fact obligations reference a fact name, not a parameter
    }

    private void collectCarrierVars(ValueCarrier carrier, Set<String> bound, Set<String> into) {
        if (carrier instanceof ValueCarrier.VarValue node) {
            if (!"$this".equals(node.name()) && !"$root".equals(node.name())
                    && !bound.contains(node.name()))
                into.add(node.name());
        } else if (carrier instanceof ValueCarrier.ArithValue node) {
            collectCarrierVars(node.left(), bound, into);
            collectCarrierVars(node.right(), bound, into);
        } else if (carrier instanceof ValueCarrier.ListValue node) {
            node.items().forEach(item -> collectCarrierVars(item, bound, into));
        } else if (carrier instanceof ValueCarrier.ObligationValue node) {
            collectParamVars(node.obligation(), bound, into);
        }
        // LiteralValue and PathValue carry no parameter reference: obligation paths are data
        // paths resolved against the focus/element, never the forall-p dimension
    }

    private void collectValueVars(ValueExpr expr, Set<String> bound, Set<String> into) {
        if (expr instanceof ValueExpr.Var node) {
            if (!"$this".equals(node.name()) && !"$root".equals(node.name())
                    && !bound.contains(node.name()))
                into.add(node.name());
        } else if (expr instanceof ValueExpr.Nav node) {
            collectValueVars(node.target(), bound, into);
        } else if (expr instanceof ValueExpr.Arith node) {
            collectValueVars(node.left(), bound, into);
            collectValueVars(node.right(), bound, into);
        } else if (expr instanceof ValueExpr.Select node) {
            Set<String> innerBound = boundWith(node.elementVar(), bound);
            collectValueVars(node.domain(), bound, into);
            collectValueVars(node.value(), innerBound, into);
            if (node.where() != null)
                collectBoolVars(node.where(), innerBound, into);
        } else if (expr instanceof ValueExpr.Aggregate node) {
            collectValueVars(node.collection(), bound, into);
        } else if (expr instanceof ValueExpr.ListLiteral node) {
            node.items().forEach(item -> collectValueVars(item, bound, into));
        } else if (expr instanceof ValueExpr.FactCall node) {
            node.args().forEach(arg -> collectValueVars(arg, bound, into));
        }
        // Literal, Derived and OpaqueExpr carry no parameter reference
    }

    private void collectBoolVars(BoolExpr expr, Set<String> bound, Set<String> into) {
        if (expr instanceof BoolExpr.Var node) {
            if (!"$this".equals(node.name()) && !"$root".equals(node.name())
                    && !bound.contains(node.name()))
                into.add(node.name());
        } else if (expr instanceof BoolExpr.Nav node) {
            collectValueVars(node.target(), bound, into);
        } else if (expr instanceof BoolExpr.Compare node) {
            collectValueVars(node.left(), bound, into);
            collectValueVars(node.right(), bound, into);
        } else if (expr instanceof BoolExpr.And node) {
            node.terms().forEach(term -> collectBoolVars(term, bound, into));
        } else if (expr instanceof BoolExpr.Or node) {
            node.terms().forEach(term -> collectBoolVars(term, bound, into));
        } else if (expr instanceof BoolExpr.Not node) {
            collectBoolVars(node.operand(), bound, into);
        } else if (expr instanceof BoolExpr.IsPresent node) {
            collectValueVars(node.target(), bound, into);
        } else if (expr instanceof BoolExpr.IsNull node) {
            collectValueVars(node.target(), bound, into);
        } else if (expr instanceof BoolExpr.IsMissing node) {
            collectValueVars(node.target(), bound, into);
        } else if (expr instanceof BoolExpr.TypeOf node) {
            collectValueVars(node.target(), bound, into);
        }
        // Literal, FactBool, Quantifier, AggregateCompare and OpaqueExpr carry no parameter
        // reference reachable by the v1 interpreter (unsupported nodes are rejected at evaluation)
    }

    private Set<String> boundWith(String name, Set<String> bound) {
        Set<String> next = new HashSet<>(bound);
        next.add(name);
        return next;
    }

    // ----- pointwise evaluation -----

    private enum Sentinel {
        MISSING, UNKNOWN
    }

    private record EvalPoint(Object root, Object focus, Map<String, Object> assignment,
                             String focusPath) {

        EvalPoint child(Object newFocus, Map<String, Object> extra, String newPath) {
            Map<String, Object> merged = new LinkedHashMap<>(this.assignment);
            merged.putAll(extra);
            return new EvalPoint(root, newFocus, Collections.unmodifiableMap(merged), newPath);
        }
    }

    private record EvalContext(String obligationId, Origin origin, ProofAssumptions assumptions,
                               Budget budget) {
    }

    /** Mutable enumeration budget; exceeding it is an explicit BOUND_EXCEEDED, never a truncation. */
    private static final class Budget {
        private long remaining;

        Budget(long max) {
            this.remaining = Math.max(1, max);
        }

        boolean consume(long n) {
            if (n > remaining)
                return false;
            remaining -= n;
            return true;
        }
    }

    /** Thrown internally when evaluation reaches a construct the closed interpreter rejects. */
    private static final class UnsupportedSignal extends RuntimeException {
        private final UnprovableReason reason;

        UnsupportedSignal(UnprovableReason reason) {
            super(reason.name());
            this.reason = reason;
        }
    }

    private PointwiseResult evaluate(ConstraintObligation obligation, EvalPoint point,
                                     EvalContext ctx) {
        try {
            return evaluateInner(obligation, point, ctx);
        } catch (UnsupportedSignal signal) {
            return new PointwiseResult.UnprovablePoint(signal.reason);
        }
    }

    private PointwiseResult evaluateInner(ConstraintObligation obligation, EvalPoint point,
                                          EvalContext ctx) {
        if (obligation instanceof Traced traced) {
            // rebind in a frame of its own so the dispatch body sees an effectively-final ctx
            return evaluateDispatch(traced.obligation(),
                    point,
                    new EvalContext(traced.obligationId() != null ? traced.obligationId()
                            : ctx.obligationId(),
                            traced.origin() != null ? traced.origin() : ctx.origin(),
                            ctx.assumptions(), ctx.budget()));
        }
        return evaluateDispatch(obligation, point, ctx);
    }

    private PointwiseResult evaluateDispatch(ConstraintObligation obligation, EvalPoint point,
                                             EvalContext ctx) {
        if (obligation instanceof ConstraintObligation.Present node)
            return presencePoint(node.path(), node.policy(), obligation, point, ctx);
        if (obligation instanceof ConstraintObligation.Absent node)
            return absentPoint(node.path(), obligation, point, ctx);
        if (obligation instanceof ConstraintObligation.AnyPresent node)
            return anyPresentPoint(node.paths(), obligation, point, ctx);
        if (obligation instanceof ConstraintObligation.NotNull node)
            return presencePoint(node.path(), PresencePolicy.NOT_NULL, obligation, point, ctx);
        if (obligation instanceof ConstraintObligation.TypeOf node)
            return typeOfPoint(node, obligation, point, ctx);
        if (obligation instanceof ConstraintObligation.In node)
            return inPoint(node, obligation, point, ctx);
        if (obligation instanceof ConstraintObligation.Eq node)
            return eqPoint(node.left(), node.right(), obligation, point, ctx);
        if (obligation instanceof ConstraintObligation.ArithEq node)
            return arithEqPoint(node, obligation, point, ctx);
        if (obligation instanceof ConstraintObligation.Size node)
            return sizePoint(node, obligation, point, ctx);
        if (obligation instanceof ConstraintObligation.Unique node)
            return uniquePoint(node, obligation, point, ctx);
        if (obligation instanceof ConstraintObligation.Sorted node)
            return sortedPoint(node, obligation, point, ctx);
        if (obligation instanceof ConstraintObligation.Distinct node)
            return distinctPoint(node, obligation, point, ctx);
        if (obligation instanceof ConstraintObligation.Invariant node)
            return invariantPoint(node.expr(), obligation, point, ctx);
        if (obligation instanceof ConstraintObligation.Fact node)
            return factPoint(node, ctx);
        if (obligation instanceof ConstraintObligation.And node)
            return combineChildren(node, node.parts(), point, ctx,
                    ObligationCombinator::combineAllOf);
        if (obligation instanceof ConstraintObligation.Or node)
            return combineChildren(node, node.parts(), point, ctx, results -> ObligationCombinator
                    .combineAnyOf(results, provider(ctx, node, point, node.parts())));
        if (obligation instanceof ConstraintObligation.ExactlyOne node)
            return combineChildren(node, node.parts(), point, ctx, results -> ObligationCombinator
                    .combineExactlyOne(results, provider(ctx, node, point, node.parts())));
        if (obligation instanceof ConstraintObligation.Not node)
            return wrap(ctx, point,
                    ObligationCombinator.combineNot(routedEvaluate(node.part(), point, ctx)));
        if (obligation instanceof ConstraintObligation.When node)
            return wrap(ctx, point, ObligationCombinator.combineWhen(
                    routedEvaluate(node.guard(), point, ctx),
                    routedEvaluate(node.body(), point, ctx)));
        if (obligation instanceof ConstraintObligation.Cases node)
            return casesPoint(node, obligation, point, ctx);
        if (obligation instanceof ConstraintObligation.RuleForAll node)
            return forEachPoint(node, obligation, point, ctx);
        if (obligation instanceof ConstraintObligation.QuantifierForAll node)
            return quantifierPoint(node.selection().collection(), node.elementVar(), node.body(),
                    obligation, point, ctx, ObligationCombinator.QuantifierPosition.FOR_ALL);
        if (obligation instanceof ConstraintObligation.QuantifierExists node)
            return quantifierPoint(node.selection().collection(), node.elementVar(), node.body(),
                    obligation, point, ctx, ObligationCombinator.QuantifierPosition.EXISTS);
        if (obligation instanceof ConstraintObligation.Let node) {
            Object value = evalValue(node.value(), point, ctx);
            if (value == Sentinel.UNKNOWN)
                return new PointwiseResult.UnprovablePoint(UnprovableReason.UNSUPPORTED_EXPR);
            if (value == Sentinel.MISSING)
                return new PointwiseResult.UnprovablePoint(UnprovableReason.MISSING_PARAM);
            return routedEvaluate(node.body(),
                    point.child(point.focus(), Map.of(node.name(), value), point.focusPath()), ctx);
        }
        if (obligation instanceof ConstraintObligation.Focus node) {
            Object target = resolvePath(node.path(), point);
            if (target == Sentinel.UNKNOWN)
                return new PointwiseResult.UnprovablePoint(UnprovableReason.UNSUPPORTED_CONSTRUCT);
            String newPath = point.focusPath().equals("$this") ? node.path()
                    : point.focusPath() + "." + node.path();
            return routedEvaluate(node.body(), point.child(target, Map.of(), newPath), ctx);
        }
        return new PointwiseResult.UnprovablePoint(UnprovableReason.UNSUPPORTED_CONSTRUCT);
    }

    /**
     * Evaluates a top-level {@code And} part through the part router. A delegate adapter solves
     * the same forall goal for the part over the same assumptions and bounds; its verdict maps
     * back onto the pointwise axis for combination.
     */
    private PointwiseResult routedEvaluate(ConstraintObligation part, EvalPoint point,
                                           EvalContext ctx) {
        ConstraintProofAdapter delegate = partAdapter(part);
        if (delegate == this)
            return evaluate(part, point, ctx);
        ProofResult result = delegate.solve(part, ctx.assumptions(),
                ProofBounds.of((int) Math.max(1, ctx.budget().remaining), 0));
        return switch (result.verdict()) {
            case PROVED -> PointwiseResult.Satisfied.INSTANCE;
            case VIOLATED -> new PointwiseResult.Violated(result.witness());
            case UNPROVABLE -> new PointwiseResult.UnprovablePoint(
                    result.reason() == null ? UnprovableReason.ENGINE_ERROR : result.reason());
        };
    }

    private PointwiseResult combineChildren(ConstraintObligation obligation,
                                            List<ConstraintObligation> parts, EvalPoint point,
                                            EvalContext ctx,
                                            Function<List<PointwiseResult>, PointwiseResult> combiner) {
        List<PointwiseResult> results = new ArrayList<>(parts.size());
        for (ConstraintObligation part : parts)
            results.add(routedEvaluate(part, point, ctx));
        return wrap(ctx, point, combiner.apply(results));
    }

    private PointwiseResult casesPoint(ConstraintObligation.Cases node,
                                       ConstraintObligation obligation, EvalPoint point,
                                       EvalContext ctx) {
        List<PointwiseResult> guardResults = new ArrayList<>(node.branches().size());
        ConstraintObligation.Cases.GuardedObligation matched = null;
        for (ConstraintObligation.Cases.GuardedObligation branch : node.branches()) {
            PointwiseResult guard = routedEvaluate(branch.guard(), point, ctx);
            guardResults.add(guard);
            if (guard instanceof PointwiseResult.Satisfied && matched == null)
                matched = branch;
        }
        PointwiseResult matchedResult = matched == null ? null
                : routedEvaluate(matched.body(), point, ctx);
        PointwiseResult elseResult = node.elseBody() == null ? null
                : routedEvaluate(node.elseBody(), point, ctx);
        return wrap(ctx, point,
                ObligationCombinator.combineCases(guardResults, matchedResult, elseResult));
    }

    private PointwiseResult forEachPoint(ConstraintObligation.RuleForAll node,
                                         ConstraintObligation obligation, EvalPoint point,
                                         EvalContext ctx) {
        DomainView domain = domainView(node.selection().collection(), point, ctx);
        if (domain.absent)
            return PointwiseResult.NotApplicable.INSTANCE;
        if (domain.elements == null)
            return new PointwiseResult.UnprovablePoint(UnprovableReason.MISSING_DOMAIN);
        if (!ctx.budget().consume(domain.elements.size()))
            return new PointwiseResult.UnprovablePoint(UnprovableReason.BOUND_EXCEEDED);
        List<PointwiseResult> elementResults = new ArrayList<>(domain.elements.size());
        for (int i = 0; i < domain.elements.size(); i++) {
            Map<String, Object> bindings = new LinkedHashMap<>();
            bindings.put(node.elementVar(), domain.elements.get(i));
            if (node.indexVar() != null)
                bindings.put(node.indexVar(), i);
            EvalPoint elementPoint = point.child(domain.elements.get(i), bindings,
                    domain.path + "[]");
            elementResults.add(routedEvaluate(node.body(), elementPoint, ctx));
        }
        return wrap(ctx, point,
                ObligationCombinator.combineRuleForAll(Selection.of(node.selection().collection(),
                        domain.elements.isEmpty() ? SelectionStatus.EMPTY
                                : SelectionStatus.NON_EMPTY,
                        List.of()),
                        elementResults));
    }

    private PointwiseResult quantifierPoint(ValueExpr collection, String elementVar,
                                            ConstraintObligation body,
                                            ConstraintObligation obligation, EvalPoint point,
                                            EvalContext ctx,
                                            ObligationCombinator.QuantifierPosition kind) {
        DomainView domain = domainView(collection, point, ctx);
        if (domain.absent || domain.elements == null)
            return new PointwiseResult.UnprovablePoint(UnprovableReason.MISSING_DOMAIN);
        if (!ctx.budget().consume(domain.elements.size()))
            return new PointwiseResult.UnprovablePoint(UnprovableReason.BOUND_EXCEEDED);
        PointwiseResult combined;
        EvalPoint firstViolatedPoint = null;
        if (domain.elements.isEmpty()) {
            // vacuous quantifier per kind; an empty ANY is a violation needing a point witness
            combined = switch (kind) {
                case FOR_ALL -> PointwiseResult.Satisfied.INSTANCE;
                case EXISTS -> PointwiseResult.Violated.INSTANCE;
                case NONE -> PointwiseResult.Satisfied.INSTANCE;
            };
        } else {
            List<PointwiseResult> elementResults = new ArrayList<>(domain.elements.size());
            for (int i = 0; i < domain.elements.size(); i++) {
                Object element = domain.elements.get(i);
                Map<String, Object> bindings = new LinkedHashMap<>();
                bindings.put(elementVar, element);
                EvalPoint elementPoint = point.child(element, bindings, domain.path + "[]");
                PointwiseResult elementResult = routedEvaluate(body, elementPoint, ctx);
                elementResults.add(elementResult);
                if (kind == ObligationCombinator.QuantifierPosition.EXISTS
                        && elementResult instanceof PointwiseResult.Violated
                        && firstViolatedPoint == null)
                    firstViolatedPoint = elementPoint;
            }
            combined = switch (kind) {
                case FOR_ALL -> ObligationCombinator.combineAllOf(elementResults);
                case EXISTS -> ObligationCombinator.combineAnyOf(elementResults,
                        provider(ctx, obligation,
                                firstViolatedPoint == null ? point : firstViolatedPoint,
                                List.of(body)));
                case NONE -> ObligationCombinator.combineNone(elementResults);
            };
        }
        return wrap(ctx, point, combined);
    }

    private DomainView domainView(ValueExpr collection, EvalPoint point, EvalContext ctx) {
        Object value = evalValue(collection, point, ctx);
        String path = ExprPath.pathOf(collection, point.focusPath());
        if (value == Sentinel.UNKNOWN)
            return DomainView.unknown(path);
        if (value == Sentinel.MISSING || value == null)
            return DomainView.absent(path);
        List<?> elements = sequenceOf(value);
        if (elements == null)
            return DomainView.absent(path);
        return DomainView.of(path, elements);
    }

    private record DomainView(String path, List<?> elements, boolean absent) {

        static DomainView absent(String path) {
            return new DomainView(path, null, true);
        }

        static DomainView unknown(String path) {
            return new DomainView(path, null, false);
        }

        static DomainView of(String path, List<?> elements) {
            return new DomainView(path, elements, false);
        }
    }

    /**
     * Closure-backed {@link WitnessProvider}: the provider sees the exact evaluation point (ground
     * value + complete assignment incl. params and element vars) of the composite violation, so
     * the common witness carries one complete assignment shared by every branch status.
     */
    private WitnessProvider provider(EvalContext ctx, ConstraintObligation obligation,
                                     EvalPoint point,
                                     List<ConstraintObligation> branchObligations) {
        return branches -> {
            List<BranchStatus> statuses = new ArrayList<>(branches.size());
            List<Witness> causes = new ArrayList<>();
            for (int i = 0; i < branches.size(); i++) {
                PointwiseResult branch = branches.get(i);
                ConstraintObligation branchObligation = i < branchObligations.size()
                        ? branchObligations.get(i)
                        : obligation;
                Witness branchWitness = branch instanceof PointwiseResult.Violated violated
                        && violated.witness() instanceof Witness w ? w : null;
                statuses.add(new BranchStatus(branchObligation.obligationId(),
                        branchObligation.origin(), ruleResultOf(branch), branchWitness));
                if (branchWitness != null)
                    causes.add(branchWitness);
            }
            return witnessAt(ctx, point, statuses, causes);
        };
    }

    private RuleResult ruleResultOf(PointwiseResult result) {
        if (result instanceof PointwiseResult.Satisfied)
            return RuleResult.SATISFIED;
        if (result instanceof PointwiseResult.Violated)
            return RuleResult.VIOLATED;
        if (result instanceof PointwiseResult.NotApplicable)
            return RuleResult.NOT_APPLICABLE;
        return RuleResult.UNKNOWN;
    }

    private ProofWitness witnessAt(EvalContext ctx, EvalPoint point) {
        return witnessAt(ctx, point, List.of(), List.of());
    }

    private ProofWitness witnessAt(EvalContext ctx, EvalPoint point,
                                   List<BranchStatus> branchStatuses, List<Witness> causes) {
        // obligationId/origin come from the traced identity carried by the evaluation context
        return new ProofWitness(point.root(), point.assignment(), ctx.obligationId(),
                DataPath.of(point.focusPath()),
                ctx.origin() == null ? null : ctx.origin().source(), branchStatuses, causes);
    }

    /** Wraps a violated combinator output without a witness with the current point witness. */
    private PointwiseResult wrap(EvalContext ctx, EvalPoint point, PointwiseResult result) {
        if (result instanceof PointwiseResult.Violated violated && violated.witness() == null)
            return new PointwiseResult.Violated(witnessAt(ctx, point));
        return result;
    }

    // ----- atoms -----

    private PointwiseResult presencePoint(String path, PresencePolicy policy,
                                          ConstraintObligation obligation, EvalPoint point,
                                          EvalContext ctx) {
        Object value = resolvePath(path, point);
        if (value == Sentinel.UNKNOWN)
            return PointwiseResult.Unknown.INSTANCE;
        if (value == Sentinel.MISSING)
            return violatedOrSatisfied(false, point, ctx);
        return violatedOrSatisfied(Boolean.TRUE.equals(presence(value, policy)), point, ctx);
    }

    private PointwiseResult absentPoint(String path, ConstraintObligation obligation,
                                        EvalPoint point, EvalContext ctx) {
        Object value = resolvePath(path, point);
        if (value == Sentinel.UNKNOWN)
            return PointwiseResult.Unknown.INSTANCE;
        return violatedOrSatisfied(value == Sentinel.MISSING, point, ctx);
    }

    private PointwiseResult anyPresentPoint(List<String> paths, ConstraintObligation obligation,
                                            EvalPoint point, EvalContext ctx) {
        for (String path : paths) {
            Object value = resolvePath(path, point);
            if (value == Sentinel.UNKNOWN)
                return PointwiseResult.Unknown.INSTANCE;
            if (value != Sentinel.MISSING
                    && Boolean.TRUE.equals(presence(value, PresencePolicy.EXISTS)))
                return PointwiseResult.Satisfied.INSTANCE;
        }
        return violatedOrSatisfied(false, point, ctx);
    }

    private PointwiseResult violatedOrSatisfied(boolean holds, EvalPoint point, EvalContext ctx) {
        return holds ? PointwiseResult.Satisfied.INSTANCE
                : new PointwiseResult.Violated(witnessAt(ctx, point));
    }

    private PointwiseResult typeOfPoint(ConstraintObligation.TypeOf node,
                                        ConstraintObligation obligation, EvalPoint point,
                                        EvalContext ctx) {
        Object value = resolvePath(node.path(), point);
        if (value == Sentinel.UNKNOWN || value == Sentinel.MISSING)
            return new PointwiseResult.UnprovablePoint(UnprovableReason.MISSING_DOMAIN);
        return violatedOrSatisfied(Boolean.TRUE.equals(typeMatches(value, node.type())), point, ctx);
    }

    private PointwiseResult inPoint(ConstraintObligation.In node, ConstraintObligation obligation,
                                    EvalPoint point, EvalContext ctx) {
        Object value = resolvePath(node.path(), point);
        if (value == Sentinel.UNKNOWN)
            return PointwiseResult.Unknown.INSTANCE;
        if (value == Sentinel.MISSING)
            return new PointwiseResult.UnprovablePoint(UnprovableReason.MISSING_DOMAIN);
        for (ValueCarrier candidate : node.values()) {
            if (!(candidate instanceof ValueCarrier.LiteralValue literal))
                throw new UnsupportedSignal(UnprovableReason.UNSUPPORTED_CONSTRUCT);
            if (valuesEqual(value, literal.value()))
                return PointwiseResult.Satisfied.INSTANCE;
        }
        return violatedOrSatisfied(false, point, ctx);
    }

    private PointwiseResult eqPoint(ValueCarrier left, ValueCarrier right,
                                    ConstraintObligation obligation, EvalPoint point,
                                    EvalContext ctx) {
        Object leftValue = evalCarrier(left, point, ctx);
        Object rightValue = evalCarrier(right, point, ctx);
        if (leftValue == Sentinel.UNKNOWN || rightValue == Sentinel.UNKNOWN)
            return PointwiseResult.Unknown.INSTANCE;
        if (leftValue == Sentinel.MISSING || rightValue == Sentinel.MISSING)
            return new PointwiseResult.UnprovablePoint(UnprovableReason.MISSING_DOMAIN);
        return violatedOrSatisfied(valuesEqual(leftValue, rightValue), point, ctx);
    }

    private PointwiseResult arithEqPoint(ConstraintObligation.ArithEq node,
                                         ConstraintObligation obligation, EvalPoint point,
                                         EvalContext ctx) {
        Object leftValue = evalCarrier(node.left(), point, ctx);
        Object rightValue = evalCarrier(node.right(), point, ctx);
        if (leftValue == Sentinel.UNKNOWN || rightValue == Sentinel.UNKNOWN)
            return PointwiseResult.Unknown.INSTANCE;
        if (leftValue == Sentinel.MISSING || rightValue == Sentinel.MISSING)
            return new PointwiseResult.UnprovablePoint(UnprovableReason.MISSING_DOMAIN);
        BigDecimal leftNumber = toNumber(leftValue);
        BigDecimal rightNumber = toNumber(rightValue);
        if (leftNumber == null || rightNumber == null)
            return new PointwiseResult.UnprovablePoint(UnprovableReason.MISSING_DOMAIN);
        if (node.tolerance() != null) {
            Object toleranceValue = evalCarrier(node.tolerance(), point, ctx);
            if (toleranceValue == Sentinel.UNKNOWN || toleranceValue == Sentinel.MISSING)
                return new PointwiseResult.UnprovablePoint(UnprovableReason.MISSING_DOMAIN);
            BigDecimal tolerance = toNumber(toleranceValue);
            if (tolerance == null)
                return new PointwiseResult.UnprovablePoint(UnprovableReason.MISSING_DOMAIN);
            BigDecimal diff = leftNumber.subtract(rightNumber).abs();
            return violatedOrSatisfied(diff.compareTo(tolerance) <= 0, point, ctx);
        }
        if (node.precision() != null) {
            RoundingMode mode = node.rounding() == null ? RoundingMode.HALF_UP
                    : RoundingMode.valueOf(node.rounding());
            leftNumber = leftNumber.setScale(node.precision(), mode);
            rightNumber = rightNumber.setScale(node.precision(), mode);
        }
        return violatedOrSatisfied(leftNumber.compareTo(rightNumber) == 0, point, ctx);
    }

    private PointwiseResult sizePoint(ConstraintObligation.Size node,
                                      ConstraintObligation obligation, EvalPoint point,
                                      EvalContext ctx) {
        List<?> elements = collectionElements(node.collection(), point);
        if (elements == null)
            return PointwiseResult.NotApplicable.INSTANCE;
        int size = elements.size();
        boolean holds = (node.minSize() == null || size >= node.minSize())
                && (node.maxSize() == null || size <= node.maxSize());
        return violatedOrSatisfied(holds, point, ctx);
    }

    private PointwiseResult uniquePoint(ConstraintObligation.Unique node,
                                        ConstraintObligation obligation, EvalPoint point,
                                        EvalContext ctx) {
        List<?> elements = collectionElements(node.collection(), point);
        if (elements == null)
            return PointwiseResult.NotApplicable.INSTANCE;
        Set<Object> seen = new HashSet<>();
        for (Object element : elements) {
            EvalPoint elementPoint = point.child(element, Map.of(), point.focusPath());
            Object keyValue = node.key() == null ? element : evalValue(node.key(), elementPoint, ctx);
            if (keyValue == Sentinel.UNKNOWN)
                return PointwiseResult.Unknown.INSTANCE;
            if (keyValue == Sentinel.MISSING) {
                if (node.keyMissing() == KeyMissingPolicy.IGNORE)
                    continue;
                if (node.keyMissing() == KeyMissingPolicy.VIOLATION)
                    return violatedOrSatisfied(false, point, ctx);
                return new PointwiseResult.UnprovablePoint(UnprovableReason.MISSING_PARAM);
            }
            Object marker = keyValue == null ? NULL_KEY : normalizeKey(keyValue, node.equivalence());
            if (!seen.add(marker))
                return violatedOrSatisfied(false, point, ctx);
        }
        return PointwiseResult.Satisfied.INSTANCE;
    }

    private Object normalizeKey(Object key, KeyEquivalence equivalence) {
        return switch (equivalence) {
            case VALUE -> key;
            case CASE_INSENSITIVE -> key instanceof String text
                    ? text.toLowerCase(Locale.ROOT)
                    : key;
            case NUMERIC -> toNumber(key) == null ? key : toNumber(key);
            case CUSTOM -> throw new UnsupportedSignal(UnprovableReason.UNSUPPORTED_CONSTRUCT);
        };
    }

    private PointwiseResult sortedPoint(ConstraintObligation.Sorted node,
                                        ConstraintObligation obligation, EvalPoint point,
                                        EvalContext ctx) {
        List<?> elements = collectionElements(node.collection(), point);
        if (elements == null)
            return PointwiseResult.NotApplicable.INSTANCE;
        Object previous = null;
        for (Object element : elements) {
            if (element == null) {
                if (node.nullPolicy() == SortNullPolicy.INCLUDE && previous != null)
                    return violatedOrSatisfied(false, point, ctx);
                continue;
            }
            if (previous != null) {
                Integer cmp = compareSorted(previous, element, node.comparator(),
                        node.direction());
                if (cmp == null)
                    return new PointwiseResult.UnprovablePoint(UnprovableReason.MISSING_DOMAIN);
                if (cmp > 0)
                    return violatedOrSatisfied(false, point, ctx);
            }
            previous = element;
        }
        return PointwiseResult.Satisfied.INSTANCE;
    }

    private Integer compareSorted(Object left, Object right, SortComparator comparator,
                                  SortDirection direction) {
        Integer cmp;
        if (comparator == SortComparator.CASE_INSENSITIVE && left instanceof String leftText
                && right instanceof String rightText)
            cmp = leftText.compareToIgnoreCase(rightText);
        else {
            cmp = compareScalars(left, right);
            if (cmp == null)
                return null;
        }
        return direction == SortDirection.ASC ? cmp : -cmp;
    }

    private PointwiseResult distinctPoint(ConstraintObligation.Distinct node,
                                          ConstraintObligation obligation, EvalPoint point,
                                          EvalContext ctx) {
        List<?> elements = collectionElements(node.collection(), point);
        if (elements == null)
            return PointwiseResult.NotApplicable.INSTANCE;
        Set<Object> seen = new HashSet<>();
        for (Object element : elements) {
            if (!seen.add(element == null ? NULL_KEY : element))
                return violatedOrSatisfied(false, point, ctx);
        }
        return PointwiseResult.Satisfied.INSTANCE;
    }

    private PointwiseResult factPoint(ConstraintObligation.Fact node, EvalContext ctx) {
        if (ctx.assumptions().assumedFacts().contains(node.name()))
            return PointwiseResult.Satisfied.INSTANCE;
        return new PointwiseResult.UnprovablePoint(UnprovableReason.MISSING_FACT);
    }

    private PointwiseResult invariantPoint(BoolExpr expr, ConstraintObligation obligation,
                                           EvalPoint point, EvalContext ctx) {
        Object value = evalBool(expr, point, ctx);
        if (value == Sentinel.UNKNOWN)
            return PointwiseResult.Unknown.INSTANCE;
        if (value == Sentinel.MISSING)
            return new PointwiseResult.UnprovablePoint(UnprovableReason.MISSING_DOMAIN);
        return violatedOrSatisfied((Boolean) value, point, ctx);
    }

    // ----- canonical expression interpretation (closed; no opaque fallback) -----

    private Object evalBool(BoolExpr expr, EvalPoint point, EvalContext ctx) {
        if (expr instanceof BoolExpr.Literal node)
            return node.value() == null ? Sentinel.UNKNOWN : node.value();
        if (expr instanceof BoolExpr.Var node)
            return truthy(evalVar(node.name(), point));
        if (expr instanceof BoolExpr.Nav node) {
            Object target = evalValue(node.target(), point, ctx);
            return truthy(evalSegment(target, node.segment(), point, ctx));
        }
        if (expr instanceof BoolExpr.Compare node) {
            Object left = evalValue(node.left(), point, ctx);
            Object right = evalValue(node.right(), point, ctx);
            return compare(node.op(), left, right);
        }
        if (expr instanceof BoolExpr.And node) {
            boolean sawUnknown = false;
            for (BoolExpr term : node.terms()) {
                Object value = evalBool(term, point, ctx);
                if (value == Sentinel.UNKNOWN)
                    sawUnknown = true;
                else if (!(Boolean) value)
                    return Boolean.FALSE;
            }
            return sawUnknown ? Sentinel.UNKNOWN : Boolean.TRUE;
        }
        if (expr instanceof BoolExpr.Or node) {
            boolean sawUnknown = false;
            for (BoolExpr term : node.terms()) {
                Object value = evalBool(term, point, ctx);
                if (value == Sentinel.UNKNOWN)
                    sawUnknown = true;
                else if ((Boolean) value)
                    return Boolean.TRUE;
            }
            return sawUnknown ? Sentinel.UNKNOWN : Boolean.FALSE;
        }
        if (expr instanceof BoolExpr.Not node) {
            Object operand = evalBool(node.operand(), point, ctx);
            if (operand == Sentinel.UNKNOWN)
                return Sentinel.UNKNOWN;
            return !((Boolean) operand);
        }
        if (expr instanceof BoolExpr.IsPresent node) {
            Object target = evalValue(node.target(), point, ctx);
            if (target == Sentinel.UNKNOWN)
                return Sentinel.UNKNOWN;
            if (target == Sentinel.MISSING)
                return Boolean.FALSE;
            return presence(target, node.policy());
        }
        if (expr instanceof BoolExpr.IsNull node) {
            Object target = evalValue(node.target(), point, ctx);
            if (target == Sentinel.UNKNOWN)
                return Sentinel.UNKNOWN;
            return target == null;
        }
        if (expr instanceof BoolExpr.IsMissing node) {
            Object target = evalValue(node.target(), point, ctx);
            if (target == Sentinel.UNKNOWN)
                return Sentinel.UNKNOWN;
            return target == Sentinel.MISSING;
        }
        if (expr instanceof BoolExpr.TypeOf node) {
            Object target = evalValue(node.target(), point, ctx);
            if (target == Sentinel.UNKNOWN || target == Sentinel.MISSING)
                return Sentinel.UNKNOWN;
            return typeMatches(target, node.type());
        }
        if (expr instanceof BoolExpr.FactBool)
            throw new UnsupportedSignal(UnprovableReason.MISSING_FACT);
        if (expr instanceof BoolExpr.Quantifier)
            throw new UnsupportedSignal(UnprovableReason.UNSUPPORTED_CONSTRUCT);
        if (expr instanceof BoolExpr.AggregateCompare)
            throw new UnsupportedSignal(UnprovableReason.UNSUPPORTED_CONSTRUCT);
        if (expr instanceof BoolExpr.OpaqueExpr)
            throw new UnsupportedSignal(UnprovableReason.UNSUPPORTED_EXPR);
        throw new IllegalStateException("Unknown BoolExpr AST node kind: "
                + expr.getClass().getName());
    }

    private Object evalValue(ValueExpr expr, EvalPoint point, EvalContext ctx) {
        if (expr instanceof ValueExpr.Literal node)
            return node.value();
        if (expr instanceof ValueExpr.Var node)
            return evalVar(node.name(), point);
        if (expr instanceof ValueExpr.Nav node) {
            Object target = evalValue(node.target(), point, ctx);
            return evalSegment(target, node.segment(), point, ctx);
        }
        if (expr instanceof ValueExpr.Arith node)
            return arith(node.op(), evalValue(node.left(), point, ctx),
                    evalValue(node.right(), point, ctx));
        if (expr instanceof ValueExpr.Select node)
            return evalSelect(node, point, ctx);
        if (expr instanceof ValueExpr.Aggregate node)
            return evalAggregate(node.kind(), node.collection(), point, ctx);
        if (expr instanceof ValueExpr.ListLiteral node) {
            List<Object> values = new ArrayList<>(node.items().size());
            for (ValueExpr item : node.items()) {
                Object value = evalValue(item, point, ctx);
                if (value == Sentinel.UNKNOWN)
                    return Sentinel.UNKNOWN;
                values.add(value);
            }
            return values;
        }
        if (expr instanceof ValueExpr.Derived) {
            // declared derived properties are the model's evaluation concern; the proof adapter
            // resolves only resolver-visible properties via paths
            throw new UnsupportedSignal(UnprovableReason.UNSUPPORTED_CONSTRUCT);
        }
        if (expr instanceof ValueExpr.FactCall)
            throw new UnsupportedSignal(UnprovableReason.MISSING_FACT);
        if (expr instanceof ValueExpr.OpaqueExpr)
            throw new UnsupportedSignal(UnprovableReason.UNSUPPORTED_EXPR);
        throw new IllegalStateException("Unknown ValueExpr AST node kind: "
                + expr.getClass().getName());
    }

    private Object evalSelect(ValueExpr.Select node, EvalPoint point, EvalContext ctx) {
        Object domain = evalValue(node.domain(), point, ctx);
        if (domain == Sentinel.UNKNOWN || domain == Sentinel.MISSING || domain == null)
            return Sentinel.UNKNOWN;
        List<?> elements = sequenceOf(domain);
        if (elements == null)
            return Sentinel.UNKNOWN;
        if (!ctx.budget().consume(elements.size()))
            throw new UnsupportedSignal(UnprovableReason.BOUND_EXCEEDED);
        List<Object> projected = new ArrayList<>();
        for (Object element : elements) {
            EvalPoint elementPoint = point.child(element, Map.of(node.elementVar(), element),
                    point.focusPath());
            if (node.where() != null) {
                Object where = evalBool(node.where(), elementPoint, ctx);
                if (where == Sentinel.UNKNOWN)
                    return Sentinel.UNKNOWN;
                if (!(Boolean) where)
                    continue;
            }
            Object value = evalValue(node.value(), elementPoint, ctx);
            if (value == Sentinel.UNKNOWN)
                return Sentinel.UNKNOWN;
            projected.add(value);
        }
        return projected;
    }

    private Object evalAggregate(AggregateKind kind, ValueExpr collection, EvalPoint point,
                                 EvalContext ctx) {
        Object raw = evalValue(collection, point, ctx);
        if (raw == Sentinel.UNKNOWN || raw == Sentinel.MISSING || raw == null)
            return Sentinel.UNKNOWN;
        List<?> elements = sequenceOf(raw);
        if (elements == null)
            return Sentinel.UNKNOWN;
        switch (kind) {
            case COUNT:
                return elements.size();
            case SUM: {
                BigDecimal sum = BigDecimal.ZERO;
                for (Object element : elements) {
                    if (element == null)
                        continue;
                    BigDecimal number = toNumber(element);
                    if (number == null)
                        return Sentinel.UNKNOWN;
                    sum = sum.add(number);
                }
                return sum;
            }
            case MIN:
            case MAX: {
                Object best = null;
                for (Object element : elements) {
                    if (element == null)
                        continue;
                    if (best == null) {
                        best = element;
                        continue;
                    }
                    Integer cmp = compareScalars(element, best);
                    if (cmp == null)
                        return Sentinel.UNKNOWN;
                    if (kind == AggregateKind.MIN ? cmp < 0 : cmp > 0)
                        best = element;
                }
                return best == null ? Sentinel.MISSING : best;
            }
            default:
                throw new IllegalStateException("Unknown aggregate kind: " + kind);
        }
    }

    private Object evalSegment(Object target, PathSegment segment, EvalPoint point, EvalContext ctx) {
        if (segment instanceof PathSegment.Property node)
            return property(target, node.name());
        if (segment instanceof PathSegment.Index node)
            return index(target, evalValue(node.index(), point, ctx));
        if (segment instanceof PathSegment.Key node)
            return key(target, evalValue(node.key(), point, ctx));
        throw new IllegalStateException("Unknown PathSegment AST node kind: "
                + segment.getClass().getName());
    }

    private Object evalVar(String name, EvalPoint point) {
        if ("$this".equals(name))
            return point.focus();
        if ("$root".equals(name))
            return point.root();
        if (point.assignment().containsKey(name))
            return point.assignment().get(name);
        return Sentinel.MISSING;
    }

    private Object truthy(Object value) {
        if (value == Sentinel.UNKNOWN || value == Sentinel.MISSING)
            return Sentinel.UNKNOWN;
        if (value == null)
            return Boolean.FALSE;
        if (value instanceof Boolean)
            return value;
        if (value instanceof String text) {
            if ("true".equalsIgnoreCase(text))
                return Boolean.TRUE;
            if ("false".equalsIgnoreCase(text))
                return Boolean.FALSE;
            return Sentinel.UNKNOWN;
        }
        if (value instanceof Number number)
            return number.doubleValue() != 0d;
        return Sentinel.UNKNOWN;
    }

    /**
     * Resolves a lowered path string against the evaluation point: the leading {@code $this}/
     * {@code $root} token selects the focus/root; an assignment name (element variable or param)
     * selects its value; every other token is property navigation (a {@code name[]} token
     * navigates the collection property; a {@code name[key]} token is key navigation with the
     * literal key text). An unresolvable path is MISSING &mdash; the value model's Missing, never
     * a guess.
     */
    private Object resolvePath(String path, EvalPoint point) {
        if (path == null || path.isEmpty())
            return Sentinel.MISSING;
        String[] tokens = path.split("\\.");
        Object value = point.focus();
        boolean first = true;
        for (String token : tokens) {
            if (first) {
                first = false;
                if ("$this".equals(token)) {
                    value = point.focus();
                    continue;
                }
                if ("$root".equals(token)) {
                    value = point.root();
                    continue;
                }
                if (point.assignment().containsKey(token)) {
                    value = point.assignment().get(token);
                    continue;
                }
            }
            if (token.endsWith("[]")) {
                value = property(value, token.substring(0, token.length() - 2));
            } else if (token.endsWith("]")) {
                int open = token.indexOf('[');
                if (open < 0)
                    return Sentinel.MISSING;
                value = keyOrIndex(property(value, token.substring(0, open)),
                        token.substring(open + 1, token.length() - 1));
            } else {
                value = property(value, token);
            }
            if (value == Sentinel.UNKNOWN)
                return Sentinel.UNKNOWN;
        }
        return value;
    }

    private Object keyOrIndex(Object value, String keyText) {
        if (value == Sentinel.MISSING || value == Sentinel.UNKNOWN || value == null)
            return value;
        BigDecimal numeric = toNumber(keyText);
        if (numeric != null)
            return index(value, numeric.intValueExact());
        return key(value, keyText);
    }

    private Object property(Object target, String name) {
        if (target == Sentinel.MISSING || target == Sentinel.UNKNOWN)
            return target;
        if (target == null)
            return Sentinel.MISSING;
        if (target instanceof Map<?, ?> map) {
            if (!map.containsKey(name))
                return Sentinel.MISSING;
            return map.get(name);
        }
        if (resolver.canResolve(target, name))
            return resolver.resolve(target, name);
        return Sentinel.MISSING;
    }

    private Object index(Object target, Object index) {
        if (target == null || target == Sentinel.MISSING || target == Sentinel.UNKNOWN
                || index == null || index == Sentinel.MISSING || index == Sentinel.UNKNOWN)
            return Sentinel.MISSING;
        List<?> elements = sequenceOf(target);
        if (elements == null)
            return Sentinel.MISSING;
        BigDecimal number = toNumber(index);
        if (number == null)
            return Sentinel.MISSING;
        int i = number.intValueExact();
        if (i < 0 || i >= elements.size())
            return Sentinel.MISSING;
        return elements.get(i);
    }

    private Object key(Object target, Object keyValue) {
        if (target == null || target == Sentinel.MISSING || target == Sentinel.UNKNOWN
                || keyValue == null || keyValue == Sentinel.MISSING
                || keyValue == Sentinel.UNKNOWN)
            return Sentinel.MISSING;
        if (!(target instanceof Map<?, ?> map))
            return Sentinel.MISSING;
        if (!map.containsKey(keyValue))
            return Sentinel.MISSING;
        return map.get(keyValue);
    }

    private Object evalCarrier(ValueCarrier carrier, EvalPoint point, EvalContext ctx) {
        if (carrier instanceof ValueCarrier.LiteralValue node)
            return node.value();
        if (carrier instanceof ValueCarrier.VarValue node)
            return evalVar(node.name(), point);
        if (carrier instanceof ValueCarrier.PathValue node)
            return resolvePath(node.path(), point);
        if (carrier instanceof ValueCarrier.ArithValue node)
            return arith(ArithOp.valueOf(node.op()), evalCarrier(node.left(), point, ctx),
                    evalCarrier(node.right(), point, ctx));
        if (carrier instanceof ValueCarrier.ListValue node) {
            List<Object> values = new ArrayList<>(node.items().size());
            for (ValueCarrier item : node.items()) {
                Object value = evalCarrier(item, point, ctx);
                if (value == Sentinel.UNKNOWN)
                    return Sentinel.UNKNOWN;
                values.add(value);
            }
            return values;
        }
        if (carrier instanceof ValueCarrier.ObligationValue node) {
            // select comprehensions evaluate as values (bounded); other embedded obligations are
            // an explicit capability boundary
            if (node.obligation() instanceof ConstraintObligation.Select select)
                return evalSelectCarrier(select, point, ctx);
            throw new UnsupportedSignal(UnprovableReason.UNSUPPORTED_CONSTRUCT);
        }
        throw new IllegalStateException("Unknown ValueCarrier kind: "
                + carrier.getClass().getName());
    }

    private Object evalSelectCarrier(ConstraintObligation.Select select, EvalPoint point,
                                     EvalContext ctx) {
        Object domain = evalCarrier(select.domain(), point, ctx);
        if (domain == Sentinel.UNKNOWN || domain == Sentinel.MISSING || domain == null)
            return Sentinel.UNKNOWN;
        List<?> elements = sequenceOf(domain);
        if (elements == null)
            return Sentinel.UNKNOWN;
        if (!ctx.budget().consume(elements.size()))
            throw new UnsupportedSignal(UnprovableReason.BOUND_EXCEEDED);
        List<Object> projected = new ArrayList<>();
        for (Object element : elements) {
            EvalPoint elementPoint = point.child(element, Map.of(select.elementVar(), element),
                    point.focusPath());
            if (select.where() != null) {
                PointwiseResult where = evaluate(select.where(), elementPoint, ctx);
                if (!(where instanceof PointwiseResult.Satisfied))
                    continue;
            }
            Object value = evalCarrier(select.value(), elementPoint, ctx);
            if (value == Sentinel.UNKNOWN)
                return Sentinel.UNKNOWN;
            projected.add(value);
        }
        return projected;
    }

    // ----- value helpers (mirroring the engine's Vals semantics) -----

    private Object presence(Object targetValue, PresencePolicy policy) {
        switch (policy) {
            case EXISTS:
                return Boolean.TRUE; // a resolved (non-missing) path exists, null included
            case NOT_NULL:
                return targetValue != null;
            case NOT_BLANK:
                if (targetValue == null)
                    return Boolean.FALSE;
                return !(targetValue instanceof String text) || !text.isBlank();
            case NOT_EMPTY: {
                if (targetValue == null)
                    return Boolean.FALSE;
                List<?> elements = sequenceOf(targetValue);
                if (elements != null)
                    return !elements.isEmpty();
                if (targetValue instanceof String text)
                    return !text.isEmpty();
                return Boolean.TRUE;
            }
            default:
                throw new IllegalStateException("Unknown presence policy: " + policy);
        }
    }

    private Object compare(CompareOp op, Object left, Object right) {
        if (left == Sentinel.UNKNOWN || right == Sentinel.UNKNOWN)
            return Sentinel.UNKNOWN;
        if (left == Sentinel.MISSING || right == Sentinel.MISSING)
            return Sentinel.UNKNOWN;
        if (left == null && right == null)
            return op == CompareOp.EQ;
        if (left == null || right == null)
            return op == CompareOp.NE;
        Integer cmp = compareScalars(left, right);
        if (cmp == null) {
            if (op == CompareOp.EQ)
                return left.equals(right);
            if (op == CompareOp.NE)
                return !left.equals(right);
            return Sentinel.UNKNOWN;
        }
        return switch (op) {
            case EQ -> cmp == 0;
            case NE -> cmp != 0;
            case GT -> cmp > 0;
            case GE -> cmp >= 0;
            case LT -> cmp < 0;
            case LE -> cmp <= 0;
        };
    }

    private boolean valuesEqual(Object left, Object right) {
        return Boolean.TRUE.equals(compare(CompareOp.EQ, left, right));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private Integer compareScalars(Object left, Object right) {
        if (left instanceof Number && right instanceof Number) {
            BigDecimal a = toNumber(left);
            BigDecimal b = toNumber(right);
            if (a == null || b == null)
                return null;
            return a.compareTo(b);
        }
        if (left instanceof Comparable && left.getClass().isInstance(right))
            return ((Comparable) left).compareTo(right);
        return null;
    }

    private Object arith(ArithOp op, Object left, Object right) {
        if (left == Sentinel.UNKNOWN || right == Sentinel.UNKNOWN || left == Sentinel.MISSING
                || right == Sentinel.MISSING || left == null || right == null)
            return Sentinel.UNKNOWN;
        BigDecimal a = toNumber(left);
        BigDecimal b = toNumber(right);
        if (a == null || b == null)
            return Sentinel.UNKNOWN;
        try {
            return switch (op) {
                case ADD -> a.add(b);
                case SUB -> a.subtract(b);
                case MUL -> a.multiply(b);
                case DIV -> b.signum() == 0 ? Sentinel.UNKNOWN : a.divide(b);
                case MOD -> b.signum() == 0 ? Sentinel.UNKNOWN : a.remainder(b);
            };
        } catch (ArithmeticException e) {
            return Sentinel.UNKNOWN;
        }
    }

    private BigDecimal toNumber(Object value) {
        if (value instanceof BigDecimal number)
            return number;
        if (value instanceof Number)
            return new BigDecimal(value.toString());
        if (value instanceof String text) {
            try {
                return new BigDecimal(text);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    private Object typeMatches(Object targetValue, TypeRef type) {
        if (type == null || type.dynamic())
            return Boolean.TRUE;
        String name = type.name();
        if (name.equals("string") || name.equals("String"))
            return targetValue instanceof String;
        if (name.equals("boolean") || name.equals("Boolean"))
            return targetValue instanceof Boolean;
        if (name.equals("int") || name.equals("Integer"))
            return targetValue instanceof Integer;
        if (name.equals("long") || name.equals("Long"))
            return targetValue instanceof Long;
        if (name.equals("double") || name.equals("Double"))
            return targetValue instanceof Double;
        if (name.equals("float") || name.equals("Float"))
            return targetValue instanceof Float;
        if (name.equals("short") || name.equals("Short"))
            return targetValue instanceof Short;
        if (name.equals("byte") || name.equals("Byte"))
            return targetValue instanceof Byte;
        if (name.equals("decimal") || name.equals("BigDecimal"))
            return targetValue instanceof BigDecimal;
        if (name.equals("number") || name.equals("Number"))
            return targetValue instanceof Number;
        Class<?> rawClass = targetValue.getClass();
        return rawClass.getSimpleName().equals(name) || rawClass.getName().equals(name);
    }

    private List<?> collectionElements(String collection, EvalPoint point) {
        Object value = resolvePath(collection, point);
        if (value == Sentinel.MISSING || value == Sentinel.UNKNOWN || value == null)
            return null;
        return sequenceOf(value);
    }

    private List<?> sequenceOf(Object target) {
        if (target instanceof List<?> list)
            return list;
        if (target instanceof Collection<?> collection)
            return new ArrayList<>(collection);
        if (target != null && target.getClass().isArray()) {
            int length = java.lang.reflect.Array.getLength(target);
            Object[] items = new Object[length];
            for (int i = 0; i < length; i++)
                items[i] = java.lang.reflect.Array.get(target, i);
            return java.util.Arrays.asList(items);
        }
        return null;
    }

    /** Static data-path rendering of a value expression (mirrors the lowerer's conventions). */
    private static final class ExprPath {

        static String pathOf(ValueExpr expr, String basePath) {
            if (expr instanceof ValueExpr.Var node) {
                if ("$root".equals(node.name()))
                    return "";
                return basePath;
            }
            if (expr instanceof ValueExpr.Nav node)
                return appendSegment(pathOf(node.target(), basePath), node.segment());
            return basePath;
        }

        static String appendSegment(String base, PathSegment segment) {
            if (segment instanceof PathSegment.Property node) {
                String name = node.name();
                return base.isEmpty() ? name : base + "." + name;
            }
            if (segment instanceof PathSegment.Index)
                return base + "[]";
            return base + "[?]";
        }
    }

    @Override
    public String toString() {
        return "ReferenceProofAdapter[supported=" + SUPPORTED.size() + "]";
    }
}
