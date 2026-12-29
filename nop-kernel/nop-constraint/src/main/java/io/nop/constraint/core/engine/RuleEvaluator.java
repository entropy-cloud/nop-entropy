/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.engine;

import io.nop.constraint.model.ConstraintRule;
import io.nop.constraint.model.ConstraintSet;
import io.nop.constraint.model.ValueExpr;
import io.nop.constraint.core.value.ConstraintValue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Evaluates canonical {@link ConstraintRule} nodes against the value tree, implementing the
 * composition table of design {@code ai-dev/design/nop-constraint/02-model-semantics.md} section
 * 5.2 exactly. Violations are returned per node (see {@link RuleOutcome}) so combinator diagnostics
 * can keep branch causes; the engine writes nothing to any collector.
 */
final class RuleEvaluator {

    private final EngineState st;
    private final ExprEvaluator exprs;
    private final CollectionCheckEvaluator collectionChecks;

    RuleEvaluator(EngineState st) {
        this.st = st;
        this.exprs = new ExprEvaluator(st);
        this.collectionChecks = new CollectionCheckEvaluator(st, exprs);
    }

    ExprEvaluator exprs() {
        return exprs;
    }

    /**
     * Evaluates one rule node. Every node entry is a limit yield point; exceeding depth, timeout, or
     * a FAIL_FAST-stopped state yields UNKNOWN (the caller decides how it composes).
     */
    RuleOutcome eval(ConstraintRule rule, EvalScope scope, String path) {
        if (!st.beginNode())
            return RuleOutcome.UNKNOWN;
        try {
            RuleOutcome outcome;
            if (rule instanceof ConstraintRule.Check)
                outcome = evalCheck((ConstraintRule.Check) rule, scope, path);
            else if (rule instanceof ConstraintRule.AllOf)
                outcome = evalAllOf(((ConstraintRule.AllOf) rule).rules(), scope, path);
            else if (rule instanceof ConstraintRule.AnyOf)
                outcome = evalAnyOf((ConstraintRule.AnyOf) rule, scope, path);
            else if (rule instanceof ConstraintRule.ExactlyOne)
                outcome = evalExactlyOne((ConstraintRule.ExactlyOne) rule, scope, path);
            else if (rule instanceof ConstraintRule.Not)
                outcome = evalNot((ConstraintRule.Not) rule, scope, path);
            else if (rule instanceof ConstraintRule.When)
                outcome = evalWhen((ConstraintRule.When) rule, scope, path);
            else if (rule instanceof ConstraintRule.Cases)
                outcome = evalCases((ConstraintRule.Cases) rule, scope, path);
            else if (rule instanceof ConstraintRule.Let)
                outcome = evalLet((ConstraintRule.Let) rule, scope, path);
            else if (rule instanceof ConstraintRule.Ref)
                outcome = evalRef((ConstraintRule.Ref) rule, scope, path);
            else if (rule instanceof ConstraintRule.Focus)
                outcome = evalFocus((ConstraintRule.Focus) rule, scope, path);
            else if (rule instanceof ConstraintRule.ForEach)
                outcome = evalForEach((ConstraintRule.ForEach) rule, scope, path);
            else if (rule instanceof ConstraintRule.CollectionCheck)
                outcome = collectionChecks.eval((ConstraintRule.CollectionCheck) rule, scope, path);
            else
                // Unknown AST node kinds fail fast; they are never silently SATISFIED.
                throw new IllegalStateException(
                        "Unknown ConstraintRule AST node kind: " + rule.getClass().getName());
            st.countRule(outcome.result);
            return outcome;
        } finally {
            st.endNode();
        }
    }

    private RuleOutcome evalCheck(ConstraintRule.Check rule, EvalScope scope, String path) {
        Object result = exprs.evalBool(rule.expr(), scope, path);
        if (EvalSentinels.isUnknown(result))
            return RuleOutcome.UNKNOWN;
        if ((Boolean) result)
            return RuleOutcome.SATISFIED;
        // The diagnostic path is refined by the predicate's navigation suffix (e.g. items[2].sku).
        String suffix = ExprEvaluator.navPath(rule.expr());
        String checkPath = suffix.isEmpty() ? path
                : (path.isEmpty() ? suffix : path + "." + suffix);
        Map<String, Object> params = Map.of("dataPath", checkPath);
        // Authored metadata (roadmap WI13): a check that declares any of
        // code/message/severity/constraintId gets them on the diagnostic; a check without any
        // authored value keeps the fallback code/severity and a null constraintId (current
        // behavior, pinned by tests).
        if (rule.code() == null && rule.messageKey() == null && rule.constraintId() == null
                && rule.severity() == null)
            return RuleOutcome.violated(st.violation(EngineState.CODE_CHECK,
                    "Check predicate is violated", params, checkPath, List.of(), rule));
        String code = rule.code() != null ? rule.code() : EngineState.CODE_CHECK;
        String messageKey = rule.messageKey() != null ? rule.messageKey() : code;
        return RuleOutcome.violated(st.violation(code, messageKey, params, checkPath, List.of(),
                rule, rule.severity(), rule.constraintId()));
    }

    /**
     * AllOf: any VIOLATED wins; otherwise any UNKNOWN; otherwise all-NOT_APPLICABLE (at least one
     * rule); otherwise SATISFIED. The empty AllOf is SATISFIED (nothing to violate).
     */
    RuleOutcome evalAllOf(List<ConstraintRule> rules, EvalScope scope, String path) {
        List<io.nop.constraint.model.ConstraintDiagnostic> violations = new ArrayList<>();
        boolean sawUnknown = false;
        int notApplicable = 0;
        for (ConstraintRule child : rules) {
            if (!st.canContinue())
                return partial(violations, RuleOutcome.UNKNOWN);
            st.elementDone();
            RuleOutcome outcome = eval(child, scope, path);
            if (outcome.result == io.nop.constraint.model.RuleResult.VIOLATED)
                return RuleOutcome.violated(append(violations, outcome.violations));
            if (outcome.result == io.nop.constraint.model.RuleResult.UNKNOWN)
                sawUnknown = true;
            if (outcome.result == io.nop.constraint.model.RuleResult.NOT_APPLICABLE)
                notApplicable++;
            violations = append(violations, outcome.violations);
        }
        if (sawUnknown)
            return RuleOutcome.UNKNOWN;
        if (!rules.isEmpty() && notApplicable == rules.size())
            return RuleOutcome.NOT_APPLICABLE;
        return RuleOutcome.SATISFIED;
    }

    /**
     * AnyOf: any SATISFIED wins (with all branch causes preserved on failure); otherwise any
     * UNKNOWN; otherwise all-NOT_APPLICABLE; otherwise VIOLATED with one aggregated diagnostic
     * keeping every branch cause. The empty AnyOf is VIOLATED.
     */
    RuleOutcome evalAnyOf(ConstraintRule.AnyOf anyOf, EvalScope scope, String path) {
        List<ConstraintRule> rules = anyOf.rules();
        List<io.nop.constraint.model.ConstraintDiagnostic> violations = new ArrayList<>();
        boolean sawUnknown = false;
        int notApplicable = 0;
        for (ConstraintRule child : rules) {
            if (!st.canContinue())
                return partial(violations, RuleOutcome.UNKNOWN);
            st.elementDone();
            RuleOutcome outcome = eval(child, scope, path);
            if (outcome.result == io.nop.constraint.model.RuleResult.SATISFIED)
                return RuleOutcome.SATISFIED;
            if (outcome.result == io.nop.constraint.model.RuleResult.UNKNOWN)
                sawUnknown = true;
            if (outcome.result == io.nop.constraint.model.RuleResult.NOT_APPLICABLE)
                notApplicable++;
            violations = append(violations, outcome.violations);
        }
        if (sawUnknown)
            return RuleOutcome.UNKNOWN;
        if (!rules.isEmpty() && notApplicable == rules.size())
            return RuleOutcome.NOT_APPLICABLE;
        return RuleOutcome.violated(st.violation(EngineState.CODE_ANY_OF,
                "No AnyOf branch is satisfied", Map.of("branches", rules.size()), path, violations,
                anyOf));
    }

    /**
     * ExactlyOne per the composition table: more than one SATISFIED is VIOLATED; exactly one with no
     * UNKNOWN is SATISFIED; exactly one with UNKNOWN is UNKNOWN; zero with UNKNOWN is UNKNOWN; zero
     * with all NOT_APPLICABLE is NOT_APPLICABLE; otherwise VIOLATED.
     */
    RuleOutcome evalExactlyOne(ConstraintRule.ExactlyOne exactlyOne, EvalScope scope, String path) {
        List<ConstraintRule> rules = exactlyOne.rules();
        List<io.nop.constraint.model.ConstraintDiagnostic> violations = new ArrayList<>();
        int satisfied = 0;
        int unknown = 0;
        int notApplicable = 0;
        for (ConstraintRule child : rules) {
            if (!st.canContinue())
                return partial(violations, RuleOutcome.UNKNOWN);
            st.elementDone();
            RuleOutcome outcome = eval(child, scope, path);
            switch (outcome.result) {
                case SATISFIED:
                    satisfied++;
                    break;
                case UNKNOWN:
                    unknown++;
                    break;
                case NOT_APPLICABLE:
                    notApplicable++;
                    break;
                default:
                    break;
            }
            violations = append(violations, outcome.violations);
        }
        if (satisfied > 1) {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("satisfied", satisfied);
            params.put("reason", "multiple");
            return RuleOutcome.violated(st.violation(EngineState.CODE_EXACTLY_ONE,
                    "More than one ExactlyOne branch is satisfied", params, path, violations,
                    exactlyOne));
        }
        if (satisfied == 1)
            return unknown > 0 ? RuleOutcome.UNKNOWN : RuleOutcome.SATISFIED;
        if (unknown > 0)
            return RuleOutcome.UNKNOWN;
        if (!rules.isEmpty() && notApplicable == rules.size())
            return RuleOutcome.NOT_APPLICABLE;
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("satisfied", 0);
        params.put("reason", "zero");
        return RuleOutcome.violated(st.violation(EngineState.CODE_EXACTLY_ONE,
                "No ExactlyOne branch is satisfied", params, path, violations, exactlyOne));
    }

    /**
     * Not (pure predicates only, enforced by the compiler): SATISFIED and VIOLATED flip, UNKNOWN and
     * NOT_APPLICABLE pass through. The failure diagnostic carries the origin of the negated
     * predicate.
     */
    private RuleOutcome evalNot(ConstraintRule.Not rule, EvalScope scope, String path) {
        RuleOutcome outcome = eval(rule.rule(), scope, path);
        switch (outcome.result) {
            case SATISFIED: {
                Map<String, Object> params = new LinkedHashMap<>();
                params.put("origin", String.valueOf(rule.rule()));
                return RuleOutcome.violated(st.violation(EngineState.CODE_NOT,
                        "Negated predicate is satisfied", params, path, outcome.violations, rule));
            }
            case VIOLATED:
                return RuleOutcome.SATISFIED;
            case UNKNOWN:
                return RuleOutcome.UNKNOWN;
            case NOT_APPLICABLE:
                return RuleOutcome.NOT_APPLICABLE;
            default:
                throw new IllegalStateException("Unknown rule result: " + outcome.result);
        }
    }

    /**
     * When: guard FALSE is NOT_APPLICABLE, guard UNKNOWN is UNKNOWN, guard TRUE is the body result.
     */
    private RuleOutcome evalWhen(ConstraintRule.When rule, EvalScope scope, String path) {
        Object guard = exprs.evalBool(rule.guard(), scope, path);
        if (EvalSentinels.isUnknown(guard))
            return RuleOutcome.UNKNOWN;
        if (!((Boolean) guard))
            return RuleOutcome.NOT_APPLICABLE;
        return eval(rule.body(), scope, path);
    }

    /**
     * Cases per the composition table: more than one true guard is VIOLATED; otherwise any unknown
     * guard is UNKNOWN; otherwise exactly one true guard runs its branch; zero true guards run the
     * else rule or are VIOLATED.
     */
    private RuleOutcome evalCases(ConstraintRule.Cases rule, EvalScope scope, String path) {
        int trueGuards = 0;
        boolean sawUnknown = false;
        ConstraintRule.Cases.GuardedRule matched = null;
        for (ConstraintRule.Cases.GuardedRule branch : rule.branches()) {
            if (!st.canContinue())
                return RuleOutcome.UNKNOWN;
            st.elementDone();
            Object guard = exprs.evalBool(branch.guard(), scope, path);
            if (EvalSentinels.isUnknown(guard)) {
                sawUnknown = true;
                continue;
            }
            if ((Boolean) guard) {
                trueGuards++;
                if (matched == null)
                    matched = branch;
            }
        }
        if (trueGuards > 1) {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("matched", trueGuards);
            return RuleOutcome.violated(st.violation(EngineState.CODE_CASES,
                    "More than one Cases guard is true", params, path, List.of(), rule));
        }
        if (sawUnknown)
            return RuleOutcome.UNKNOWN;
        if (matched != null)
            return eval(matched.body(), scope, path);
        if (rule.elseRule() != null)
            return eval(rule.elseRule(), scope, path);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("matched", 0);
        return RuleOutcome.violated(st.violation(EngineState.CODE_CASES,
                "No Cases guard is true and no else rule exists", params, path, List.of(), rule));
    }

    /**
     * Let is a lexical binding: the value expression is evaluated in the current scope, the body in
     * a child scope where the name shadows outer bindings.
     */
    private RuleOutcome evalLet(ConstraintRule.Let rule, EvalScope scope, String path) {
        Object value = exprs.evalValue(rule.value(), scope, path);
        EvalScope child = scope.child(scope.focus(), Map.of(rule.name(), value));
        return eval(rule.body(), child, path);
    }

    /**
     * Ref applies a named constraint set on the current focus. Arguments are evaluated in the caller
     * scope and bound in a fresh (capture-avoiding) fragment scope together with the set's declared
     * params; the rules of the set combine like AllOf. An unknown set id or a runtime fragment cycle
     * is UNKNOWN with a diagnostic.
     */
    RuleOutcome evalRef(ConstraintRule.Ref rule, EvalScope scope, String path) {
        ConstraintSet set = st.findSet(rule.setId());
        if (set == null) {
            st.addInfoDiagnostic(EngineState.CODE_REF_MISSING, "Constraint set does not exist",
                    Map.of("setId", rule.setId()), path);
            return RuleOutcome.UNKNOWN;
        }
        if (!st.enterRefSet(rule.setId()))
            return RuleOutcome.UNKNOWN; // runtime cycle guard; the compiler rejects cyclic Ref graphs
        try {
            Map<String, Object> bindings = new LinkedHashMap<>();
            bindings.putAll(set.params());
            for (Map.Entry<String, ValueExpr> arg : rule.args().entrySet())
                bindings.put(arg.getKey(), exprs.evalValue(arg.getValue(), scope, path));
            EvalScope fragmentScope = scope.fragment(scope.focus(), bindings);
            return evalAllOf(set.rules(), fragmentScope, path);
        } finally {
            st.exitRefSet(rule.setId());
        }
    }

    /**
     * Focus moves {@code $this} to the target value and prefixes the diagnostic path. Missing/Null
     * targets are NOT_APPLICABLE, non-object targets are UNKNOWN (with a diagnostic), object targets
     * evaluate the body.
     */
    private RuleOutcome evalFocus(ConstraintRule.Focus rule, EvalScope scope, String path) {
        String targetPath = ExprEvaluator.pathOf(rule.target(), path);
        Object target = exprs.evalValue(rule.target(), scope, path);
        if (EvalSentinels.isUnknown(target))
            return RuleOutcome.UNKNOWN;
        if (EvalSentinels.isMissing(target) || target == null)
            return RuleOutcome.NOT_APPLICABLE;
        ConstraintValue value = Vals.wrap(target, st);
        if (value.kind() != ConstraintValue.Kind.OBJECT && value.kind() != ConstraintValue.Kind.MAP) {
            st.addInfoDiagnostic(EngineState.CODE_FOCUS_TYPE, "Focus target is not an object",
                    Map.of("kind", value.kind().name()), targetPath);
            return RuleOutcome.UNKNOWN;
        }
        EvalScope child = scope.child(target, Map.of());
        return eval(rule.body(), child, targetPath);
    }

    /**
     * ForEach moves the focus to each element and lifts element diagnostics: Seq iterates by index,
     * Map by key (element is the value, the index variable is the key), Set in the schema's stable
     * order. Missing/Null collections are NOT_APPLICABLE, empty collections SATISFIED, element
     * results combine like AllOf.
     */
    RuleOutcome evalForEach(ConstraintRule.ForEach rule, EvalScope scope, String path) {
        Object raw = exprs.evalValue(rule.collection(), scope, path);
        if (EvalSentinels.isUnknown(raw))
            return RuleOutcome.UNKNOWN;
        if (EvalSentinels.isMissing(raw) || raw == null)
            return RuleOutcome.NOT_APPLICABLE;
        ConstraintValue collection = Vals.wrap(raw, st);
        if (!collection.isCollection()) {
            st.addInfoDiagnostic(EngineState.CODE_COLLECTION_TYPE,
                    "ForEach collection is not a collection", Map.of("kind", collection.kind().name()),
                    path);
            return RuleOutcome.UNKNOWN;
        }
        // element data paths are rooted at the collection path (e.g. items[2].sku)
        String basePath = ExprEvaluator.pathOf(rule.collection(), path);
        List<String> elementPaths = new ArrayList<>();
        List<Object> elements = new ArrayList<>();
        boolean isMap = collection.kind() == ConstraintValue.Kind.MAP;
        List<?> items = collection.elements();
        if (isMap) {
            for (Map.Entry<?, ?> entry : collection.entries()) {
                elements.add(entry.getValue());
                elementPaths.add(basePath + "[" + entry.getKey() + "]");
            }
        } else {
            for (int i = 0; i < items.size(); i++) {
                elements.add(items.get(i));
                elementPaths.add(basePath + "[" + i + "]");
            }
        }
        if (elements.isEmpty())
            return RuleOutcome.SATISFIED;
        List<io.nop.constraint.model.ConstraintDiagnostic> violations = new ArrayList<>();
        boolean sawUnknown = false;
        int notApplicable = 0;
        for (int i = 0; i < elements.size(); i++) {
            if (!st.canContinue())
                return partial(violations, RuleOutcome.UNKNOWN);
            st.elementDone();
            Object element = elements.get(i);
            Map<String, Object> bindings = new LinkedHashMap<>();
            bindings.put(rule.elementVar(), element);
            if (rule.indexVar() != null)
                bindings.put(rule.indexVar(), isMap ? keyAt(collection, i) : i);
            EvalScope elementScope = scope.child(element, bindings);
            RuleOutcome outcome = eval(rule.body(), elementScope, elementPaths.get(i));
            if (outcome.result == io.nop.constraint.model.RuleResult.VIOLATED)
                violations = append(violations, outcome.violations);
            else if (outcome.result == io.nop.constraint.model.RuleResult.UNKNOWN)
                sawUnknown = true;
            else if (outcome.result == io.nop.constraint.model.RuleResult.NOT_APPLICABLE)
                notApplicable++;
        }
        if (!violations.isEmpty())
            return RuleOutcome.violated(violations);
        if (sawUnknown)
            return RuleOutcome.UNKNOWN;
        if (notApplicable == elements.size())
            return RuleOutcome.NOT_APPLICABLE;
        return RuleOutcome.SATISFIED;
    }

    private Object keyAt(ConstraintValue collection, int position) {
        return collection.entries().get(position).getKey();
    }

    private static List<io.nop.constraint.model.ConstraintDiagnostic> append(
            List<io.nop.constraint.model.ConstraintDiagnostic> base,
            List<io.nop.constraint.model.ConstraintDiagnostic> extra) {
        if (extra.isEmpty())
            return base;
        List<io.nop.constraint.model.ConstraintDiagnostic> result = new ArrayList<>(base);
        result.addAll(extra);
        return result;
    }

    /**
     * Early-stop hook: when FAIL_FAST stopped collection, the pending UNKNOWN degrades to the
     * current partial result instead of reporting spurious unknowns for unevaluated work.
     */
    private RuleOutcome partial(List<io.nop.constraint.model.ConstraintDiagnostic> violationsSoFar,
                                RuleOutcome pending) {
        // Early stop (FAIL_FAST/timeout/depth) must never silently downgrade an UNKNOWN result; a
        // violation already found keeps its verdict, otherwise the pending result stands.
        if (!violationsSoFar.isEmpty())
            return RuleOutcome.violated(violationsSoFar);
        return pending;
    }

}
