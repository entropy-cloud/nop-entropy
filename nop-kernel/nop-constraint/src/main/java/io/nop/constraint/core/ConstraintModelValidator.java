/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core;

import io.nop.constraint.model.AggregateKind;
import io.nop.constraint.model.BoolExpr;
import io.nop.constraint.model.CollectionCheckSpec;
import io.nop.constraint.model.ConstraintFactDecl;
import io.nop.constraint.model.ConstraintDerivedProperty;
import io.nop.constraint.model.ConstraintModelDraft;
import io.nop.constraint.model.ConstraintRule;
import io.nop.constraint.model.ConstraintSet;
import io.nop.constraint.model.SourceRef;
import io.nop.constraint.model.TypeRef;
import io.nop.constraint.model.ValueExpr;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The single semantic validation pass over a canonical {@link ConstraintModelDraft}; both compile
 * entry points (DSL and programmatic draft) funnel through it. Checks performed (roadmap WI2 Scope):
 * subject/ref type assignability (DYNAMIC allowed), Ref existence/argument match/acyclicity, Not
 * purity, static expression typing (Focus target, declared-type match for derived properties),
 * FactCall/fact-declaration matching, derived dependency acyclicity/type match/opaque legality.
 * Structural checks (combinator cardinality, aggFunc whitelist, collectionCheck params, check
 * predicate count) are enforced during DSL lowering; the canonical graph cannot represent their
 * violations, except for the structural states that ARE representable (Not purity, ref graph,
 * fact/derived consistency) which are checked here.
 */
final class ConstraintModelValidator {

    private final List<ConstraintCompileError> errors;

    ConstraintModelValidator(List<ConstraintCompileError> errors) {
        this.errors = errors;
    }

    List<ConstraintCompileError> errors() {
        return errors;
    }

    void validate(ConstraintModelDraft draft) {
        Map<String, ConstraintSet> sets = new LinkedHashMap<>();
        for (ConstraintSet set : draft.getConstraintSets()) {
            ConstraintSet old = sets.put(set.id(), set);
            if (old != null) {
                addError(ConstraintCompileError.RULE_MISPLACED,
                        "duplicate constraint set id '" + set.id() + "'",
                        sourceOf(draft), set.id());
            }
        }
        Map<String, ConstraintFactDecl> facts = new LinkedHashMap<>();
        for (ConstraintFactDecl fact : draft.getFactDeclarations()) {
            facts.put(fact.name(), fact);
        }
        Map<String, ConstraintDerivedProperty> derived = new LinkedHashMap<>();
        for (ConstraintDerivedProperty property : draft.getDerivedProperties()) {
            derived.put(property.name(), property);
        }

        Context ctx = new Context(sets, facts, derived, draft);
        if (draft.getRootRule() != null)
            walkRule(draft.getRootRule(), ctx, TypeRef.of(draft.getTargetType()), new HashMap<>(),
                    new ArrayDeque<>(), new HashSet<>());
        validateDerived(draft, ctx);
    }

    private static final class Context {
        final Map<String, ConstraintSet> sets;
        final Map<String, ConstraintFactDecl> facts;
        final Map<String, ConstraintDerivedProperty> derived;
        final ConstraintModelDraft draft;

        Context(Map<String, ConstraintSet> sets, Map<String, ConstraintFactDecl> facts,
                Map<String, ConstraintDerivedProperty> derived, ConstraintModelDraft draft) {
            this.sets = sets;
            this.facts = facts;
            this.derived = derived;
            this.draft = draft;
        }
    }

    // ----- rule walk -----

    private void walkRule(ConstraintRule rule, Context ctx, TypeRef currentType,
                          Map<String, TypeRef> varTypes, Deque<String> refStack, Set<String> visitedRefCycles) {
        if (rule instanceof ConstraintRule.Check) {
            walkBool(((ConstraintRule.Check) rule).expr(), ctx, varTypes);
        } else if (rule instanceof ConstraintRule.AllOf) {
            for (ConstraintRule child : ((ConstraintRule.AllOf) rule).rules())
                walkRule(child, ctx, currentType, varTypes, refStack, visitedRefCycles);
        } else if (rule instanceof ConstraintRule.AnyOf) {
            for (ConstraintRule child : ((ConstraintRule.AnyOf) rule).rules())
                walkRule(child, ctx, currentType, varTypes, refStack, visitedRefCycles);
        } else if (rule instanceof ConstraintRule.ExactlyOne) {
            for (ConstraintRule child : ((ConstraintRule.ExactlyOne) rule).rules())
                walkRule(child, ctx, currentType, varTypes, refStack, visitedRefCycles);
        } else if (rule instanceof ConstraintRule.Not) {
            // purity: Not only accepts pure predicates (Check/AllOf/AnyOf/ExactlyOne/Not/pure Ref/Let)
            ConstraintRule inner = ((ConstraintRule.Not) rule).rule();
            if (!isPure(inner, ctx, new HashSet<>())) {
                addError(ConstraintCompileError.NOT_PURITY,
                        "not only accepts pure predicates (check/allOf/anyOf/exactlyOne/not/pure ref/let),"
                                + " but found " + inner,
                        sourceOf(ctx.draft), null);
            }
            walkRule(inner, ctx, currentType, varTypes, refStack, visitedRefCycles);
        } else if (rule instanceof ConstraintRule.When) {
            walkBool(((ConstraintRule.When) rule).guard(), ctx, varTypes);
            walkRule(((ConstraintRule.When) rule).body(), ctx, currentType, varTypes, refStack,
                    visitedRefCycles);
        } else if (rule instanceof ConstraintRule.Cases) {
            for (ConstraintRule.Cases.GuardedRule branch : ((ConstraintRule.Cases) rule).branches()) {
                walkBool(branch.guard(), ctx, varTypes);
                walkRule(branch.body(), ctx, currentType, varTypes, refStack, visitedRefCycles);
            }
            if (((ConstraintRule.Cases) rule).elseRule() != null)
                walkRule(((ConstraintRule.Cases) rule).elseRule(), ctx, currentType, varTypes, refStack,
                        visitedRefCycles);
        } else if (rule instanceof ConstraintRule.Let) {
            ConstraintRule.Let let = (ConstraintRule.Let) rule;
            walkValue(let.value(), ctx, varTypes);
            TypeRef declared = inferType(let.value(), ctx, currentType, varTypes);
            Map<String, TypeRef> innerVars = new HashMap<>(varTypes);
            innerVars.put(let.name(), declared);
            walkRule(let.body(), ctx, currentType, innerVars, refStack, visitedRefCycles);
        } else if (rule instanceof ConstraintRule.Ref) {
            walkRef((ConstraintRule.Ref) rule, ctx, currentType, varTypes, refStack, visitedRefCycles);
        } else if (rule instanceof ConstraintRule.Focus) {
            ConstraintRule.Focus focus = (ConstraintRule.Focus) rule;
            walkValue(focus.target(), ctx, varTypes);
            TypeRef targetType = inferType(focus.target(), ctx, currentType, varTypes);
            if (ConstraintExprLowerer.isScalarType(targetType)) {
                addError(ConstraintCompileError.FOCUS_TARGET_TYPE,
                        "focus target must be an object navigation, but the static type '"
                                + targetType.name() + "' is scalar",
                        sourceOf(ctx.draft), null);
            }
            walkRule(focus.body(), ctx, targetType, varTypes, refStack, visitedRefCycles);
        } else if (rule instanceof ConstraintRule.ForEach) {
            ConstraintRule.ForEach forEach = (ConstraintRule.ForEach) rule;
            walkValue(forEach.collection(), ctx, varTypes);
            Map<String, TypeRef> innerVars = new HashMap<>(varTypes);
            innerVars.put(forEach.elementVar(), TypeRef.DYNAMIC);
            walkRule(forEach.body(), ctx, TypeRef.DYNAMIC, innerVars, refStack, visitedRefCycles);
        } else if (rule instanceof ConstraintRule.CollectionCheck) {
            CollectionCheckSpec spec = ((ConstraintRule.CollectionCheck) rule).spec();
            if (spec instanceof CollectionCheckSpec.Unique) {
                walkValue(((CollectionCheckSpec.Unique) spec).spec().key(), ctx, varTypes);
            }
        } else {
            addError(ConstraintCompileError.RULE_MISPLACED,
                    "unsupported rule node kind " + rule.getClass().getSimpleName(),
                    sourceOf(ctx.draft), null);
        }
    }

    private void walkRef(ConstraintRule.Ref ref, Context ctx, TypeRef currentType,
                         Map<String, TypeRef> varTypes, Deque<String> refStack,
                         Set<String> visitedRefCycles) {
        ConstraintSet target = ctx.sets.get(ref.setId());
        if (target == null) {
            addError(ConstraintCompileError.REF_UNKNOWN_SET,
                    "ref target constraint set '" + ref.setId() + "' is not declared",
                    sourceOf(ctx.draft), ref.setId());
            return;
        }
        for (Map.Entry<String, ValueExpr> arg : ref.args().entrySet()) {
            if (!target.params().containsKey(arg.getKey())) {
                addError(ConstraintCompileError.REF_UNKNOWN_ARG,
                        "ref argument '" + arg.getKey() + "' is not a declared param of set '"
                                + ref.setId() + "'",
                        sourceOf(ctx.draft), ref.setId());
            }
            walkValue(arg.getValue(), ctx, varTypes);
        }
        for (Map.Entry<String, Object> param : target.params().entrySet()) {
            // a param without a default value must be provided by every ref
            if (param.getValue() == null && !ref.args().containsKey(param.getKey())) {
                addError(ConstraintCompileError.REF_MISSING_ARG,
                        "ref to set '" + ref.setId() + "' is missing required argument '" + param.getKey()
                                + "'",
                        sourceOf(ctx.draft), ref.setId());
            }
        }
        if (!assignable(currentType, target.subjectType())) {
            addError(ConstraintCompileError.SUBJECT_TYPE_MISMATCH,
                    "ref subject type '" + target.subjectType().name() + "' is not assignable from the"
                            + " current focus type '" + currentType.name() + "'",
                    sourceOf(ctx.draft), ref.setId());
        }
        // acyclicity of the ref graph
        if (refStack.contains(ref.setId())) {
            String cycle = String.join(" -> ", refStack) + " -> " + ref.setId();
            if (visitedRefCycles.add(cycle))
                addError(ConstraintCompileError.REF_CYCLE,
                        "constraint set ref graph contains a cycle: " + cycle,
                        sourceOf(ctx.draft), ref.setId());
            return;
        }
        refStack.push(ref.setId());
        try {
            for (ConstraintRule rule : target.rules())
                walkRule(rule, ctx, target.subjectType(), varTypes, refStack, visitedRefCycles);
        } finally {
            refStack.pop();
        }
    }

    private void walkBool(BoolExpr expr, Context ctx, Map<String, TypeRef> varTypes) {
        if (expr instanceof BoolExpr.And) {
            for (BoolExpr term : ((BoolExpr.And) expr).terms())
                walkBool(term, ctx, varTypes);
        } else if (expr instanceof BoolExpr.Or) {
            for (BoolExpr term : ((BoolExpr.Or) expr).terms())
                walkBool(term, ctx, varTypes);
        } else if (expr instanceof BoolExpr.Not) {
            walkBool(((BoolExpr.Not) expr).operand(), ctx, varTypes);
        } else if (expr instanceof BoolExpr.Compare) {
            BoolExpr.Compare compare = (BoolExpr.Compare) expr;
            walkValue(compare.left(), ctx, varTypes);
            walkValue(compare.right(), ctx, varTypes);
        } else if (expr instanceof BoolExpr.Quantifier) {
            walkValue(((BoolExpr.Quantifier) expr).quantifier().domain(), ctx, varTypes);
        } else if (expr instanceof BoolExpr.AggregateCompare) {
            walkValue(((BoolExpr.AggregateCompare) expr).collection(), ctx, varTypes);
            walkValue(((BoolExpr.AggregateCompare) expr).rhs(), ctx, varTypes);
        } else if (expr instanceof BoolExpr.Nav) {
            walkValue(((BoolExpr.Nav) expr).target(), ctx, varTypes);
        } else if (expr instanceof BoolExpr.FactBool) {
            BoolExpr.FactBool fact = (BoolExpr.FactBool) expr;
            checkFactCall(fact.name(), fact.args().size(), TypeRef.of("boolean"), ctx, varTypes);
            for (ValueExpr arg : fact.args())
                walkValue(arg, ctx, varTypes);
        }
        // Literal / Var / IsPresent / IsNull / IsMissing / TypeOf / OpaqueExpr carry no sub-values
        // beyond already-typed targets
    }

    private void walkValue(ValueExpr expr, Context ctx, Map<String, TypeRef> varTypes) {
        if (expr == null)
            return;
        if (expr instanceof ValueExpr.Nav) {
            ValueExpr.Nav nav = (ValueExpr.Nav) expr;
            walkValue(nav.target(), ctx, varTypes);
            if (nav.segment() instanceof io.nop.constraint.model.PathSegment.Index) {
                walkValue(((io.nop.constraint.model.PathSegment.Index) nav.segment()).index(), ctx, varTypes);
            } else if (nav.segment() instanceof io.nop.constraint.model.PathSegment.Key) {
                walkValue(((io.nop.constraint.model.PathSegment.Key) nav.segment()).key(), ctx, varTypes);
            }
        } else if (expr instanceof ValueExpr.Arith) {
            walkValue(((ValueExpr.Arith) expr).left(), ctx, varTypes);
            walkValue(((ValueExpr.Arith) expr).right(), ctx, varTypes);
        } else if (expr instanceof ValueExpr.Select) {
            ValueExpr.Select select = (ValueExpr.Select) expr;
            walkValue(select.domain(), ctx, varTypes);
            walkValue(select.value(), ctx, varTypes);
            if (select.where() != null)
                walkBool(select.where(), ctx, varTypes);
        } else if (expr instanceof ValueExpr.Aggregate) {
            walkValue(((ValueExpr.Aggregate) expr).collection(), ctx, varTypes);
        } else if (expr instanceof ValueExpr.ListLiteral) {
            for (ValueExpr item : ((ValueExpr.ListLiteral) expr).items())
                walkValue(item, ctx, varTypes);
        } else if (expr instanceof ValueExpr.FactCall) {
            ValueExpr.FactCall call = (ValueExpr.FactCall) expr;
            checkFactCall(call.name(), call.args().size(), call.resultType(), ctx, varTypes);
            for (ValueExpr arg : call.args())
                walkValue(arg, ctx, varTypes);
        }
    }

    private void checkFactCall(String name, int argCount, TypeRef resultType, Context ctx,
                               Map<String, TypeRef> varTypes) {
        ConstraintFactDecl decl = ctx.facts.get(name);
        if (decl == null) {
            addError(ConstraintCompileError.FACT_UNKNOWN,
                    "fact '" + name + "' is not declared in the model fact declarations",
                    sourceOf(ctx.draft), name);
            return;
        }
        if (decl.argTypes().size() != argCount) {
            addError(ConstraintCompileError.FACT_ARG_MISMATCH,
                    "fact '" + name + "' declares " + decl.argTypes().size()
                            + " arguments but was called with " + argCount,
                    sourceOf(ctx.draft), name);
        }
        if (!assignable(resultType, decl.resultType())) {
            addError(ConstraintCompileError.FACT_RESULT_MISMATCH,
                    "fact '" + name + "' declares result type '" + decl.resultType().name()
                            + "' but the call result type is '" + resultType.name() + "'",
                    sourceOf(ctx.draft), name);
        }
    }

    // ----- purity -----

    private boolean isPure(ConstraintRule rule, Context ctx, Set<ConstraintRule> visiting) {
        if (!visiting.add(rule))
            return true; // cycle-safe: treat re-entry as pure, cycles are reported separately
        if (rule instanceof ConstraintRule.Check)
            return true;
        if (rule instanceof ConstraintRule.AllOf) {
            return allPure(((ConstraintRule.AllOf) rule).rules(), ctx, visiting);
        }
        if (rule instanceof ConstraintRule.AnyOf) {
            return allPure(((ConstraintRule.AnyOf) rule).rules(), ctx, visiting);
        }
        if (rule instanceof ConstraintRule.ExactlyOne) {
            return allPure(((ConstraintRule.ExactlyOne) rule).rules(), ctx, visiting);
        }
        if (rule instanceof ConstraintRule.Not)
            return isPure(((ConstraintRule.Not) rule).rule(), ctx, visiting);
        if (rule instanceof ConstraintRule.Let)
            return isPure(((ConstraintRule.Let) rule).body(), ctx, visiting);
        if (rule instanceof ConstraintRule.Ref) {
            ConstraintSet target = ctx.sets.get(((ConstraintRule.Ref) rule).setId());
            if (target == null)
                return true; // existence reported separately
            return allPure(target.rules(), ctx, visiting);
        }
        // When / Cases / Focus / ForEach / CollectionCheck are impure
        return false;
    }

    private boolean allPure(List<ConstraintRule> rules, Context ctx, Set<ConstraintRule> visiting) {
        for (ConstraintRule rule : rules) {
            if (!isPure(rule, ctx, visiting))
                return false;
        }
        return true;
    }

    // ----- derived properties -----

    private void validateDerived(ConstraintModelDraft draft, Context ctx) {
        Map<String, List<String>> graph = new LinkedHashMap<>();
        for (ConstraintDerivedProperty property : draft.getDerivedProperties()) {
            List<String> deps = new ArrayList<>();
            for (String dependency : property.dependencies()) {
                if (!ctx.derived.containsKey(dependency)) {
                    addError(ConstraintCompileError.DERIVED_DEPENDENCY_UNKNOWN,
                            "derived property '" + property.name() + "' depends on '"
                                    + dependency + "' which is not a declared derived property",
                            sourceOf(draft), property.name());
                    continue;
                }
                ConstraintDerivedProperty target = ctx.derived.get(dependency);
                if (!property.opaque() && target.opaque()) {
                    addError(ConstraintCompileError.DERIVED_OPAQUE_ILLEGAL,
                            "non-opaque derived property '" + property.name()
                                    + "' must not depend on the opaque derived property '" + dependency + "'",
                            sourceOf(draft), property.name());
                }
                deps.add(dependency);
            }
            walkValue(property.expr(), ctx, new HashMap<>());
            // declared-type match for statically inferable value expressions
            TypeRef inferred = inferType(property.expr(), ctx, TypeRef.DYNAMIC, new HashMap<>());
            if (!assignable(inferred, property.resultType())) {
                addError(ConstraintCompileError.DERIVED_TYPE_MISMATCH,
                        "derived property '" + property.name() + "' declares result type '"
                                + property.resultType().name() + "' but the value expression has type '"
                                + inferred.name() + "'",
                        sourceOf(draft), property.name());
            }
            graph.put(property.name(), deps);
        }
        findDerivedCycles(graph);
    }

    private void findDerivedCycles(Map<String, List<String>> graph) {
        Set<String> visiting = new HashSet<>();
        Set<String> visited = new HashSet<>();
        Deque<String> stack = new ArrayDeque<>();
        for (String start : graph.keySet()) {
            if (visitDerived(start, graph, visiting, visited, stack))
                return;
        }
    }

    private boolean visitDerived(String node, Map<String, List<String>> graph, Set<String> visiting,
                                 Set<String> visited, Deque<String> stack) {
        if (visited.contains(node))
            return false;
        visiting.add(node);
        stack.push(node);
        for (String dep : graph.getOrDefault(node, List.of())) {
            if (visiting.contains(dep)) {
                List<String> cycle = new ArrayList<>(stack);
                java.util.Collections.reverse(cycle);
                addError(ConstraintCompileError.DERIVED_CYCLE,
                        "derived property dependency graph contains a cycle: "
                                + String.join(" -> ", cycle) + " -> " + dep,
                        SourceRef.NONE, dep);
                return true;
            }
            if (visitDerived(dep, graph, visiting, visited, stack))
                return true;
        }
        stack.pop();
        visiting.remove(node);
        visited.add(node);
        return false;
    }

    // ----- typing -----

    /**
     * Conservative static type inference: literal types and declared types are exact, everything
     * dynamic (navigation, variables) is {@code TypeRef.DYNAMIC}.
     */
    TypeRef inferType(ValueExpr expr, Context ctx, TypeRef currentType, Map<String, TypeRef> varTypes) {
        if (expr == null)
            return TypeRef.DYNAMIC;
        if (expr instanceof ValueExpr.Literal) {
            Object value = ((ValueExpr.Literal) expr).value();
            if (value instanceof Boolean)
                return TypeRef.of("boolean");
            if (value instanceof String)
                return TypeRef.of("string");
            if (value instanceof Integer || value instanceof Long)
                return TypeRef.of("int");
            if (value instanceof Double || value instanceof Float)
                return TypeRef.of("double");
            return TypeRef.DYNAMIC;
        }
        if (expr instanceof ValueExpr.Var) {
            String name = ((ValueExpr.Var) expr).name();
            if ("$this".equals(name))
                return currentType;
            TypeRef declared = varTypes.get(name);
            return declared == null ? TypeRef.DYNAMIC : declared;
        }
        if (expr instanceof ValueExpr.Derived) {
            ConstraintDerivedProperty property = ctx.derived.get(((ValueExpr.Derived) expr).name());
            return property == null ? TypeRef.DYNAMIC : property.resultType();
        }
        if (expr instanceof ValueExpr.Aggregate) {
            return ((ValueExpr.Aggregate) expr).kind() == AggregateKind.COUNT
                    ? TypeRef.of("int") : TypeRef.DYNAMIC;
        }
        return TypeRef.DYNAMIC;
    }

    private static boolean assignable(TypeRef from, TypeRef to) {
        if (from == null || to == null)
            return true;
        return from.dynamic() || to.dynamic() || from.equals(to);
    }

    private SourceRef sourceOf(ConstraintModelDraft draft) {
        return draft.getSource() == null ? SourceRef.NONE : draft.getSource();
    }

    private void addError(String code, String message, SourceRef source, String path) {
        errors.add(new ConstraintCompileError(code, message, source, path));
    }
}
