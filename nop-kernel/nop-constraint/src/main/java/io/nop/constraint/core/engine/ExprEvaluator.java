/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.engine;

import io.nop.constraint.model.AggregateKind;
import io.nop.constraint.model.BoolExpr;
import io.nop.constraint.model.ConstraintQuantifier;
import io.nop.constraint.model.PathSegment;
import io.nop.constraint.model.QuantifierKind;
import io.nop.constraint.model.TypeRef;
import io.nop.constraint.model.ValueExpr;
import io.nop.constraint.model.CompareOp;
import io.nop.constraint.model.PresencePolicy;
import io.nop.core.lang.eval.IEvalScope;
import io.nop.xlang.api.ExprEvalAction;
import io.nop.xlang.api.XLang;
import io.nop.xlang.expr.SimpleExprHelper;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Evaluates canonical {@link BoolExpr}/{@link ValueExpr} nodes against the in-memory value tree.
 * Boolean results are three-valued: {@code Boolean.TRUE}/{@code Boolean.FALSE} or the
 * {@link EvalSentinels#UNKNOWN} sentinel; value results are raw values, null (the value model
 * {@code Null}) or the {@link EvalSentinels#MISSING}/{@code UNKNOWN} sentinels.
 *
 * <p>{@code OpaqueExpr} is the runtime fallback path: source text is lazily compiled through XLang
 * ({@link SimpleExprHelper#compileSimpleExpr}, with unregistered scope variables allowed) and cached
 * per (source, result type). Compile failures and runtime failures map to UNKNOWN plus a
 * diagnostic; they are never thrown through the engine.</p>
 */
final class ExprEvaluator {

    /**
     * Lazy XLang compile cache shared by engine evaluations. Caching a pure compilation does not
     * change evaluation semantics; failures are cached as {@code Optional#empty} so a bad source is
     * reported identically on every run.
     */
    private static final ConcurrentHashMap<String, Optional<ExprEvalAction>> OPAQUE_CACHE =
            new ConcurrentHashMap<>();

    private final EngineState st;

    ExprEvaluator(EngineState st) {
        this.st = st;
    }

    // ----- BoolExpr -----

    /**
     * Evaluates a boolean expression to TRUE, FALSE or the UNKNOWN sentinel. Every boolean node is
     * preceded by a timeout/limit yield check.
     */
    Object evalBool(BoolExpr expr, EvalScope scope, String path) {
        if (!st.beginNode())
            return EvalSentinels.UNKNOWN;
        try {
            if (expr instanceof BoolExpr.Literal)
                return literalBool((BoolExpr.Literal) expr);
            if (expr instanceof BoolExpr.Var)
                return truthy(evalVar(((BoolExpr.Var) expr).name(), scope));
            if (expr instanceof BoolExpr.FactBool) {
                BoolExpr.FactBool fact = (BoolExpr.FactBool) expr;
                return truthy(evalFact(fact.name(), fact.args(), scope, path));
            }
            if (expr instanceof BoolExpr.Nav) {
                BoolExpr.Nav nav = (BoolExpr.Nav) expr;
                Object target = evalValue(nav.target(), scope, path);
                return truthy(evalSegment(target, nav.segment(), scope, path));
            }
            if (expr instanceof BoolExpr.Compare) {
                BoolExpr.Compare cmp = (BoolExpr.Compare) expr;
                return Vals.compare(cmp.op(), evalValue(cmp.left(), scope, path),
                        evalValue(cmp.right(), scope, path));
            }
            if (expr instanceof BoolExpr.And)
                return evalAnd(((BoolExpr.And) expr).terms(), scope, path);
            if (expr instanceof BoolExpr.Or)
                return evalOr(((BoolExpr.Or) expr).terms(), scope, path);
            if (expr instanceof BoolExpr.Not) {
                Object operand = evalBool(((BoolExpr.Not) expr).operand(), scope, path);
                if (EvalSentinels.isUnknown(operand))
                    return EvalSentinels.UNKNOWN;
                return !((Boolean) operand);
            }
            if (expr instanceof BoolExpr.IsPresent) {
                BoolExpr.IsPresent present = (BoolExpr.IsPresent) expr;
                return Vals.presence(evalValue(present.target(), scope, path), present.policy());
            }
            if (expr instanceof BoolExpr.IsNull)
                return Vals.isNull(evalValue(((BoolExpr.IsNull) expr).target(), scope, path));
            if (expr instanceof BoolExpr.IsMissing)
                return Vals.missingCheck(evalValue(((BoolExpr.IsMissing) expr).target(), scope, path));
            if (expr instanceof BoolExpr.TypeOf) {
                BoolExpr.TypeOf typeOf = (BoolExpr.TypeOf) expr;
                return Vals.typeMatches(evalValue(typeOf.target(), scope, path), typeOf.type());
            }
            if (expr instanceof BoolExpr.Quantifier)
                return evalQuantifier(((BoolExpr.Quantifier) expr).quantifier(), scope, path);
            if (expr instanceof BoolExpr.AggregateCompare) {
                BoolExpr.AggregateCompare cmp = (BoolExpr.AggregateCompare) expr;
                Object aggregate = evalAggregate(cmp.kind(), cmp.collection(), scope, path);
                Object rhs = evalValue(cmp.rhs(), scope, path);
                return Vals.compare(cmp.op(), aggregate, rhs);
            }
            if (expr instanceof BoolExpr.OpaqueExpr) {
                BoolExpr.OpaqueExpr opaque = (BoolExpr.OpaqueExpr) expr;
                return truthy(evalOpaque(opaque.source(), opaque.resultType(), scope, path));
            }
            throw new IllegalStateException("Unknown BoolExpr AST node kind: " + expr.getClass().getName());
        } finally {
            st.endNode();
        }
    }

    private Object literalBool(BoolExpr.Literal literal) {
        Boolean value = literal.value();
        return value == null ? EvalSentinels.UNKNOWN : value;
    }

    private Object evalAnd(List<BoolExpr> terms, EvalScope scope, String path) {
        boolean sawUnknown = false;
        for (BoolExpr term : terms) {
            Object value = evalBool(term, scope, path);
            if (EvalSentinels.isUnknown(value))
                sawUnknown = true;
            else if (!((Boolean) value))
                return false;
        }
        return sawUnknown ? EvalSentinels.UNKNOWN : true;
    }

    private Object evalOr(List<BoolExpr> terms, EvalScope scope, String path) {
        boolean sawUnknown = false;
        for (BoolExpr term : terms) {
            Object value = evalBool(term, scope, path);
            if (EvalSentinels.isUnknown(value))
                sawUnknown = true;
            else if (((Boolean) value))
                return true;
        }
        return sawUnknown ? EvalSentinels.UNKNOWN : false;
    }

    /**
     * Truthiness of a value in boolean position: UNKNOWN propagates, null is false (XLang
     * convention), booleans pass through, well-known scalar forms are converted, anything else is
     * UNKNOWN instead of being silently coerced.
     */
    private Object truthy(Object value) {
        if (EvalSentinels.isUnknown(value))
            return EvalSentinels.UNKNOWN;
        if (EvalSentinels.isMissing(value))
            return EvalSentinels.UNKNOWN;
        if (value == null)
            return false;
        if (value instanceof Boolean)
            return value;
        if (value instanceof String) {
            if ("true".equalsIgnoreCase((String) value))
                return true;
            if ("false".equalsIgnoreCase((String) value))
                return false;
            return EvalSentinels.UNKNOWN;
        }
        if (value instanceof Number)
            return ((Number) value).doubleValue() != 0d;
        return EvalSentinels.UNKNOWN;
    }

    // ----- ValueExpr -----

    /**
     * Evaluates a value expression to a raw value, null (the value model {@code Null}), or the
     * {@code MISSING}/{@code UNKNOWN} sentinels.
     */
    Object evalValue(ValueExpr expr, EvalScope scope, String path) {
        if (expr instanceof ValueExpr.Literal)
            return ((ValueExpr.Literal) expr).value();
        if (expr instanceof ValueExpr.Var)
            return evalVar(((ValueExpr.Var) expr).name(), scope);
        if (expr instanceof ValueExpr.Derived)
            return derivedValue(((ValueExpr.Derived) expr).name(), scope.focus(), scope, path);
        if (expr instanceof ValueExpr.Nav) {
            ValueExpr.Nav nav = (ValueExpr.Nav) expr;
            Object target = evalValue(nav.target(), scope, path);
            return evalSegment(target, nav.segment(), scope, path);
        }
        if (expr instanceof ValueExpr.Arith) {
            ValueExpr.Arith arith = (ValueExpr.Arith) expr;
            return Vals.arith(arith.op(), evalValue(arith.left(), scope, path),
                    evalValue(arith.right(), scope, path));
        }
        if (expr instanceof ValueExpr.Select)
            return evalSelect((ValueExpr.Select) expr, scope, path);
        if (expr instanceof ValueExpr.Aggregate)
            return evalAggregate(((ValueExpr.Aggregate) expr).kind(),
                    ((ValueExpr.Aggregate) expr).collection(), scope, path);
        if (expr instanceof ValueExpr.ListLiteral) {
            List<ValueExpr> items = ((ValueExpr.ListLiteral) expr).items();
            List<Object> values = new ArrayList<>(items.size());
            for (ValueExpr item : items) {
                Object value = evalValue(item, scope, path);
                if (EvalSentinels.isUnknown(value))
                    return EvalSentinels.UNKNOWN;
                values.add(value);
            }
            return values;
        }
        if (expr instanceof ValueExpr.FactCall) {
            ValueExpr.FactCall fact = (ValueExpr.FactCall) expr;
            return evalFact(fact.name(), fact.args(), scope, path);
        }
        if (expr instanceof ValueExpr.OpaqueExpr) {
            ValueExpr.OpaqueExpr opaque = (ValueExpr.OpaqueExpr) expr;
            return evalOpaque(opaque.source(), opaque.resultType(), scope, path);
        }
        throw new IllegalStateException("Unknown ValueExpr AST node kind: " + expr.getClass().getName());
    }

    /**
     * Variable resolution order: {@code $this}/{@code $root}, lexical scope bindings (Let, element
     * variables, Ref arguments), then model params and context params; unbound names are Missing.
     */
    Object evalVar(String name, EvalScope scope) {
        if ("$this".equals(name))
            return scope.focus();
        if ("$root".equals(name))
            return st.rootValue();
        Object local = scope.lookup(name);
        if (!EvalSentinels.isMissing(local))
            return local;
        // a declared param with a non-null default wins; an explicitly configured context param
        // fills unset defaults; explicit nulls stay null (the value model Null)
        Object modelParam = st.model.params().get(name);
        if (modelParam != null)
            return modelParam;
        Object contextParam = st.ctx.params().get(name);
        if (contextParam != null)
            return contextParam;
        if (st.model.params().containsKey(name))
            return modelParam;
        if (st.ctx.params().containsKey(name))
            return contextParam;
        // a declared derived property is a scope name for the authoring expression parser
        // (ConstraintExprLowerer lowers its identifier to a Var); resolving it here keeps that
        // contract (WI11 conformance defect fix: XML-authored derived references silently
        // evaluated to UNKNOWN before)
        if (st.findDerived(name) != null)
            return derivedValue(name, scope.focus(), scope, "$this");
        return EvalSentinels.MISSING;
    }

    Object evalSegment(Object target, PathSegment segment, EvalScope scope, String path) {
        if (segment instanceof PathSegment.Property)
            return Vals.property(target, ((PathSegment.Property) segment).name(), st, scope, this, path);
        if (segment instanceof PathSegment.Index) {
            Object index = evalValue(((PathSegment.Index) segment).index(), scope, path);
            return Vals.index(target, index);
        }
        if (segment instanceof PathSegment.Key) {
            Object key = evalValue(((PathSegment.Key) segment).key(), scope, path);
            return Vals.key(target, key);
        }
        throw new IllegalStateException("Unknown PathSegment AST node kind: " + segment.getClass().getName());
    }

    /**
     * Declared derived property evaluation: the declared definition always wins over the resolver;
     * a runtime cycle (compile-time checked) degrades to UNKNOWN via the active-name guard.
     */
    Object derivedValue(String name, Object focus, EvalScope scope, String path) {
        if (!st.enterDerived(name))
            return EvalSentinels.UNKNOWN; // runtime cycle guard; the compiler rejects cyclic models
        try {
            io.nop.constraint.model.ConstraintDerivedProperty derived = st.findDerived(name);
            if (derived == null) {
                // resolver-only computed attribute: no declared definition, the context resolver
                // answers; unresolvable names are Missing
                if (EvalSentinels.isUnknown(focus))
                    return EvalSentinels.UNKNOWN;
                if (EvalSentinels.isMissing(focus) || focus == null)
                    return EvalSentinels.MISSING;
                if (st.propertyResolver().canResolve(focus, name))
                    return st.propertyResolver().resolve(focus, name);
                return EvalSentinels.MISSING;
            }
            EvalScope derivedScope = scope.child(focus, java.util.Map.of());
            return evalValue(derived.expr(), derivedScope, path);
        } finally {
            st.exitDerived(name);
        }
    }

    // ----- facts -----

    /**
     * The only path to {@code IFactResolver}. Non-VALUE fact statuses map to UNKNOWN (with an
     * informational diagnostic naming the fact and status); the synchronous entry never blocks on
     * PENDING, while the async entry awaits the resolver stage.
     */
    private Object evalFact(String name, List<ValueExpr> args, EvalScope scope, String path) {
        if (st.ctx.facts() == null) {
            st.addInfoDiagnostic(EngineState.CODE_FACT_NO_RESOLVER, "No fact resolver is configured",
                    Map.of("fact", name));
            return EvalSentinels.UNKNOWN;
        }
        List<Object> argValues = new ArrayList<>(args.size());
        for (ValueExpr arg : args) {
            Object value = evalValue(arg, scope, path);
            if (EvalSentinels.isUnknown(value))
                return EvalSentinels.UNKNOWN;
            argValues.add(value);
        }
        io.nop.constraint.core.FactResult result;
        if (st.asyncMode) {
            try {
                result = st.ctx.facts().resolveAsync(name, argValues).toCompletableFuture().join();
            } catch (Exception | Error e) {
                st.addInfoDiagnostic(EngineState.CODE_FACT_UNKNOWN,
                        "Async fact resolution failed", Map.of("fact", name));
                return EvalSentinels.UNKNOWN;
            }
        } else {
            try {
                result = st.ctx.facts().resolve(name, argValues);
            } catch (Exception | Error e) {
                st.addInfoDiagnostic(EngineState.CODE_FACT_UNKNOWN, "Fact resolution threw",
                        Map.of("fact", name));
                return EvalSentinels.UNKNOWN;
            }
        }
        if (result == null)
            return EvalSentinels.UNKNOWN;
        if (result.status() == io.nop.constraint.core.FactResult.Status.VALUE)
            return result.value();
        st.addInfoDiagnostic(EngineState.CODE_FACT_UNKNOWN, "Fact result maps to UNKNOWN",
                Map.of("fact", name, "status", result.status().name()));
        return EvalSentinels.UNKNOWN;
    }

    // ----- select / aggregate / quantifier -----

    private Object evalSelect(ValueExpr.Select select, EvalScope scope, String path) {
        Object domain = evalValue(select.domain(), scope, path);
        if (EvalSentinels.isUnknown(domain))
            return EvalSentinels.UNKNOWN;
        if (EvalSentinels.isMissing(domain) || domain == null)
            return EvalSentinels.UNKNOWN; // Missing/Null domain is UNKNOWN, not an empty sequence
        List<?> elements = iterationElements(domain);
        if (elements == null)
            return EvalSentinels.UNKNOWN;
        List<Object> result = new ArrayList<>();
        for (Object element : elements) {
            if (!st.canContinue())
                return EvalSentinels.UNKNOWN;
            st.elementDone();
            EvalScope elementScope = scope.child(element, Map.of(select.elementVar(), element));
            if (select.where() != null) {
                Object where = evalBool(select.where(), elementScope, path);
                if (EvalSentinels.isUnknown(where))
                    return EvalSentinels.UNKNOWN;
                if (!((Boolean) where))
                    continue;
            }
            Object value = evalValue(select.value(), elementScope, path);
            if (EvalSentinels.isUnknown(value))
                return EvalSentinels.UNKNOWN;
            result.add(value);
        }
        return result;
    }

    /**
     * Aggregates over a collection expression (a {@code Select} result or any collection value).
     * COUNT counts elements; SUM/MIN/MAX ignore null elements; an empty domain sums to 0 and has
     * Missing MIN/MAX; a Missing/Null/unknown domain is UNKNOWN.
     */
    Object evalAggregate(AggregateKind kind, ValueExpr collection, EvalScope scope, String path) {
        Object raw = evalValue(collection, scope, path);
        if (EvalSentinels.isUnknown(raw))
            return EvalSentinels.UNKNOWN;
        if (EvalSentinels.isMissing(raw) || raw == null)
            return EvalSentinels.UNKNOWN;
        List<?> elements = iterationElements(raw);
        if (elements == null)
            return EvalSentinels.UNKNOWN;
        switch (kind) {
            case COUNT:
                return elements.size();
            case SUM: {
                BigDecimal sum = BigDecimal.ZERO;
                for (Object element : elements) {
                    if (element == null)
                        continue; // null/missing elements are ignored
                    BigDecimal number = Vals.toNumber(element);
                    if (number == null)
                        return EvalSentinels.UNKNOWN;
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
                    Integer cmp = Vals.compareScalars(element, best);
                    if (cmp == null)
                        return EvalSentinels.UNKNOWN;
                    if (kind == AggregateKind.MIN ? cmp < 0 : cmp > 0)
                        best = element;
                }
                return best == null ? EvalSentinels.MISSING : best;
            }
            default:
                throw new IllegalStateException("Unknown aggregate kind: " + kind);
        }
    }

    /**
     * Iteration elements of a domain: the stable order defined by {@code ConstraintValue} for
     * collections (Seq by index, Map by key, Set in stable order) or the given list. Returns null
     * when the value is not iterable.
     */
    private List<?> iterationElements(Object domain) {
        if (domain instanceof List<?>)
            return (List<?>) domain;
        return Vals.sequenceOf(domain);
    }

    private Object evalQuantifier(ConstraintQuantifier quantifier, EvalScope scope, String path) {
        Object domain = evalValue(quantifier.domain(), scope, path);
        if (EvalSentinels.isUnknown(domain))
            return EvalSentinels.UNKNOWN;
        if (EvalSentinels.isMissing(domain) || domain == null)
            return EvalSentinels.UNKNOWN; // a Missing/Null domain is UNKNOWN, never vacuously true
        List<?> elements = iterationElements(domain);
        if (elements == null)
            return EvalSentinels.UNKNOWN;
        QuantifierKind kind = quantifier.kind();
        if (elements.isEmpty()) {
            // ALL([])=true, ANY([])=false, NONE([])=true
            switch (kind) {
                case ALL:
                    return true;
                case ANY:
                    return false;
                case NONE:
                    return true;
                default:
                    throw new IllegalStateException("Unknown quantifier kind: " + kind);
            }
        }
        boolean sawUnknown = false;
        for (Object element : elements) {
            if (!st.canContinue())
                return EvalSentinels.UNKNOWN;
            st.elementDone();
            EvalScope elementScope = scope.child(element, Map.of(quantifier.elementVar(), element));
            Object bodyResult = evalBool(quantifier.body(), elementScope, path);
            if (EvalSentinels.isUnknown(bodyResult)) {
                sawUnknown = true;
                continue;
            }
            boolean value = (Boolean) bodyResult;
            switch (kind) {
                case ALL:
                    if (!value)
                        return false;
                    break;
                case ANY:
                    if (value)
                        return true;
                    break;
                case NONE:
                    if (value)
                        return false;
                    break;
                default:
                    throw new IllegalStateException("Unknown quantifier kind: " + kind);
            }
        }
        if (sawUnknown)
            return EvalSentinels.UNKNOWN;
        switch (kind) {
            case ALL:
            case NONE:
                return true;
            case ANY:
                return false;
            default:
                throw new IllegalStateException("Unknown quantifier kind: " + kind);
        }
    }

    // ----- opaque XLang fallback -----

    /**
     * Evaluates an opaque expression source through XLang. Compile failures and runtime failures
     * produce UNKNOWN plus a diagnostic; a null result is the value-model Null in value position and
     * UNKNOWN in boolean position (see {@link #truthy}).
     */
    private Object evalOpaque(String source, TypeRef resultType, EvalScope scope, String path) {
        String cacheKey = source + "\u0000" + (resultType == null ? "" : resultType.name());
        Optional<ExprEvalAction> action = OPAQUE_CACHE.get(cacheKey);
        if (action == null) {
            try {
                action = Optional.of(SimpleExprHelper.compileSimpleExpr(null, source));
            } catch (Exception | Error e) {
                action = Optional.empty();
                st.addInfoDiagnostic(EngineState.CODE_OPAQUE_COMPILE,
                        "Opaque expression failed to compile", Map.of("source", source));
            }
            OPAQUE_CACHE.putIfAbsent(cacheKey, action);
        }
        if (!action.isPresent())
            return EvalSentinels.UNKNOWN;
        try {
            IEvalScope xlangScope = XLang.newEvalScope();
            bindScope(xlangScope, scope);
            Object result = action.get().invoke(xlangScope);
            return result;
        } catch (Exception | Error e) {
            st.addInfoDiagnostic(EngineState.CODE_OPAQUE_EVAL, "Opaque expression failed at runtime",
                    Map.of("source", source));
            return EvalSentinels.UNKNOWN;
        }
    }

    /**
     * Binds the engine scope into an XLang scope: {@code $this}/{@code $root}, all lexical
     * variables, and model/context params. Sentinels are not bound (they have no Java meaning).
     */
    private void bindScope(IEvalScope xlangScope, EvalScope scope) {
        // WI11 conformance defect fix: the filter-bean <expr> escape hatch is authored
        // element-relative (query/filter.xdef expr domain, FilterBeanExpressionCompiler), i.e.
        // bare identifiers navigate the focus value. Bind the focus properties first so such
        // sources resolve; $this/$root, lexical bindings and params keep precedence (they are
        // bound afterwards and overwrite).
        bindFocusProperties(xlangScope, scope);
        if (!EvalSentinels.isMissing(scope.focus()) && !EvalSentinels.isUnknown(scope.focus()))
            xlangScope.setLocalValue(null, "$this", scope.focus());
        Object root = st.rootValue();
        if (!EvalSentinels.isMissing(root) && !EvalSentinels.isUnknown(root))
            xlangScope.setLocalValue(null, "$root", root);
        for (Map.Entry<String, Object> entry : scope.flatten().entrySet()) {
            if (EvalSentinels.isMissing(entry.getValue()) || EvalSentinels.isUnknown(entry.getValue()))
                continue;
            xlangScope.setLocalValue(null, entry.getKey(), entry.getValue());
        }
        for (Map.Entry<String, Object> entry : st.model.params().entrySet())
            xlangScope.setLocalValue(null, entry.getKey(), entry.getValue());
        for (Map.Entry<String, Object> entry : st.ctx.params().entrySet())
            xlangScope.setLocalValue(null, entry.getKey(), entry.getValue());
    }

    /**
     * Binds the focus value's property names as scope locals so element-relative opaque sources
     * (the filter-bean {@code <expr>} escape hatch convention) resolve like they do in the
     * filter-bean evaluator. Map entries bind directly; beans bind their property names. Values
     * that are null/Missing/Unknown stay unbound (they read as null either way).
     */
    private void bindFocusProperties(IEvalScope xlangScope, EvalScope scope) {
        Object focus = scope.focus();
        if (focus == null || EvalSentinels.isMissing(focus) || EvalSentinels.isUnknown(focus))
            return;
        if (focus instanceof Map) {
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) focus).entrySet()) {
                Object value = entry.getValue();
                if (entry.getKey() instanceof String && !EvalSentinels.isMissing(value)
                        && !EvalSentinels.isUnknown(value))
                    xlangScope.setLocalValue(null, (String) entry.getKey(), value);
            }
            return;
        }
        // non-Map focus: resolve property names through the same resolver the engine uses for
        // canonical navigation, so the bare-name surface matches exactly
        for (String prop : st.schema.members(focus)) {
            Object value = Vals.property(focus, prop, st, scope, this, "$this");
            if (!EvalSentinels.isMissing(value) && !EvalSentinels.isUnknown(value))
                xlangScope.setLocalValue(null, prop, value);
        }
    }

    /**
     * Best-effort static data path of a value expression relative to {@code basePath}: used to
     * prefix diagnostic paths for {@code Focus} targets. Non-navigation expressions keep the base
     * path; dynamic index/key segments render as their literal form or {@code ?}.
     */
    static String pathOf(ValueExpr expr, String basePath) {
        if (expr instanceof ValueExpr.Var) {
            String name = ((ValueExpr.Var) expr).name();
            if ("$root".equals(name))
                return "";
            return basePath;
        }
        if (expr instanceof ValueExpr.Nav) {
            ValueExpr.Nav nav = (ValueExpr.Nav) expr;
            String target = pathOf(nav.target(), basePath);
            return appendSegment(target, nav.segment());
        }
        return basePath;
    }

    /**
     * Navigation suffix of a boolean predicate relative to the current focus: the property chain of
     * its primary operand (Compare left, presence/type target, or the Nav itself). Used to refine
     * Check diagnostic paths, e.g. {@code items[2].sku} for an element-scoped sku check.
     */
    static String navPath(BoolExpr expr) {
        if (expr instanceof BoolExpr.Nav)
            return navSuffixOf(((BoolExpr.Nav) expr).target())
                    + appendSegment("", ((BoolExpr.Nav) expr).segment());
        if (expr instanceof BoolExpr.Compare)
            return navSuffixOf(((BoolExpr.Compare) expr).left());
        if (expr instanceof BoolExpr.IsPresent)
            return navSuffixOf(((BoolExpr.IsPresent) expr).target());
        if (expr instanceof BoolExpr.IsNull)
            return navSuffixOf(((BoolExpr.IsNull) expr).target());
        if (expr instanceof BoolExpr.IsMissing)
            return navSuffixOf(((BoolExpr.IsMissing) expr).target());
        if (expr instanceof BoolExpr.TypeOf)
            return navSuffixOf(((BoolExpr.TypeOf) expr).target());
        return "";
    }

    private static String navSuffixOf(ValueExpr expr) {
        if (expr instanceof ValueExpr.Nav) {
            ValueExpr.Nav nav = (ValueExpr.Nav) expr;
            return navSuffixOf(nav.target()) + appendSegment("", nav.segment());
        }
        if (expr instanceof ValueExpr.Derived)
            return ((ValueExpr.Derived) expr).name();
        return "";
    }

    static String appendSegment(String target, PathSegment segment) {
        if (segment instanceof PathSegment.Property) {
            String name = ((PathSegment.Property) segment).name();
            return target.isEmpty() ? name : target + "." + name;
        }
        String key = segment instanceof PathSegment.Index
                ? literalText(((PathSegment.Index) segment).index())
                : literalText(((PathSegment.Key) segment).key());
        return target + "[" + key + "]";
    }

    private static String literalText(ValueExpr expr) {
        if (expr instanceof ValueExpr.Literal && ((ValueExpr.Literal) expr).value() != null)
            return String.valueOf(((ValueExpr.Literal) expr).value());
        return "?";
    }
}