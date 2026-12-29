/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.projection;

import io.nop.constraint.core.spi.plain.PlainObjectPropertyResolver;
import io.nop.constraint.model.PathSegment;
import io.nop.constraint.model.ValueExpr;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reference {@link IConstraintProjection} implementation (roadmap WI9): computes the DTO value
 * tree from a source object tree by interpreting the canonical {@code ValueExpr} of every pure
 * field.

 * <p>Contract: pure, deterministic, read-only. The evaluator holds no mutable state (the plan is
 * immutable and pre-lowered at compile time), never touches {@code ThreadLocal}s, never calls
 * external services and never mutates the source objects or their nested objects — navigation
 * goes through the read-only {@link PlainObjectPropertyResolver}. Arithmetic mirrors the engine's
 * {@code BigDecimal} semantics. A non-pure field (outside the conservative navigation/arithmetic
 * subset) fails the whole projection explicitly with an English message.</p>
 */
public final class ProjectionEvaluator implements IConstraintProjection {

    private final ProjectionModel model;

    public ProjectionEvaluator(ProjectionModel model) {
        if (model == null)
            throw new IllegalArgumentException("ProjectionModel must not be null");
        this.model = model;
    }

    @Override
    public ProjectionModel model() {
        return model;
    }

    @Override
    public ProjectionResult evaluate(Object source, Map<String, Object> params) {
        Map<String, Object> evalParams = effectiveParams(params);
        Map<String, Object> values = new LinkedHashMap<>();
        Map<String, ProjectionProvenance> provenance = new LinkedHashMap<>();
        for (ProjectionField field : model.fields()) {
            if (!field.isPure()) {
                throw new ProjectionEvalException("Projection field '" + field.name()
                        + "' has a non-pure or unsupported expression which this evaluator refuses "
                        + "to compute: " + field.exprSource());
            }
            Object value = evalValue(field.exprValue().get(), source, evalParams);
            values.put(field.name(), value);
            provenance.put(field.name(),
                    new ProjectionProvenance(field.name(), sourcePathOf(field.exprValue().get())));
        }
        return new ProjectionResult(values, provenance);
    }

    /**
     * Explicit params win over the plan's declared defaults; null explicit values stay null.
     */
    private Map<String, Object> effectiveParams(Map<String, Object> params) {
        Map<String, Object> merged = new LinkedHashMap<>(model.params());
        if (params != null)
            merged.putAll(params);
        return merged;
    }

    // ----- closed canonical expression interpreter (pure subset only) -----

    private Object evalValue(ValueExpr expr, Object source, Map<String, Object> params) {
        if (expr instanceof ValueExpr.Literal literal)
            return literal.value();
        if (expr instanceof ValueExpr.Var var)
            return evalVar(var.name(), source, params);
        if (expr instanceof ValueExpr.Nav nav)
            return evalSegment(evalValue(nav.target(), source, params), nav.segment());
        if (expr instanceof ValueExpr.Arith arith)
            return arith(arith.op().name(),
                    evalValue(arith.left(), source, params),
                    evalValue(arith.right(), source, params));
        // the compiler only lowers the pure subset into ProjectionField; anything else here would
        // be a compiler contract violation, so it fails fast instead of guessing
        throw new ProjectionEvalException("Projection expression node kind is not part of the pure "
                + "subset and cannot be evaluated: " + expr.getClass().getName());
    }

    private Object evalVar(String name, Object source, Map<String, Object> params) {
        if ("$this".equals(name) || "$root".equals(name))
            return source;
        // the compiler restricts field variables to declared params; a miss is a contract violation
        if (!params.containsKey(name))
            throw new ProjectionEvalException("Projection expression references undeclared param '"
                    + name + "'");
        return params.get(name);
    }

    private Object evalSegment(Object target, PathSegment segment) {
        if (segment instanceof PathSegment.Property property) {
            if (target == null)
                return null;
            // read-only resolution: map key lookup or bean getter, never a write
            return PlainObjectPropertyResolver.instance().resolve(target, property.name());
        }
        throw new ProjectionEvalException("Projection navigation segment is not supported by the "
                + "pure evaluator: " + segment.getClass().getName());
    }

    private Object arith(String op, Object left, Object right) {
        if (left == null || right == null)
            return null;
        BigDecimal a = toNumber(left);
        BigDecimal b = toNumber(right);
        if (a == null || b == null) {
            throw new ProjectionEvalException("Projection arithmetic operand is not a number: "
                    + (a == null ? left : right));
        }
        try {
            return switch (op) {
                case "ADD" -> a.add(b);
                case "SUB" -> a.subtract(b);
                case "MUL" -> a.multiply(b);
                case "DIV" -> a.divide(b);
                case "MOD" -> a.remainder(b);
                default -> throw new ProjectionEvalException("Unknown projection arithmetic op: "
                        + op);
            };
        } catch (ArithmeticException e) {
            throw new ProjectionEvalException("Projection arithmetic failed: " + a + " " + op + " "
                    + b, e);
        }
    }

    private BigDecimal toNumber(Object value) {
        if (value instanceof BigDecimal number)
            return number;
        if (value instanceof Number)
            return new BigDecimal(value.toString());
        // string-typed param defaults (the authoring surface carries defaultValue as text) that
        // denote numbers participate in arithmetic; anything else is a hard failure
        if (value instanceof String text) {
            try {
                return new BigDecimal(text.trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    /**
     * The source paths the field expression reads (dotted navigation chains rooted at
     * {@code $this}), in canonical appearance order; the deterministic provenance sourcePath.
     */
    private String sourcePathOf(ValueExpr expr) {
        Set<String> paths = new LinkedHashSet<>();
        collectPaths(expr, paths);
        return String.join(",", paths);
    }

    private void collectPaths(ValueExpr expr, Set<String> into) {
        if (expr instanceof ValueExpr.Nav) {
            String path = navPath(expr);
            if (path != null && !path.isEmpty()) {
                into.add(path);
                return;
            }
            // a chain not rooted at $this (e.g. a param-based navigation) contributes no source path
            if (expr instanceof ValueExpr.Nav nav)
                collectPaths(nav.target(), into);
            return;
        }
        if (expr instanceof ValueExpr.Arith arith) {
            collectPaths(arith.left(), into);
            collectPaths(arith.right(), into);
        }
        // variables are params and literals contribute no source path
    }

    /**
     * The dotted source path of a navigation chain rooted at {@code $this} ({@code ""} for the bare
     * root variable); null when the chain is not rooted at {@code $this}.
     */
    private String navPath(ValueExpr expr) {
        if (expr instanceof ValueExpr.Var var)
            return isThisVar(var.name()) ? "" : null;
        if (expr instanceof ValueExpr.Nav nav) {
            String base = navPath(nav.target());
            if (base == null)
                return null;
            String name = propertyName(nav.segment());
            return base.isEmpty() ? name : base + "." + name;
        }
        return null;
    }

    private boolean isThisVar(String name) {
        return "$this".equals(name) || "$root".equals(name);
    }

    private String propertyName(PathSegment segment) {
        return segment instanceof PathSegment.Property property ? property.name() : "?";
    }

    /**
     * Convenience single-source evaluation with no explicit params (declared defaults apply).
     */
    public ProjectionResult evaluate(Object source) {
        return evaluate(source, Map.of());
    }

    /**
     * The field order of the DTO value map, exposed for callers that need the canonical projection
     * field names.
     */
    public List<String> fieldNames() {
        List<String> names = new ArrayList<>(model.fields().size());
        for (ProjectionField field : model.fields())
            names.add(field.name());
        return names;
    }
}
