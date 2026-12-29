/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import io.nop.constraint.model.AggregateKind;
import io.nop.constraint.model.BoolExpr;
import io.nop.constraint.model.CollectionCheckSpec;
import io.nop.constraint.model.CompareOp;
import io.nop.constraint.model.ConstraintModel;
import io.nop.constraint.model.ConstraintQuantifier;
import io.nop.constraint.model.ConstraintRule;
import io.nop.constraint.model.ConstraintSet;
import io.nop.constraint.model.PathSegment;
import io.nop.constraint.model.QuantifierKind;
import io.nop.constraint.model.ValueExpr;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Total lowering of a compiled canonical {@link ConstraintModel} into proof obligations
 * (design {@code ai-dev/design/nop-constraint/05-proof-and-traceability.md} section 3).
 *
 * <p>Total function contract: for every node kind of the closed canonical AST, {@code lower}
 * returns an {@link LoweringResult.Obligations} or an {@link LoweringResult.Unprovable} &mdash;
 * it never throws on model content, never returns null, and never silently approximates.
 * {@code OpaqueExpr} lowers to {@code UNPROVABLE(UNSUPPORTED_EXPR)}. The lowerer consumes only the
 * canonical AST and the compiled model (no XML, no filter-bean, no QueryBean).</p>
 *
 * <p>Conventions: a rule/boolean node lowers to exactly one obligation (or is unprovable); pure
 * value-carrier kinds (literal, variable, navigation, arithmetic, list) impose no standalone
 * obligation and yield an empty {@code Obligations} list &mdash; they are consumed inside their
 * parent atom. Composite obligations never have empty bodies.</p>
 *
 * <p>Combination semantics of composites live in {@link ObligationCombinator} (four-valued table
 * mirroring the engine); this class owns the structural lowering, not the pointwise evaluation.</p>
 */
public final class ConstraintObligationLowerer implements LoweringContext {

    private static final String ROOT_FOCUS_PATH = "$this";

    private final ConstraintModel model;
    private final ConstraintObligationRegistry registry;
    private final Set<String> visitingSets = new HashSet<>();
    private String focusPath = ROOT_FOCUS_PATH;

    public ConstraintObligationLowerer(ConstraintModel model) {
        this(model, ConstraintObligationRegistry.DEFAULT);
    }

    public ConstraintObligationLowerer(ConstraintModel model, ConstraintObligationRegistry registry) {
        this.model = java.util.Objects.requireNonNull(model, "model");
        this.registry = java.util.Objects.requireNonNull(registry, "registry");
    }

    /**
     * Lowers the root rule of the compiled model.
     */
    public LoweringResult lowerRoot() {
        return lower(model.rootRule());
    }

    // ----- registry-mediated total entry points -----

    @Override
    public LoweringResult lower(ConstraintRule node) {
        return rule(node.getClass()).lower(node, this);
    }

    @Override
    public LoweringResult lower(BoolExpr node) {
        return rule(node.getClass()).lower(node, this);
    }

    @Override
    public LoweringResult lower(ValueExpr node) {
        return rule(node.getClass()).lower(node, this);
    }

    @Override
    public LoweringResult lower(CollectionCheckSpec node) {
        return rule(node.getClass()).lower(node, this);
    }

    private LoweringRule rule(Class<?> nodeClass) {
        LoweringRule rule = registry.ruleFor(nodeClass);
        if (rule == null)
            throw new IllegalStateException("No lowering rule is registered for node kind: "
                    + nodeClass.getName());
        return rule;
    }

    /**
     * Built-in semantic dispatcher: routes a canonical node to its kind-specific lowering. This
     * is what the default registry rules delegate to.
     */
    @Override
    public LoweringResult lowerNode(Object node) {
        try {
            if (node instanceof ConstraintRule rule)
                return lowerRuleNode(rule);
            if (node instanceof BoolExpr bool)
                return lowerBoolNode(bool);
            if (node instanceof ValueExpr value)
                return lowerValueEntry(value);
            if (node instanceof CollectionCheckSpec spec)
                return lowerSpecNode(spec);
            throw new IllegalStateException("Unsupported proof lowering node type: "
                    + node.getClass().getName());
        } catch (UnprovableSignal signal) {
            // a child unprovable result makes every enclosing composite unprovable; the reason
            // and the offending node are preserved, never approximated
            return signal.result;
        }
    }

    // ----- context -----

    @Override
    public ConstraintModel model() {
        return model;
    }

    @Override
    public Optional<ConstraintSet> findSet(String setId) {
        for (ConstraintSet set : model.constraintSets())
            if (set.id().equals(setId))
                return Optional.of(set);
        return Optional.empty();
    }

    /**
     * The declared derived property of the given name; null when undeclared (WI9 derived inlining).
     */
    private io.nop.constraint.model.ConstraintDerivedProperty findDerived(String name) {
        for (io.nop.constraint.model.ConstraintDerivedProperty property : model.derivedProperties())
            if (property.name().equals(name))
                return property;
        return null;
    }

    @Override
    public boolean enterRef(String setId) {
        return visitingSets.add(setId);
    }

    @Override
    public void exitRef(String setId) {
        visitingSets.remove(setId);
    }

    @Override
    public String focusPath() {
        return focusPath;
    }

    @Override
    public String pushFocusPath(String path) {
        String previous = focusPath;
        focusPath = path;
        return previous;
    }

    // ----- rule kinds (12) -----

    private LoweringResult lowerRuleNode(ConstraintRule rule) {
        if (rule instanceof ConstraintRule.Check node)
            return lowerCheck(node);
        if (rule instanceof ConstraintRule.AllOf node)
            return lowerAllOf(node);
        if (rule instanceof ConstraintRule.AnyOf node)
            return lowerAnyOf(node);
        if (rule instanceof ConstraintRule.ExactlyOne node)
            return lowerExactlyOne(node);
        if (rule instanceof ConstraintRule.Not node)
            return lowerNot(node);
        if (rule instanceof ConstraintRule.When node)
            return lowerWhen(node);
        if (rule instanceof ConstraintRule.Cases node)
            return lowerCases(node);
        if (rule instanceof ConstraintRule.Let node)
            return lowerLet(node);
        if (rule instanceof ConstraintRule.Ref node)
            return lowerRef(node);
        if (rule instanceof ConstraintRule.Focus node)
            return lowerFocus(node);
        if (rule instanceof ConstraintRule.ForEach node)
            return lowerForEach(node);
        if (rule instanceof ConstraintRule.CollectionCheck node)
            return lowerCollectionCheck(node);
        throw new IllegalStateException("Unknown ConstraintRule AST node kind: "
                + rule.getClass().getName());
    }

    private LoweringResult lowerCheck(ConstraintRule.Check node) {
        // Check -> the predicate obligation tree of its boolean expression
        return lower(node.expr());
    }

    private LoweringResult lowerAllOf(ConstraintRule.AllOf node) {
        List<ConstraintObligation> parts = lowerRuleChildren(node.rules());
        return LoweringResult.Obligations.of(new ConstraintObligation.And(parts));
    }

    private LoweringResult lowerAnyOf(ConstraintRule.AnyOf node) {
        List<ConstraintObligation> parts = lowerRuleChildren(node.rules());
        return LoweringResult.Obligations.of(new ConstraintObligation.Or(parts));
    }

    private LoweringResult lowerExactlyOne(ConstraintRule.ExactlyOne node) {
        List<ConstraintObligation> parts = lowerRuleChildren(node.rules());
        return LoweringResult.Obligations.of(new ConstraintObligation.ExactlyOne(parts));
    }

    private LoweringResult lowerNot(ConstraintRule.Not node) {
        ConstraintObligation part = single(lower(node.rule()), node);
        return LoweringResult.Obligations.of(new ConstraintObligation.Not(part));
    }

    private LoweringResult lowerWhen(ConstraintRule.When node) {
        ConstraintObligation guard = single(lower(node.guard()), node);
        ConstraintObligation body = single(lower(node.body()), node);
        return LoweringResult.Obligations.of(new ConstraintObligation.When(guard, body));
    }

    private LoweringResult lowerCases(ConstraintRule.Cases node) {
        List<ConstraintObligation.Cases.GuardedObligation> branches = new ArrayList<>();
        for (ConstraintRule.Cases.GuardedRule branch : node.branches()) {
            ConstraintObligation guard = single(lower(branch.guard()), node);
            ConstraintObligation body = single(lower(branch.body()), node);
            branches.add(new ConstraintObligation.Cases.GuardedObligation(guard, body));
        }
        ConstraintObligation elseBody =
                node.elseRule() == null ? null : single(lower(node.elseRule()), node);
        return LoweringResult.Obligations.of(new ConstraintObligation.Cases(branches, elseBody));
    }

    private LoweringResult lowerLet(ConstraintRule.Let node) {
        // the bound value is lowered first: an opaque sub-expression makes the binding unprovable
        valueCarrier(node.value());
        ConstraintObligation body = single(lower(node.body()), node);
        return LoweringResult.Obligations.of(new ConstraintObligation.Let(node.name(), node.value(), body));
    }

    private LoweringResult lowerRef(ConstraintRule.Ref node) {
        // Ref inlines the referenced set body from the SAME compiled model
        Optional<ConstraintSet> found = findSet(node.setId());
        if (found.isEmpty())
            return new LoweringResult.Unprovable(UnprovableReason.MISSING_PARAM, node);
        ConstraintSet set = found.get();
        for (String argName : node.args().keySet()) {
            if (!set.params().containsKey(argName))
                return new LoweringResult.Unprovable(UnprovableReason.MISSING_PARAM, node);
        }
        for (ValueExpr arg : node.args().values())
            valueCarrier(arg);
        if (!enterRef(node.setId()))
            return new LoweringResult.Unprovable(UnprovableReason.UNSUPPORTED_CONSTRUCT, node);
        try {
            List<ConstraintObligation> parts = lowerRuleChildren(set.rules());
            return LoweringResult.Obligations.of(new ConstraintObligation.And(parts));
        } finally {
            exitRef(node.setId());
        }
    }

    private LoweringResult lowerFocus(ConstraintRule.Focus node) {
        String targetPath = pathOf(node.target());
        String previous = pushFocusPath(targetPath);
        try {
            ConstraintObligation body = single(lower(node.body()), node);
            return LoweringResult.Obligations.of(new ConstraintObligation.Focus(targetPath, body));
        } finally {
            pushFocusPath(previous);
        }
    }

    private LoweringResult lowerForEach(ConstraintRule.ForEach node) {
        String elementPath = pathOf(node.collection()) + "[]";
        String previous = pushFocusPath(elementPath);
        try {
            ConstraintObligation body = single(lower(node.body()), node);
            Selection selection = Selection.unbound(node.collection());
            return LoweringResult.Obligations.of(
                    new ConstraintObligation.RuleForAll(selection, node.elementVar(), node.indexVar(),
                            body));
        } finally {
            pushFocusPath(previous);
        }
    }

    private LoweringResult lowerCollectionCheck(ConstraintRule.CollectionCheck node) {
        // emits exactly ONE atom carrying the spec fields (never a composite shell)
        return lower(node.spec());
    }

    // ----- boolean expression kinds (15) -----

    private LoweringResult lowerBoolNode(BoolExpr bool) {
        if (bool instanceof BoolExpr.Literal node)
            return LoweringResult.Obligations.of(new ConstraintObligation.Invariant(node));
        if (bool instanceof BoolExpr.Var node)
            return LoweringResult.Obligations.of(new ConstraintObligation.Invariant(node));
        if (bool instanceof BoolExpr.Nav node)
            return LoweringResult.Obligations.of(new ConstraintObligation.Invariant(node));
        if (bool instanceof BoolExpr.FactBool node) {
            List<ValueCarrier> args = valueCarriers(node.args());
            return LoweringResult.Obligations.of(new ConstraintObligation.Fact(node.name(), args));
        }
        if (bool instanceof BoolExpr.Compare node)
            return lowerCompare(node);
        if (bool instanceof BoolExpr.And node) {
            List<ConstraintObligation> parts = lowerBoolChildren(node.terms());
            return LoweringResult.Obligations.of(new ConstraintObligation.And(parts));
        }
        if (bool instanceof BoolExpr.Or node) {
            List<ConstraintObligation> parts = lowerBoolChildren(node.terms());
            return LoweringResult.Obligations.of(new ConstraintObligation.Or(parts));
        }
        if (bool instanceof BoolExpr.Not node) {
            ConstraintObligation part = single(lower(node.operand()), node);
            return LoweringResult.Obligations.of(new ConstraintObligation.Not(part));
        }
        if (bool instanceof BoolExpr.IsPresent node)
            return LoweringResult.Obligations.of(
                    new ConstraintObligation.Present(pathOf(node.target()), node.policy()));
        if (bool instanceof BoolExpr.IsNull node)
            return LoweringResult.Obligations.of(new ConstraintObligation.Not(
                    new ConstraintObligation.NotNull(pathOf(node.target()))));
        if (bool instanceof BoolExpr.IsMissing node)
            return LoweringResult.Obligations.of(
                    new ConstraintObligation.Absent(pathOf(node.target())));
        if (bool instanceof BoolExpr.TypeOf node)
            return LoweringResult.Obligations.of(
                    new ConstraintObligation.TypeOf(pathOf(node.target()), node.type()));
        if (bool instanceof BoolExpr.Quantifier node)
            return lowerQuantifier(node);
        if (bool instanceof BoolExpr.AggregateCompare node)
            return lowerAggregateCompare(node);
        if (bool instanceof BoolExpr.OpaqueExpr node)
            return new LoweringResult.Unprovable(UnprovableReason.UNSUPPORTED_EXPR, node);
        throw new IllegalStateException("Unknown BoolExpr AST node kind: " + bool.getClass().getName());
    }

    private LoweringResult lowerCompare(BoolExpr.Compare node) {
        if (node.op() == CompareOp.EQ) {
            ValueCarrier left = valueCarrier(node.left());
            ValueCarrier right = valueCarrier(node.right());
            if (right instanceof ValueCarrier.ListValue list)
                return LoweringResult.Obligations.of(
                        new ConstraintObligation.In(pathOf(node.left()), list.items()));
            if (left instanceof ValueCarrier.ArithValue || right instanceof ValueCarrier.ArithValue)
                return LoweringResult.Obligations.of(
                        new ConstraintObligation.ArithEq(left, right, null, null, null));
            return LoweringResult.Obligations.of(new ConstraintObligation.Eq(left, right));
        }
        // the canonical CompareOp set is comparison-only; non-EQ comparisons stay as explicit
        // pure-predicate invariants carrying the canonical node
        return LoweringResult.Obligations.of(new ConstraintObligation.Invariant(node));
    }

    private LoweringResult lowerQuantifier(BoolExpr.Quantifier node) {
        ConstraintQuantifier quantifier = node.quantifier();
        ConstraintObligation body = single(lower(quantifier.body()), node);
        Selection selection = Selection.unbound(quantifier.domain());
        if (quantifier.kind() == QuantifierKind.ALL)
            return LoweringResult.Obligations.of(new ConstraintObligation.QuantifierForAll(selection,
                    quantifier.elementVar(), quantifier.elementType(), body));
        // ANY is the existential over the body; NONE is the existential over the negated body
        ConstraintObligation existsBody = quantifier.kind() == QuantifierKind.ANY ? body
                : new ConstraintObligation.Not(body);
        return LoweringResult.Obligations.of(new ConstraintObligation.QuantifierExists(selection,
                quantifier.elementVar(), quantifier.elementType(), existsBody));
    }

    private LoweringResult lowerAggregateCompare(BoolExpr.AggregateCompare node) {
        ValueCarrier aggregate = aggregateCarrier(node.kind(), node.collection());
        ValueCarrier right = valueCarrier(node.rhs());
        if (node.op() == CompareOp.EQ)
            return LoweringResult.Obligations.of(new ConstraintObligation.Eq(aggregate, right));
        return LoweringResult.Obligations.of(new ConstraintObligation.Invariant(node));
    }

    // ----- value expression kinds (10) -----

    private LoweringResult lowerValueEntry(ValueExpr node) {
        ValueCarrier carrier = valueCarrier(node);
        if (carrier instanceof ValueCarrier.ObligationValue wrapped)
            return LoweringResult.Obligations.of(wrapped.obligation());
        // pure value carriers impose no standalone proof obligation
        return LoweringResult.Obligations.empty();
    }

    /**
     * Lowers a value expression into its proof-IR carrier; throws {@link UnprovableSignal} when
     * the expression tree contains an opaque sub-expression.
     */
    private ValueCarrier valueCarrier(ValueExpr value) {
        if (value instanceof ValueExpr.Literal node)
            return new ValueCarrier.LiteralValue(node.value());
        if (value instanceof ValueExpr.Var node)
            return new ValueCarrier.VarValue(node.name());
        if (value instanceof ValueExpr.Derived node) {
            // WI9 projection face: a DECLARED pure derived property is inlined (single semantic
            // source, no new proof pipeline); an opaque declared one is UNPROVABLE(UNSUPPORTED_EXPR);
            // undeclared names keep the Derived atom (resolver-level concern, not model-declared)
            io.nop.constraint.model.ConstraintDerivedProperty declared = findDerived(node.name());
            if (declared != null) {
                if (declared.opaque() || declared.expr() == null)
                    throw new UnprovableSignal(new LoweringResult.Unprovable(
                            UnprovableReason.UNSUPPORTED_EXPR, value));
                return valueCarrier(declared.expr());
            }
            return new ValueCarrier.ObligationValue(new ConstraintObligation.Derived(node.name()));
        }
        if (value instanceof ValueExpr.Nav node)
            return new ValueCarrier.PathValue(pathOf(node));
        if (value instanceof ValueExpr.Arith node) {
            ValueCarrier left = valueCarrier(node.left());
            ValueCarrier right = valueCarrier(node.right());
            return new ValueCarrier.ArithValue(node.op().name(), left, right);
        }
        if (value instanceof ValueExpr.Select node)
            return lowerSelectCarrier(node);
        if (value instanceof ValueExpr.Aggregate node)
            return aggregateCarrier(node.kind(), node.collection());
        if (value instanceof ValueExpr.ListLiteral node) {
            List<ValueCarrier> items = valueCarriers(node.items());
            return new ValueCarrier.ListValue(items);
        }
        if (value instanceof ValueExpr.FactCall node) {
            List<ValueCarrier> args = valueCarriers(node.args());
            return new ValueCarrier.ObligationValue(
                    new ConstraintObligation.Fact(node.name(), args));
        }
        // ValueExpr.OpaqueExpr and unknown kinds are unsupported in proof
        throw new UnprovableSignal(new LoweringResult.Unprovable(UnprovableReason.UNSUPPORTED_EXPR,
                value));
    }

    private ValueCarrier lowerSelectCarrier(ValueExpr.Select node) {
        ValueCarrier domain = valueCarrier(node.domain());
        ValueCarrier projected = valueCarrier(node.value());
        ConstraintObligation where = null;
        if (node.where() != null) {
            LoweringResult lowered = lower(node.where());
            where = single(lowered, node);
        }
        return new ValueCarrier.ObligationValue(
                new ConstraintObligation.Select(domain, node.elementVar(), projected, where));
    }

    private ValueCarrier aggregateCarrier(AggregateKind kind, ValueExpr collection) {
        ValueCarrier carrier = valueCarrier(collection);
        ConstraintObligation obligation = switch (kind) {
            case COUNT -> new ConstraintObligation.Count(carrier);
            case SUM -> new ConstraintObligation.Sum(carrier);
            case MIN -> new ConstraintObligation.Min(carrier);
            case MAX -> new ConstraintObligation.Max(carrier);
        };
        return new ValueCarrier.ObligationValue(obligation);
    }

    // ----- collection check spec kinds (4) -----

    private LoweringResult lowerSpecNode(CollectionCheckSpec spec) {
        // the canonical CollectionCheck rule carries no collection expression: the check runs on
        // the current focus, so the atom's collection path is the current focus path
        String collection = focusPath;
        if (spec instanceof CollectionCheckSpec.Size node)
            return LoweringResult.Obligations.of(
                    new ConstraintObligation.Size(collection, node.minSize(), node.maxSize()));
        if (spec instanceof CollectionCheckSpec.Unique node) {
            io.nop.constraint.model.UniqueSpec unique = node.spec();
            return LoweringResult.Obligations.of(new ConstraintObligation.Unique(collection,
                    unique.key(), unique.ignoreNull(), unique.keyMissing(), unique.equivalence()));
        }
        if (spec instanceof CollectionCheckSpec.Sorted node) {
            io.nop.constraint.model.SortedSpec sorted = node.spec();
            return LoweringResult.Obligations.of(new ConstraintObligation.Sorted(collection,
                    sorted.comparator(), sorted.direction(), sorted.nullPolicy()));
        }
        if (spec instanceof CollectionCheckSpec.Distinct)
            return LoweringResult.Obligations.of(new ConstraintObligation.Distinct(collection));
        throw new IllegalStateException("Unknown CollectionCheckSpec kind: " + spec.getClass().getName());
    }

    // ----- helpers -----

    private List<ConstraintObligation> lowerRuleChildren(List<ConstraintRule> rules) {
        List<ConstraintObligation> parts = new ArrayList<>();
        for (ConstraintRule child : rules)
            parts.add(single(lower(child), child));
        return parts;
    }

    private List<ConstraintObligation> lowerBoolChildren(List<BoolExpr> terms) {
        List<ConstraintObligation> parts = new ArrayList<>();
        for (BoolExpr term : terms)
            parts.add(single(lower(term), term));
        return parts;
    }

    private List<ValueCarrier> valueCarriers(List<ValueExpr> values) {
        List<ValueCarrier> carriers = new ArrayList<>();
        for (ValueExpr value : values) {
            ValueCarrier carrier = valueCarrier(value);
            carriers.add(carrier);
        }
        return carriers;
    }

    private static ConstraintObligation single(LoweringResult result, Object node) {
        if (result instanceof LoweringResult.Unprovable unprovable)
            throw new UnprovableSignal(unprovable);
        List<ConstraintObligation> obligations = ((LoweringResult.Obligations) result).obligations();
        if (obligations.size() != 1)
            throw new IllegalStateException(
                "Lowering of a composite node must produce exactly one obligation, got "
                        + obligations.size() + " for node: " + node);
        return obligations.get(0);
    }

    /**
     * Internal control-flow signal: an unprovable child makes every enclosing composite
     * unprovable; the dispatcher turns it into the {@code Unprovable} result. Never escapes the
     * lowerer as an exception.
     */
    private static final class UnprovableSignal extends RuntimeException {

        private static final long serialVersionUID = 1L;

        final LoweringResult.Unprovable result;

        UnprovableSignal(LoweringResult.Unprovable result) {
            super(result.reason().name(), null, false, false);
            this.result = result;
        }
    }

    /**
     * Static proof path of a value expression (single or chained navigation segments, mirroring
     * the engine's diagnostic path refinement).
     */
    static String pathOf(ValueExpr value) {
        if (value instanceof ValueExpr.Var node)
            return node.name();
        if (value instanceof ValueExpr.Literal node)
            return String.valueOf(node.value());
        if (value instanceof ValueExpr.Derived node)
            return node.name();
        if (value instanceof ValueExpr.Nav node)
            return appendSegment(pathOf(node.target()), node.segment());
        if (value instanceof ValueExpr.Arith node)
            return pathOf(node.left()) + " " + node.op().name() + " " + pathOf(node.right());
        if (value instanceof ValueExpr.Select node)
            return pathOf(node.domain()) + "[]";
        if (value instanceof ValueExpr.Aggregate node)
            return node.kind().name() + "(" + pathOf(node.collection()) + ")";
        if (value instanceof ValueExpr.ListLiteral node) {
            StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < node.items().size(); i++) {
                if (i > 0)
                    sb.append(", ");
                sb.append(pathOf(node.items().get(i)));
            }
            return sb.append(']').toString();
        }
        if (value instanceof ValueExpr.FactCall node)
            return node.name();
        if (value instanceof ValueExpr.OpaqueExpr node)
            return "opaque";
        throw new IllegalStateException("Unknown ValueExpr AST node kind: "
                + value.getClass().getName());
    }

    private static String appendSegment(String base, PathSegment segment) {
        if (segment instanceof PathSegment.Property prop)
            return base.isEmpty() ? prop.name() : base + "." + prop.name();
        if (segment instanceof PathSegment.Index)
            return base + "[]";
        if (segment instanceof PathSegment.Key key)
            return base + "[" + pathOf(key.key()) + "]";
        throw new IllegalStateException("Unknown PathSegment kind: " + segment.getClass().getName());
    }
}
