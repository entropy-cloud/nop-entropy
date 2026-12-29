/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core;

import io.nop.api.core.util.SourceLocation;
import io.nop.core.resource.component.AbstractComponentModel;
import io.nop.constraint.model.AggregateKind;
import io.nop.constraint.model.CollectionCheckSpec;
import io.nop.constraint.model.ConstraintSeverity;
import io.nop.constraint.model.ConstraintModelDraft;
import io.nop.constraint.model.ConstraintModelBuilder;
import io.nop.constraint.model.ConstraintRule;
import io.nop.constraint.model.KeyEquivalence;
import io.nop.constraint.model.KeyMissingPolicy;
import io.nop.constraint.model.PathSegment;
import io.nop.constraint.model.ConstraintModels;
import io.nop.constraint.model.ConstraintSet;
import io.nop.constraint.model.SourceRef;
import io.nop.constraint.model.TypeRef;
import io.nop.constraint.model.ValueExpr;
import io.nop.constraint.model.dsl.ConstraintAggregateDsl;
import io.nop.constraint.model.dsl.ConstraintDerivedPropertyDsl;
import io.nop.constraint.model.dsl.ConstraintDslModel;
import io.nop.constraint.model.dsl.ConstraintExprDsl;
import io.nop.constraint.model.dsl.ConstraintFactDsl;
import io.nop.constraint.model.dsl.ConstraintParamDsl;
import io.nop.constraint.model.dsl.ConstraintRuleDsl;
import io.nop.constraint.model.dsl.ConstraintSelectDsl;
import io.nop.constraint.model.dsl.ConstraintSetDsl;
import io.nop.constraint.model.dsl.RefArgsDsl;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.Iterator;
import java.util.function.Function;

/**
 * Internal single lowering pass from the {@link ConstraintDslModel} authoring DTO to a
 * {@link ConstraintModelDraft} built exclusively through the public {@link ConstraintModelBuilder}
 * node factories. Structural/semantic errors are appended to the shared error list; the lowering
 * itself never throws — the compiler decides fail-fast vs collected reporting.
 *
 * <p>Attribute-shorthand notes: {@code when=} / {@code expr=} attributes are structurally rejected
 * by the xdef layer before this pass runs (see TestConstraintModelParse); the canonical draft has no
 * representation for them, so there is nothing left to defend here. The same holds for multiple
 * {@code <when>} children, which the xdef rejects structurally.</p>
 */
final class ConstraintDslLowerer {

    private final List<ConstraintCompileError> errors;
    private final SourceRef defaultSource;
    // Rule-lowering stack used for authored metadata inheritance (roadmap WI13): a check node
    // inherits undeclared id/code/message/severity attributes from the nearest enclosing rule node
    // that declares them. Entry order is outermost-first, so the top of the stack is the node
    // currently being lowered.
    private final Deque<ConstraintRuleDsl> ruleStack = new ArrayDeque<>();

    ConstraintDslLowerer(List<ConstraintCompileError> errors, SourceRef defaultSource) {
        this.errors = errors;
        this.defaultSource = defaultSource;
    }

    /**
     * Lowers the whole authoring model. Returns the draft even when errors were collected; the
     * caller must not assemble a canonical plan from an errored draft.
     */
    ConstraintModelDraft lowerModel(ConstraintDslModel model) {
        ConstraintModelDraft draft = new ConstraintModelDraft();
        if (model.getTargetType() == null) {
            addError(ConstraintCompileError.MODEL_ROOT_RULE,
                    "constraint model targetType must be declared", source(model), null);
            return draft;
        }
        draft.setTargetType(model.getTargetType());
        if (model.getSchema() != null)
            draft.setSchema(model.getSchema());
        draft.setSource(model.getLocation() == null ? defaultSource
                : SourceRef.of(model.getLocation().getPath(), model.getLocation().getLine(),
                model.getLocation().getCol()));

        if (model.getRules().size() != 1) {
            addError(ConstraintCompileError.MODEL_ROOT_RULE,
                    "constraint model must declare exactly one top-level rule, but found "
                            + model.getRules().size(),
                    source(model), null);
            return draft;
        }

        ConstraintRuleDsl root = model.getRules().get(0);

        // declaration scope used by expression lowering
        Set<String> names = new HashSet<>(Arrays.asList("$this", "$root"));
        for (ConstraintParamDsl param : model.getParams()) {
            if (param.getName() != null)
                names.add(param.getName());
        }
        for (ConstraintDerivedPropertyDsl derived : model.getDerivedProperties()) {
            if (derived.getName() != null)
                names.add(derived.getName());
        }
        ConstraintExprLowerer.Scope scope = new ConstraintExprLowerer.Scope(names, TypeRef.of(model.getTargetType()));

        for (ConstraintParamDsl param : model.getParams()) {
            draft.putParam(param.getName(), literalValue(param.getDefaultValue()));
        }

        for (ConstraintFactDsl fact : model.getFacts()) {
            draft.addFactDeclaration(ConstraintModelBuilder.factDecl(fact.getName(),
                    fact.getArgTypes() == null ? List.of() : fact.getArgTypes(),
                    typeRefOf(fact.getResultType()), fact.isAsync()));
        }

        for (ConstraintDerivedPropertyDsl derived : model.getDerivedProperties()) {
            ValueExpr value = lowerDerivedValue(derived, scope);
            draft.addDerivedProperty(ConstraintModelBuilder.derivedProperty(derived.getName(),
                    typeRefOf(derived.getSourceType()), typeRefOf(derived.getResultType()), value,
                    derived.getDependencies() == null ? List.of() : derived.getDependencies(),
                    derived.isOpaque()));
        }

        // fragments first so Ref targets exist during rule lowering bookkeeping
        Map<String, ConstraintSetDsl> setDecls = new LinkedHashMap<>();
        for (ConstraintSetDsl set : model.getFragments()) {
            if (set.getId() == null) {
                addError(ConstraintCompileError.RULE_MISPLACED,
                        "constraint set fragment must declare an id", source(set), null);
                continue;
            }
            setDecls.put(set.getId(), set);
        }
        for (Map.Entry<String, ConstraintSetDsl> entry : setDecls.entrySet()) {
            ConstraintSetDsl set = entry.getValue();
            Map<String, Object> params = new LinkedHashMap<>();
            Set<String> localNames = new HashSet<>(names);
            for (ConstraintParamDsl param : set.getParams()) {
                if (param.getName() != null) {
                    params.put(param.getName(), literalValue(param.getDefaultValue()));
                    localNames.add(param.getName());
                }
            }
            List<ConstraintRule> rules = new ArrayList<>();
            ConstraintExprLowerer.Scope setScope = new ConstraintExprLowerer.Scope(localNames,
                    typeRefOf(set.getSubjectType()));
            for (ConstraintRuleDsl ruleDsl : set.getRules()) {
                ConstraintRule rule = lowerRule(ruleDsl, setScope, entry.getKey(), false);
                if (rule != null)
                    rules.add(rule);
            }
            draft.addConstraintSet(ConstraintModels.setOf(set.getId(),
                    typeRefOf(set.getSubjectType()), params, rules));
        }

        ConstraintRule rootRule = lowerRule(root, scope, null, false);
        if (rootRule != null)
            draft.setRootRule(rootRule);
        return draft;
    }

    // ----- rule lowering -----

    private ConstraintRule lowerRule(ConstraintRuleDsl rule, ConstraintExprLowerer.Scope scope,
                                     String setId, boolean inCases) {
        String type = rule.getType() == null ? ConstraintRuleDsl.TYPE_CONSTRAINT : rule.getType();
        SourceRef loc = source(rule);
        String path = path(setId, rule);
        ruleStack.push(rule);
        try {
            switch (type) {
                case ConstraintRuleDsl.TYPE_CONSTRAINT:
                    return lowerConstraint(rule, scope, setId, loc, path);
                case ConstraintRuleDsl.TYPE_CHECK:
                    return lowerCheck(rule, scope, setId, loc, path);
                case ConstraintRuleDsl.TYPE_ALL_OF:
                    return lowerCombinator(ConstraintRuleDsl.TYPE_ALL_OF, rule.getAllOf(), rule, scope,
                            setId, inCases, loc, path);
                case ConstraintRuleDsl.TYPE_ANY_OF:
                    return lowerCombinator(ConstraintRuleDsl.TYPE_ANY_OF, rule.getAnyOf(), rule, scope,
                            setId, inCases, loc, path);
                case ConstraintRuleDsl.TYPE_EXACTLY_ONE:
                    return lowerCombinator(ConstraintRuleDsl.TYPE_EXACTLY_ONE, rule.getExactlyOne(), rule,
                            scope, setId, inCases, loc, path);
                case ConstraintRuleDsl.TYPE_NOT:
                    return lowerNot(rule, scope, setId, loc, path);
                case ConstraintRuleDsl.TYPE_CASES:
                    return lowerCases(rule, scope, setId, loc, path);
                case ConstraintRuleDsl.TYPE_LET:
                    return lowerLet(rule, scope, setId, loc, path);
                case ConstraintRuleDsl.TYPE_REF:
                    return lowerRef(rule, scope, setId, loc, path);
                case ConstraintRuleDsl.TYPE_FOCUS:
                    return lowerFocus(rule, scope, setId, loc, path);
                case ConstraintRuleDsl.TYPE_FOR_EACH:
                    return lowerForEach(rule, scope, setId, loc, path);
                case ConstraintRuleDsl.TYPE_COLLECTION_CHECK:
                    return lowerCollectionCheck(rule, scope, setId, loc, path);
                case ConstraintRuleDsl.TYPE_CASE:
                case ConstraintRuleDsl.TYPE_ELSE:
                    addError(ConstraintCompileError.RULE_MISPLACED,
                            "rule node '" + type + "' is only allowed inside a <cases> block", loc, path);
                    return null;
                default:
                    addError(ConstraintCompileError.RULE_MISPLACED,
                            "unknown rule node type '" + type + "'", loc, path);
                    return null;
            }
        } finally {
            ruleStack.pop();
        }
    }

    /**
     * The model root rule node: a guard plus exactly one body child (the actual combinator or
     * check). As a defensive fallback, a root node carrying a predicate child directly is treated
     * as an atomic check.
     */
    private ConstraintRule lowerConstraint(ConstraintRuleDsl rule, ConstraintExprLowerer.Scope scope,
                                           String setId, SourceRef loc, String path) {
        List<ConstraintRuleDsl> bodies = rule.bodyChildren();
        if (bodies.size() == 1) {
            ConstraintRule body = lowerRule(bodies.get(0), scope, setId, false);
            return body == null ? null : withGuard(rule, body, scope, setId, loc, path);
        }
        if (rule.getExpr() != null || rule.getFilter() != null)
            return lowerCheck(rule, scope, setId, loc, path);
        addError(ConstraintCompileError.RULE_BODY_COUNT,
                "constraint requires exactly one body rule, but found " + bodies.size(), loc, path);
        return null;
    }

    private ConstraintRule lowerCheck(ConstraintRuleDsl rule, ConstraintExprLowerer.Scope scope,
                                      String setId, SourceRef loc, String path) {
        int predicates = (rule.getExpr() != null ? 1 : 0) + (rule.getFilter() != null ? 1 : 0);
        if (predicates != 1) {
            addError(ConstraintCompileError.CHECK_PREDICATE_COUNT,
                    "check requires exactly one <expr> or <filter> predicate child, but found " + predicates,
                    loc, path);
            return null;
        }
        io.nop.constraint.model.BoolExpr predicate;
        if (rule.getExpr() != null) {
            predicate = lowerBoolSource(rule.getExpr().getBody(), rule.getExpr().getResultType(),
                    source(rule.getExpr()), path, scope);
        } else {
            ConstraintFilterLowerer.SourceCtx filterCtx = new FixedSourceCtx(loc, path);
            predicate = ConstraintFilterLowerer.toBoolExpr(rule.getFilter(), filterCtx);
        }
        if (predicate == null)
            return null;
        // Authored metadata (roadmap WI13): check-level attributes override the enclosing rule
        // node's declarations; undeclared attributes inherit per-attribute from the nearest
        // enclosing rule node that declares them.
        String constraintId = inheritAuthored(rule.getId(), ConstraintRuleDsl::getId);
        String code = inheritAuthored(rule.getCode(), ConstraintRuleDsl::getCode);
        String messageKey = inheritAuthored(rule.getMessage(), ConstraintRuleDsl::getMessage);
        ConstraintSeverity severity = parseSeverity(
                inheritAuthored(rule.getSeverity(), ConstraintRuleDsl::getSeverity), loc, path);
        ConstraintRule check = ConstraintModelBuilder.check(predicate, constraintId, code, messageKey,
                severity);
        return withGuard(rule, check, scope, setId, loc, path);
    }

    /**
     * Authored metadata resolution (roadmap WI13): the check node's own attribute wins; a null
     * attribute inherits the nearest enclosing rule node's declaration (innermost-out). The
     * constraint-set level has no authored metadata surface, so the inheritance chain ends at the
     * enclosing rule node.
     */
    private String inheritAuthored(String own, Function<ConstraintRuleDsl, String> getter) {
        if (own != null)
            return own;
        // iterator() walks head-first: the head is the most recently pushed node, so the first
        // element is the check node itself and the walk is innermost-out as documented.
        Iterator<ConstraintRuleDsl> ancestors = ruleStack.iterator();
        if (ancestors.hasNext())
            ancestors.next();
        while (ancestors.hasNext()) {
            String inherited = getter.apply(ancestors.next());
            if (inherited != null)
                return inherited;
        }
        return null;
    }

    /**
     * Parses the authored severity attribute. An unknown value is a compile error, never a silent
     * fallback (roadmap WI13).
     */
    private ConstraintSeverity parseSeverity(String value, SourceRef loc, String path) {
        if (value == null)
            return null;
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        try {
            return ConstraintSeverity.valueOf(normalized);
        } catch (IllegalArgumentException e) {
            addError(ConstraintCompileError.AUTHORED_METADATA_ILLEGAL,
                    "unknown check severity '" + value + "' (expected ERROR, WARN or INFO)", loc,
                    path);
            return null;
        }
    }

    private ConstraintRule lowerCombinator(String kind, List<ConstraintRuleDsl> children,
                                           ConstraintRuleDsl rule, ConstraintExprLowerer.Scope scope,
                                           String setId, boolean inCases, SourceRef loc, String path) {
        if (children == null || children.isEmpty()) {
            addError(ConstraintCompileError.RULE_EMPTY_COMBINATOR,
                    "combinator '" + kind + "' requires at least one child rule", loc, path);
            return null;
        }
        List<ConstraintRule> lowered = new ArrayList<>(children.size());
        for (ConstraintRuleDsl child : children) {
            ConstraintRule item = lowerRule(child, scope, setId, inCases);
            if (item != null)
                lowered.add(item);
        }
        ConstraintRule combined;
        switch (kind) {
            case ConstraintRuleDsl.TYPE_ALL_OF:
                combined = ConstraintModelBuilder.allOf(lowered);
                break;
            case ConstraintRuleDsl.TYPE_ANY_OF:
                combined = ConstraintModelBuilder.anyOf(lowered);
                break;
            default:
                combined = ConstraintModelBuilder.exactlyOne(lowered);
                break;
        }
        return withGuard(rule, combined, scope, setId, loc, path);
    }

    private ConstraintRule lowerNot(ConstraintRuleDsl rule, ConstraintExprLowerer.Scope scope,
                                    String setId, SourceRef loc, String path) {
        List<ConstraintRuleDsl> bodies = rule.bodyChildren();
        if (bodies.size() != 1) {
            addError(ConstraintCompileError.RULE_BODY_COUNT,
                    "not requires exactly one body rule, but found " + bodies.size(), loc, path);
            return null;
        }
        ConstraintRule body = lowerRule(bodies.get(0), scope, setId, false);
        if (body == null)
            return null;
        return ConstraintModelBuilder.notRule(body);
    }

    private ConstraintRule lowerCases(ConstraintRuleDsl rule, ConstraintExprLowerer.Scope scope,
                                      String setId, SourceRef loc, String path) {
        List<ConstraintRuleDsl> entries = rule.getCases();
        if (entries == null || entries.isEmpty()) {
            addError(ConstraintCompileError.CASES_EMPTY,
                    "cases requires at least one <case> branch", loc, path);
            return null;
        }
        List<ConstraintRule.Cases.GuardedRule> branches = new ArrayList<>();
        ConstraintRule elseRule = null;
        for (ConstraintRuleDsl entry : entries) {
            boolean isElse = ConstraintRuleDsl.TYPE_ELSE.equals(entry.getType());
            if (!isElse && !ConstraintRuleDsl.TYPE_CASE.equals(entry.getType())) {
                addError(ConstraintCompileError.CASE_ILLEGAL,
                        "cases entries must be <case> or <else> nodes, but found '"
                                + entry.getType() + "'", source(entry), path(setId, entry));
                continue;
            }
            List<ConstraintRuleDsl> bodies = entry.bodyChildren();
            if (bodies.size() != 1) {
                addError(ConstraintCompileError.CASE_ILLEGAL,
                        (isElse ? "else" : "case") + " requires exactly one body rule, but found "
                                + bodies.size(),
                        source(entry), path(setId, entry));
                continue;
            }
            ConstraintRule body = lowerRule(bodies.get(0), scope, setId, true);
            if (body == null)
                continue;
            if (isElse) {
                if (elseRule != null) {
                    addError(ConstraintCompileError.CASE_ILLEGAL,
                            "cases accepts at most one <else> branch", source(entry), path(setId, entry));
                    continue;
                }
                elseRule = body;
            } else {
                if (entry.getWhen() == null) {
                    addError(ConstraintCompileError.CASE_ILLEGAL,
                            "case branch requires a <when> guard", source(entry), path(setId, entry));
                    continue;
                }
                io.nop.constraint.model.BoolExpr guard = lowerBoolSource(entry.getWhen().getBody(),
                        entry.getWhen().getResultType(), source(entry.getWhen()), path(setId, entry), scope);
                if (guard == null)
                    continue;
                branches.add(ConstraintModelBuilder.guarded(guard, body));
            }
        }
        if (branches.isEmpty() && elseRule == null) {
            addError(ConstraintCompileError.CASES_EMPTY,
                    "cases produced no valid branches", loc, path);
            return null;
        }
        return withGuard(rule, ConstraintModelBuilder.cases(branches, elseRule), scope, setId, loc, path);
    }

    private ConstraintRule lowerLet(ConstraintRuleDsl rule, ConstraintExprLowerer.Scope scope,
                                    String setId, SourceRef loc, String path) {
        if (rule.getName() == null || rule.getExpr() == null) {
            addError(ConstraintCompileError.LET_ILLEGAL,
                    "let requires a name attribute and an <expr> value", loc, path);
            return null;
        }
        List<ConstraintRuleDsl> bodies = rule.bodyChildren();
        if (bodies.size() != 1) {
            addError(ConstraintCompileError.RULE_BODY_COUNT,
                    "let requires exactly one body rule, but found " + bodies.size(), loc, path);
            return null;
        }
        ValueExpr value = lowerValueSource(rule.getExpr().getBody(), rule.getExpr().getResultType(),
                source(rule.getExpr()), path, scope);
        ConstraintExprLowerer.Scope innerScope = extendScope(scope, rule.getName());
        ConstraintRule body = lowerRule(bodies.get(0), innerScope, setId, false);
        if (body == null)
            return null;
        return ConstraintModelBuilder.letRule(rule.getName(), value, body);
    }

    private ConstraintRule lowerRef(ConstraintRuleDsl rule, ConstraintExprLowerer.Scope scope,
                                    String setId, SourceRef loc, String path) {
        if (rule.getSet() == null) {
            addError(ConstraintCompileError.REF_ILLEGAL,
                    "ref requires a set attribute naming the referenced constraint set", loc, path);
            return null;
        }
        Map<String, ValueExpr> args = new LinkedHashMap<>();
        if (rule.getArgs() != null) {
            for (RefArgsDsl arg : rule.getArgs()) {
                if (arg == null || arg.getName() == null) {
                    addError(ConstraintCompileError.REF_ILLEGAL,
                            "ref argument must declare a name", source(arg), path);
                    continue;
                }
                ValueExpr value = lowerValueSource(arg.getBody(), null, source(arg), path, scope);
                args.put(arg.getName(), value);
            }
        }
        return withGuard(rule, ConstraintModelBuilder.ref(rule.getSet(), args), scope, setId, loc, path);
    }

    private ConstraintRule lowerFocus(ConstraintRuleDsl rule, ConstraintExprLowerer.Scope scope,
                                      String setId, SourceRef loc, String path) {
        if (rule.getTarget() == null) {
            addError(ConstraintCompileError.FOCUS_ILLEGAL,
                    "focus requires a target attribute with a navigation path", loc, path);
            return null;
        }
        List<ConstraintRuleDsl> bodies = rule.bodyChildren();
        if (bodies.size() != 1) {
            addError(ConstraintCompileError.RULE_BODY_COUNT,
                    "focus requires exactly one body rule, but found " + bodies.size(), loc, path);
            return null;
        }
        ValueExpr target = lowerValueSource(rule.getTarget(), null, loc, path, scope);
        ConstraintRule body = lowerRule(bodies.get(0), scope, setId, false);
        if (body == null)
            return null;
        return ConstraintModelBuilder.focus(target, body);
    }

    private ConstraintRule lowerForEach(ConstraintRuleDsl rule, ConstraintExprLowerer.Scope scope,
                                        String setId, SourceRef loc, String path) {
        if (rule.getCollection() == null || rule.getVar() == null) {
            addError(ConstraintCompileError.FOR_EACH_ILLEGAL,
                    "forEach requires collection and var attributes", loc, path);
            return null;
        }
        List<ConstraintRuleDsl> bodies = rule.bodyChildren();
        if (bodies.size() != 1) {
            addError(ConstraintCompileError.RULE_BODY_COUNT,
                    "forEach requires exactly one body rule, but found " + bodies.size(), loc, path);
            return null;
        }
        ValueExpr collection = lowerValueSource(rule.getCollection(), null, loc, path, scope);
        ConstraintExprLowerer.Scope innerScope = extendScope(scope, rule.getVar());
        ConstraintRule body = lowerRule(bodies.get(0), innerScope, setId, false);
        if (body == null)
            return null;
        // the forEach <filter> child is lowered to a guard wrapping the loop body
        if (rule.getFilter() != null) {
            ConstraintFilterLowerer.SourceCtx filterCtx = new FixedSourceCtx(loc, path);
            io.nop.constraint.model.BoolExpr guard = ConstraintFilterLowerer.toBoolExpr(rule.getFilter(),
                    filterCtx);
            if (guard != null)
                body = ConstraintModelBuilder.whenRule(guard, body);
        }
        return ConstraintModelBuilder.forEach(collection, rule.getVar(), rule.getIndex(), body);
    }

    private ConstraintRule lowerCollectionCheck(ConstraintRuleDsl rule, ConstraintExprLowerer.Scope scope,
                                                String setId, SourceRef loc, String path) {
        if (rule.getCollection() == null) {
            addError(ConstraintCompileError.COLLECTION_CHECK_ILLEGAL,
                    "collectionCheck requires a collection attribute", loc, path);
            return null;
        }
        String kind = rule.getKind() == null ? "" : rule.getKind().toLowerCase(Locale.ROOT);
        ValueExpr collection = lowerValueSource(rule.getCollection(), null, loc, path, scope);
        CollectionCheckSpec spec;
        switch (kind) {
            case "size": {
                if (rule.getMin() == null && rule.getMax() == null) {
                    addError(ConstraintCompileError.COLLECTION_CHECK_ILLEGAL,
                            "collectionCheck kind 'size' requires min and/or max", loc, path);
                    return null;
                }
                if (rule.getKey() != null || rule.getOp() != null || rule.getValue() != null
                        || rule.getComparator() != null) {
                    addError(ConstraintCompileError.COLLECTION_CHECK_ILLEGAL,
                            "collectionCheck kind 'size' does not accept key/op/value/comparator params",
                            loc, path);
                    return null;
                }
                spec = ConstraintModelBuilder.sizeSpec(rule.getMin(), rule.getMax());
                break;
            }
            case "unique": {
                if (rule.getKey() == null) {
                    addError(ConstraintCompileError.COLLECTION_CHECK_ILLEGAL,
                            "collectionCheck kind 'unique' requires a key attribute", loc, path);
                    return null;
                }
                if (rule.getMin() != null || rule.getMax() != null || rule.getComparator() != null) {
                    addError(ConstraintCompileError.COLLECTION_CHECK_ILLEGAL,
                            "collectionCheck kind 'unique' does not accept min/max/comparator params",
                            loc, path);
                    return null;
                }
                ValueExpr key = lowerValueSource(rule.getKey(), null, loc, path, scope);
                spec = ConstraintModelBuilder.uniqueCheck(ConstraintModelBuilder.uniqueSpec(key,
                        rule.isIgnoreNull(), enumOf(KeyMissingPolicy.class, rule.getKeyMissing(),
                                KeyMissingPolicy.VIOLATION, ConstraintCompileError.COLLECTION_CHECK_ILLEGAL,
                                "keyMissing", loc, path),
                        enumOf(KeyEquivalence.class, rule.getEquivalence(), KeyEquivalence.VALUE,
                                ConstraintCompileError.COLLECTION_CHECK_ILLEGAL, "equivalence", loc, path)));
                break;
            }
            case "sorted": {
                if (rule.getComparator() == null) {
                    addError(ConstraintCompileError.COLLECTION_CHECK_ILLEGAL,
                            "collectionCheck kind 'sorted' requires a comparator attribute", loc, path);
                    return null;
                }
                if (rule.getKey() != null || rule.getMin() != null || rule.getMax() != null) {
                    addError(ConstraintCompileError.COLLECTION_CHECK_ILLEGAL,
                            "collectionCheck kind 'sorted' does not accept key/min/max params", loc, path);
                    return null;
                }
                io.nop.constraint.model.SortComparator comparator =
                        enumOf(io.nop.constraint.model.SortComparator.class, rule.getComparator(), null,
                                ConstraintCompileError.COLLECTION_CHECK_ILLEGAL, "comparator", loc, path);
                io.nop.constraint.model.SortDirection direction =
                        enumOf(io.nop.constraint.model.SortDirection.class, rule.getDirection(),
                                io.nop.constraint.model.SortDirection.ASC,
                                ConstraintCompileError.COLLECTION_CHECK_ILLEGAL, "direction", loc, path);
                io.nop.constraint.model.SortNullPolicy nullPolicy =
                        enumOf(io.nop.constraint.model.SortNullPolicy.class, rule.getNullPolicy(),
                                io.nop.constraint.model.SortNullPolicy.IGNORE,
                                ConstraintCompileError.COLLECTION_CHECK_ILLEGAL, "nullPolicy", loc, path);
                spec = ConstraintModelBuilder.sortedCheck(ConstraintModelBuilder.sortedSpec(comparator,
                        direction, nullPolicy));
                break;
            }
            case "distinct": {
                if (rule.getKey() != null || rule.getMin() != null || rule.getMax() != null
                        || rule.getComparator() != null) {
                    addError(ConstraintCompileError.COLLECTION_CHECK_ILLEGAL,
                            "collectionCheck kind 'distinct' does not accept key/min/max/comparator params",
                            loc, path);
                    return null;
                }
                spec = ConstraintModelBuilder.distinctCheck();
                break;
            }
            default:
                addError(ConstraintCompileError.COLLECTION_CHECK_ILLEGAL,
                        "unknown collectionCheck kind '" + rule.getKind()
                                + "'; expected size/unique/sorted/distinct", loc, path);
                return null;
        }
        ConstraintRule check = ConstraintModelBuilder.collectionCheck(spec);
        return withGuard(rule, check, scope, setId, loc, path);
    }

    /**
     * Wraps the lowered rule into a {@code When(guard, body)} when the node carries a
     * {@code <when>} guard child (rule-level and check-level guards share this path).
     */
    private ConstraintRule withGuard(ConstraintRuleDsl rule, ConstraintRule body,
                                     ConstraintExprLowerer.Scope scope, String setId, SourceRef loc,
                                     String path) {
        if (rule.getWhen() == null)
            return body;
        io.nop.constraint.model.BoolExpr guard = lowerBoolSource(rule.getWhen().getBody(),
                rule.getWhen().getResultType(), source(rule.getWhen()), path(setId, rule), scope);
        if (guard == null)
            return body;
        return ConstraintModelBuilder.whenRule(guard, body);
    }

    // ----- derived property value lowering -----

    private ValueExpr lowerDerivedValue(ConstraintDerivedPropertyDsl derived,
                                        ConstraintExprLowerer.Scope scope) {
        SourceRef loc = source(derived);
        String path = derived.getName();
        int values = (derived.getExpr() != null ? 1 : 0) + (derived.getSelect() != null ? 1 : 0)
                + (derived.getAggregate() != null ? 1 : 0);
        if (values != 1) {
            addError(ConstraintCompileError.DERIVED_VALUE_MISSING,
                    "derivedProperty '" + derived.getName()
                            + "' requires exactly one <expr>/<select>/<aggregate> value child, but found "
                            + values,
                    loc, path);
            return opaque("", derived.getResultType());
        }
        if (derived.getExpr() != null) {
            return lowerValueSource(derived.getExpr().getBody(), derived.getExpr().getResultType(),
                    source(derived.getExpr()), path, scope);
        }
        if (derived.getSelect() != null) {
            ConstraintSelectDsl select = derived.getSelect();
            ValueExpr domain = lowerValueSource(select.getDomain(), null, source(select), path, scope);
            if (domain instanceof ValueExpr.Literal) {
                addError(ConstraintCompileError.SELECT_BINDER,
                        "select domain must be a collection navigation, not a literal", source(select), path);
                return opaque("", derived.getResultType());
            }
            if (select.getVar() == null) {
                addError(ConstraintCompileError.SELECT_BINDER,
                        "select requires a var attribute for the element binder", source(select), path);
                return opaque("", derived.getResultType());
            }
            ValueExpr binder;
            if (select.getExpr() != null && select.getExpr().getBody() != null) {
                binder = lowerValueSource(select.getExpr().getBody(), select.getExpr().getResultType(),
                        source(select.getExpr()), path, extendScope(scope, select.getVar()));
            } else {
                binder = ConstraintModelBuilder.valVar(select.getVar());
            }
            io.nop.constraint.model.BoolExpr where = null;
            if (select.getFilter() != null) {
                ConstraintFilterLowerer.SourceCtx filterCtx = new FixedSourceCtx(source(select), path);
                where = ConstraintFilterLowerer.toBoolExpr(select.getFilter(), filterCtx);
            }
            return ConstraintModelBuilder.select(domain, select.getVar(), binder, where);
        }
        return lowerAggregate(derived.getAggregate(), derived.getResultType(), scope);
    }

    private ValueExpr lowerAggregate(ConstraintAggregateDsl aggregate, String resultType,
                                     ConstraintExprLowerer.Scope scope) {
        SourceRef loc = source(aggregate);
        String path = aggregate.getName();
        AggregateKind kind = enumOf(AggregateKind.class, aggregate.getAggFunc(), null,
                ConstraintCompileError.AGG_FUNC_ILLEGAL, "aggFunc", loc, path);
        if (kind == null)
            return opaque("", resultType);
        if (aggregate.getFormula() != null) {
            // formula is an opaque value expression by definition
            return opaque(aggregate.getFormula(), resultType);
        }
        ValueExpr collection;
        if (aggregate.getSourceField() != null) {
            collection = ConstraintModelBuilder.valNav(ConstraintModelBuilder.valVar("$this"),
                    ConstraintModelBuilder.prop(aggregate.getSourceField()));
        } else {
            collection = ConstraintModelBuilder.valVar("$this");
        }
        if (aggregate.getFilter() != null) {
            ConstraintFilterLowerer.SourceCtx filterCtx = new FixedSourceCtx(loc, path);
            io.nop.constraint.model.BoolExpr where = ConstraintFilterLowerer.toBoolExpr(
                    aggregate.getFilter(), filterCtx);
            if (where != null) {
                ValueExpr select = ConstraintModelBuilder.select(collection, "$aggItem",
                        ConstraintModelBuilder.valVar("$aggItem"), where);
                return ConstraintModelBuilder.aggregate(kind, select);
            }
        }
        return ConstraintModelBuilder.aggregate(kind, collection);
    }

    // ----- expression source lowering -----

    /**
     * Lowers an expression source in boolean position. Outside the conservative set the source
     * becomes a runtime-only OpaqueExpr; a plain non-boolean literal in boolean position is an
     * authoring error (EXPR_TYPE_MISMATCH), not an opaque expression.
     */
    private io.nop.constraint.model.BoolExpr lowerBoolSource(String source, String declaredType,
                                                             SourceRef loc, String path,
                                                             ConstraintExprLowerer.Scope scope) {
        io.nop.constraint.model.BoolExpr lowered = ConstraintExprLowerer.lowerBool(source, scope);
        if (lowered != null)
            return lowered;
        ValueExpr asValue = ConstraintExprLowerer.lowerValue(source, scope);
        if (asValue instanceof ValueExpr.Literal) {
            Object literal = ((ValueExpr.Literal) asValue).value();
            if (Boolean.TRUE.equals(literal) || Boolean.FALSE.equals(literal))
                return ConstraintModelBuilder.boolLit((Boolean) literal);
            addError(ConstraintCompileError.EXPR_TYPE_MISMATCH,
                    "boolean position requires a boolean expression, but the literal source '" + source
                            + "' is not boolean",
                    loc, path);
        }
        return boolOpaque(source, declaredType);
    }

    private ValueExpr lowerValueSource(String source, String declaredType, SourceRef loc, String path,
                                       ConstraintExprLowerer.Scope scope) {
        ValueExpr lowered = ConstraintExprLowerer.lowerValue(source, scope);
        if (lowered != null)
            return lowered;
        return opaque(source, declaredType);
    }

    private ValueExpr opaque(String source, String declaredType) {
        TypeRef type = declaredType == null ? TypeRef.DYNAMIC : TypeRef.of(declaredType);
        return ConstraintModelBuilder.opaqueValue(source == null ? "" : source, type);
    }

    private io.nop.constraint.model.BoolExpr boolOpaque(String source, String declaredType) {
        TypeRef type = declaredType == null ? TypeRef.DYNAMIC : TypeRef.of(declaredType);
        return ConstraintModelBuilder.opaqueBool(source == null ? "" : source, type);
    }

    private ConstraintExprLowerer.Scope extendScope(ConstraintExprLowerer.Scope scope, String name) {
        Set<String> names = new HashSet<>(scope.names());
        names.add(name);
        return new ConstraintExprLowerer.Scope(names, scope.thisType());
    }

    // ----- small helpers -----

    private <T extends Enum<T>> T enumOf(Class<T> enumClass, String text, T defaultValue, String errorCode,
                                         String attrName, SourceRef loc, String path) {
        if (text == null || text.isEmpty())
            return defaultValue;
        try {
            return Enum.valueOf(enumClass, text.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            addError(errorCode,
                    "illegal value '" + text + "' for " + attrName + "; expected one of "
                            + Arrays.toString(enumClass.getEnumConstants()),
                    loc, path);
            return defaultValue;
        }
    }

    private TypeRef typeRefOf(String typeName) {
        return typeName == null ? TypeRef.DYNAMIC : TypeRef.of(typeName);
    }

    private Object literalValue(String text) {
        if (text == null)
            return null;
        String trimmed = text.trim();
        if ("true".equalsIgnoreCase(trimmed))
            return Boolean.TRUE;
        if ("false".equalsIgnoreCase(trimmed))
            return Boolean.FALSE;
        if (trimmed.matches("-?\\d+"))
            try {
                return Long.parseLong(trimmed);
            } catch (NumberFormatException e) {
                return text;
            }
        return text;
    }

    private SourceRef source(AbstractComponentModel node) {
        if (node != null) {
            SourceLocation location = node.getLocation();
            if (location != null)
                return SourceRef.of(location.getPath(), location.getLine(), location.getCol());
        }
        return defaultSource;
    }

    private String path(String setId, ConstraintRuleDsl rule) {
        String id = rule == null ? null : rule.getId();
        if (setId == null)
            return id;
        return id == null ? setId : setId + "/" + id;
    }

    private void addError(String code, String message, SourceRef source, String path) {
        errors.add(new ConstraintCompileError(code, message, source, path));
    }

    private static final class FixedSourceCtx implements ConstraintFilterLowerer.SourceCtx {
        private final SourceRef source;
        private final String path;

        FixedSourceCtx(SourceRef source, String path) {
            this.source = source;
            this.path = path;
        }

        @Override
        public SourceRef source() {
            return source;
        }

        @Override
        public String path() {
            return path;
        }
    }
}
