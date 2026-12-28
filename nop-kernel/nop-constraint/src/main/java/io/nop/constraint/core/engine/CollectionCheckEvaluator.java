/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.engine;

import io.nop.constraint.model.CollectionCheckSpec;
import io.nop.constraint.model.ConstraintRule;
import io.nop.constraint.model.ConstraintSet;
import io.nop.constraint.model.ValueExpr;
import io.nop.constraint.core.value.ConstraintValue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Collection-level checks ({@code Size}/{@code Unique}/{@code Sorted}/{@code Distinct}) over the
 * current focus value (design {@code ai-dev/design/nop-constraint/02-model-semantics.md} section 6).
 * A Missing/Null collection is NOT_APPLICABLE, a non-collection is UNKNOWN, and violations carry the
 * collection path (never an element path) with the offending index/key in params.
 */
final class CollectionCheckEvaluator {

    static final String PARAM_SIZE = "size";
    static final String PARAM_MIN_SIZE = "minSize";
    static final String PARAM_MAX_SIZE = "maxSize";
    static final String PARAM_KEY = "key";
    static final String PARAM_FIRST_INDEX = "firstIndex";
    static final String PARAM_DUPLICATE_INDEX = "duplicateIndex";
    static final String PARAM_INDEX = "index";

    private final EngineState st;
    private final ExprEvaluator exprs;

    CollectionCheckEvaluator(EngineState st, ExprEvaluator exprs) {
        this.st = st;
        this.exprs = exprs;
    }

    /**
     * Evaluates a {@code CollectionCheck} rule against the current focus (the canonical node carries
     * no collection expression; the compiler lowers the authored collection into the focus).
     */
    RuleOutcome eval(ConstraintRule.CollectionCheck rule, EvalScope scope, String path) {
        Object focus = scope.focus();
        if (EvalSentinels.isUnknown(focus))
            return RuleOutcome.UNKNOWN;
        if (EvalSentinels.isMissing(focus) || focus == null)
            return RuleOutcome.NOT_APPLICABLE;
        ConstraintValue collection = Vals.wrap(focus, st);
        if (!collection.isCollection()) {
            st.addInfoDiagnostic(EngineState.CODE_COLLECTION_TYPE,
                    "CollectionCheck focus is not a collection",
                    Map.of("kind", collection.kind().name()), path);
            return RuleOutcome.UNKNOWN;
        }
        CollectionCheckSpec spec = rule.spec();
        if (spec.kind() == io.nop.constraint.model.CollectionCheckKind.SIZE)
            return evalSize((CollectionCheckSpec.Size) spec, collection, path, rule);
        if (spec.kind() == io.nop.constraint.model.CollectionCheckKind.UNIQUE)
            return evalUnique((CollectionCheckSpec.Unique) spec, collection, scope, path, rule);
        if (spec.kind() == io.nop.constraint.model.CollectionCheckKind.SORTED)
            return evalSorted((CollectionCheckSpec.Sorted) spec, collection, path, rule);
        if (spec.kind() == io.nop.constraint.model.CollectionCheckKind.DISTINCT)
            return evalDistinct((CollectionCheckSpec.Distinct) spec, collection, path, rule);
        throw new IllegalStateException("Unknown CollectionCheckSpec kind: " + spec.getClass().getName());
    }

    private RuleOutcome evalSize(CollectionCheckSpec.Size spec, ConstraintValue collection, String path,
                                 ConstraintRule.CollectionCheck rule) {
        int size = collection.size();
        Integer min = spec.minSize();
        Integer max = spec.maxSize();
        if ((min != null && size < min) || (max != null && size > max)) {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put(PARAM_SIZE, size);
            params.put(PARAM_MIN_SIZE, min);
            params.put(PARAM_MAX_SIZE, max);
            return RuleOutcome.violated(st.violation(EngineState.CODE_SIZE,
                    "Collection size is out of the allowed range", params, path, List.of(), rule));
        }
        return RuleOutcome.SATISFIED;
    }

    private RuleOutcome evalUnique(CollectionCheckSpec.Unique spec, ConstraintValue collection,
                                   EvalScope scope, String path, ConstraintRule.CollectionCheck rule) {
        List<?> elements = collection.elements();
        boolean isMap = collection.kind() == ConstraintValue.Kind.MAP;
        List<?> keys = isMap ? new ArrayList<>(collection.entries()) : elements;
        Map<Object, Integer> seen = new LinkedHashMap<>();
        for (int i = 0; i < keys.size(); i++) {
            if (!st.canContinue())
                return RuleOutcome.UNKNOWN;
            st.elementDone();
            Object element = isMap ? ((Map.Entry<?, ?>) keys.get(i)).getValue() : keys.get(i);
            Object indexKey = isMap ? ((Map.Entry<?, ?>) keys.get(i)).getKey() : i;
            Object keyValue = evalKey(spec, element, scope, path);
            if (EvalSentinels.isUnknown(keyValue))
                return RuleOutcome.UNKNOWN;
            if (EvalSentinels.isMissing(keyValue)) {
                switch (spec.spec().keyMissing()) {
                    case IGNORE:
                        continue;
                    case VIOLATION:
                        Map<String, Object> missingParams = new LinkedHashMap<>();
                        missingParams.put(PARAM_INDEX, indexKey);
                        return RuleOutcome.violated(st.violation(EngineState.CODE_UNIQUE_KEY_MISSING,
                                "Unique key is missing on a collection element", missingParams, path,
                                List.of(), rule));
                    case UNPROVABLE:
                    default:
                        return RuleOutcome.UNKNOWN;
                }
            }
            if (keyValue == null && spec.spec().ignoreNull())
                continue;
            Object normalized = normalizeKey(keyValue, spec.spec().equivalence());
            if (EvalSentinels.isUnknown(normalized))
                return RuleOutcome.UNKNOWN;
            Integer firstIndex = seen.putIfAbsent(normalized, i);
            if (firstIndex != null) {
                Map<String, Object> params = new LinkedHashMap<>();
                params.put(PARAM_KEY, keyValue);
                params.put(PARAM_FIRST_INDEX, firstIndex);
                params.put(PARAM_DUPLICATE_INDEX, indexKey);
                return RuleOutcome.violated(st.violation(EngineState.CODE_UNIQUE,
                        "Collection contains duplicate keys", params, path, List.of(), rule));
            }
        }
        return RuleOutcome.SATISFIED;
    }

    /**
     * The unique key of an element: identity (the element itself) when no key expression is
     * declared, otherwise the key expression evaluated with the element as focus.
     */
    private Object evalKey(CollectionCheckSpec.Unique spec, Object element, EvalScope scope, String path) {
        ValueExpr key = spec.spec().key();
        if (key == null)
            return element;
        EvalScope elementScope = scope.child(element, Map.of());
        return exprs.evalValue(key, elementScope, path);
    }

    private Object normalizeKey(Object key, io.nop.constraint.model.KeyEquivalence equivalence) {
        switch (equivalence) {
            case VALUE:
                return key;
            case CASE_INSENSITIVE:
                return key instanceof String ? ((String) key).toUpperCase(java.util.Locale.ROOT) : key;
            case NUMERIC: {
                java.math.BigDecimal number = Vals.toNumber(key);
                return number == null ? key : number.stripTrailingZeros();
            }
            case CUSTOM:
            default:
                // No custom comparator can reach the pure engine in v1; CUSTOM is UNKNOWN, not false.
                st.addInfoDiagnostic(EngineState.CODE_SORTED_COMPARATOR,
                        "Custom key equivalence cannot be evaluated by the engine",
                        Map.of("equivalence", equivalence.name()));
                return EvalSentinels.UNKNOWN;
        }
    }

    private RuleOutcome evalDistinct(CollectionCheckSpec.Distinct spec, ConstraintValue collection,
                                     String path, ConstraintRule.CollectionCheck rule) {
        List<?> elements = collection.elements();
        Map<Object, Integer> seen = new LinkedHashMap<>();
        for (int i = 0; i < elements.size(); i++) {
            if (!st.canContinue())
                return RuleOutcome.UNKNOWN;
            st.elementDone();
            Object element = elements.get(i);
            Integer firstIndex = seen.putIfAbsent(element, i);
            if (firstIndex != null) {
                Map<String, Object> params = new LinkedHashMap<>();
                params.put(PARAM_FIRST_INDEX, firstIndex);
                params.put(PARAM_DUPLICATE_INDEX, i);
                return RuleOutcome.violated(st.violation(EngineState.CODE_DISTINCT,
                        "Collection contains duplicate elements", params, path, List.of(), rule));
            }
        }
        return RuleOutcome.SATISFIED;
    }

    private RuleOutcome evalSorted(CollectionCheckSpec.Sorted spec, ConstraintValue collection, String path,
                                   ConstraintRule.CollectionCheck rule) {
        List<?> elements = collection.elements();
        io.nop.constraint.model.SortNullPolicy nullPolicy = spec.spec().nullPolicy();
        java.util.List<Object> values = new ArrayList<>(elements.size());
        for (Object element : elements) {
            if (element == null) {
                switch (nullPolicy) {
                    case IGNORE:
                        continue;
                    case UNPROVABLE:
                        return RuleOutcome.UNKNOWN;
                    case INCLUDE:
                    default:
                        values.add(element);
                        continue;
                }
            }
            values.add(element);
        }
        for (int i = 1; i < values.size(); i++) {
            if (!st.canContinue())
                return RuleOutcome.UNKNOWN;
            st.elementDone();
            Object previous = values.get(i - 1);
            Object current = values.get(i);
            Integer cmp = compareSorted(previous, current, spec.spec().comparator());
            if (cmp == null)
                return RuleOutcome.UNKNOWN;
            int order = cmp;
            if (spec.spec().direction() == io.nop.constraint.model.SortDirection.DESC)
                order = -order;
            if (order > 0) {
                Map<String, Object> params = new LinkedHashMap<>();
                params.put(PARAM_INDEX, i);
                return RuleOutcome.violated(st.violation(EngineState.CODE_SORTED,
                        "Collection is not sorted at the given index", params, path, List.of(), rule));
            }
        }
        return RuleOutcome.SATISFIED;
    }

    /**
     * Comparator for the sorted check. Null elements (INCLUDE policy) order before any non-null
     * element in ASC direction; the direction inversion handles DESC.
     */
    private Integer compareSorted(Object previous, Object current,
                                  io.nop.constraint.model.SortComparator comparator) {
        if (previous == null || current == null) {
            if (previous == null && current == null)
                return 0;
            return previous == null ? -1 : 1;
        }
        switch (comparator) {
            case NATURAL:
                Integer cmp = Vals.compareScalars(previous, current);
                if (cmp == null) {
                    st.addInfoDiagnostic(EngineState.CODE_SORTED_COMPARATOR,
                            "Elements are not comparable with the natural order",
                            Map.of("comparator", comparator.name()));
                    return null;
                }
                return cmp;
            case CASE_INSENSITIVE:
                if (previous instanceof String && current instanceof String)
                    return ((String) previous).compareToIgnoreCase((String) current);
                st.addInfoDiagnostic(EngineState.CODE_SORTED_COMPARATOR,
                        "Case-insensitive comparator requires string elements",
                        Map.of("comparator", comparator.name()));
                return null;
            case CUSTOM:
            default:
                st.addInfoDiagnostic(EngineState.CODE_SORTED_COMPARATOR,
                        "Custom comparator cannot be evaluated by the engine",
                        Map.of("comparator", comparator.name()));
                return null;
        }
    }
}
