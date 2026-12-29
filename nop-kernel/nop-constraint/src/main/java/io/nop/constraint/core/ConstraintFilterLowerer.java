/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core;

import io.nop.api.core.beans.TreeBean;
import io.nop.commons.util.objects.ValueWithLocation;
import io.nop.constraint.model.BoolExpr;
import io.nop.constraint.model.ConstraintModelBuilder;
import io.nop.constraint.model.CompareOp;
import io.nop.constraint.model.PathSegment;
import io.nop.constraint.model.PresencePolicy;
import io.nop.constraint.model.TypeRef;
import io.nop.constraint.model.ValueExpr;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Lowers a structured filter-bean ({@code TreeBean}, the {@code <filter>} authoring form) to a
 * canonical {@link BoolExpr}. The supported op set is pinned by {@code TestConstraintFilterLowering}:
 * {@code and/or/not}, the six comparisons, {@code in/notIn} (lowered to Or/Not(Or) of comparisons),
 * {@code between} (lowered to a GE/LE conjunction), {@code isNull/notNull/isEmpty/notEmpty/
 * isTrue/isFalse/isBlank/notBlank} presence assertions and the {@code expr} escape hatch
 * (lowered to a runtime-only {@code OpaqueExpr}). Any other op is a loud
 * {@code CONSTRAINT_FILTER_ILLEGAL} error — no silent passthrough.
 *
 * <p>Filter {@code name} attributes resolve relative to the current focus ({@code $this});
 * {@code valueName} attributes resolve as scope variables. This class performs structural lowering
 * only; execution stays with {@code FilterBeanEvaluator}/{@code FilterBeanExpressionCompiler}
 * (roadmap WI3).</p>
 */
public final class ConstraintFilterLowerer {

    private static final Set<String> COMPARE_OPS = Set.of("eq", "ne", "gt", "ge", "lt", "le");
    private static final Set<String> PRESENCE_OPS = Set.of("isNull", "notNull", "isEmpty", "notEmpty",
            "isTrue", "isFalse", "isBlank", "notBlank");

    private ConstraintFilterLowerer() {
    }

    /**
     * Lowers a filter bean to a canonical boolean expression.
     *
     * @return the lowered expression, or null when the filter is null/empty (an absent filter is
     *         semantically "always true" and callers decide how to represent that)
     * @throws ConstraintCompileException wrapping a {@code CONSTRAINT_FILTER_ILLEGAL} error for an
     *         unsupported op or missing mandatory attributes
     */
    public static BoolExpr toBoolExpr(TreeBean filter, SourceCtx ctx) {
        if (filter == null)
            return null;
        // the <filter> wrapper node holds the actual condition as its single child
        if ("filter".equals(filter.getTagName())) {
            List<TreeBean> children = filter.getChildren();
            if (children == null || children.size() != 1)
                throw illegal(ctx, "filter wrapper requires exactly one condition child");
            return lower(children.get(0), ctx);
        }
        return lower(filter, ctx);
    }

    /**
     * Source location context used for error reporting.
     */
    public interface SourceCtx {
        io.nop.constraint.model.SourceRef source();

        String path();
    }

    private static BoolExpr lower(TreeBean node, SourceCtx ctx) {
        String op = typeName(node);
        if (op == null)
            throw illegal(ctx, "filter bean has no type");
        switch (op) {
            case "and":
            case "or": {
                List<BoolExpr> terms = lowerChildren(node, ctx);
                if (terms.isEmpty())
                    throw illegal(ctx, "filter op '" + op + "' requires at least one child filter");
                return "and".equals(op) ? ConstraintModelBuilder.and(terms) : ConstraintModelBuilder.or(terms);
            }
            case "not": {
                List<BoolExpr> children = lowerChildren(node, ctx);
                if (children.size() != 1)
                    throw illegal(ctx, "filter op 'not' requires exactly one child filter");
                return ConstraintModelBuilder.not(children.get(0));
            }
            case "in":
            case "notIn": {
                ValueExpr target = nameExpr(node, ctx);
                ValueExpr list = valueExpr(node, ctx);
                if (target == null || list == null)
                    throw illegal(ctx, "filter op '" + op + "' requires 'name' and 'value'/'valueName'");
                List<ValueExpr> items = expandList(list);
                List<BoolExpr> eqTerms = new ArrayList<>(items.size());
                for (ValueExpr item : items) {
                    eqTerms.add(ConstraintModelBuilder.compare(CompareOp.EQ, target, item));
                }
                if (eqTerms.isEmpty())
                    throw illegal(ctx, "filter op '" + op + "' value list is empty");
                BoolExpr any = ConstraintModelBuilder.or(eqTerms);
                return "notIn".equals(op) ? ConstraintModelBuilder.not(any) : any;
            }
            case "between": {
                ValueExpr target = nameExpr(node, ctx);
                if (target == null)
                    throw illegal(ctx, "filter op 'between' requires 'name'");
                ValueExpr min = attrValue(node, "min");
                ValueExpr max = attrValue(node, "max");
                if (min == null || max == null)
                    throw illegal(ctx, "filter op 'between' requires 'min' and 'max'");
                boolean excludeMin = Boolean.TRUE.equals(node.getAttr("excludeMin"));
                boolean excludeMax = Boolean.TRUE.equals(node.getAttr("excludeMax"));
                BoolExpr ge = ConstraintModelBuilder.compare(excludeMin ? CompareOp.GT : CompareOp.GE, target, min);
                BoolExpr le = ConstraintModelBuilder.compare(excludeMax ? CompareOp.LT : CompareOp.LE, target, max);
                return ConstraintModelBuilder.and(List.of(ge, le));
            }
            default:
                break;
        }
        if (COMPARE_OPS.contains(op)) {
            ValueExpr left = nameExpr(node, ctx);
            ValueExpr right = valueExpr(node, ctx);
            if (left == null || right == null)
                throw illegal(ctx, "filter op '" + op + "' requires 'name' and 'value'/'valueName'");
            return ConstraintModelBuilder.compare(CompareOp.valueOf(op.toUpperCase(Locale.ROOT)), left, right);
        }
        if (PRESENCE_OPS.contains(op)) {
            ValueExpr target = nameExpr(node, ctx);
            if (target == null)
                throw illegal(ctx, "filter op '" + op + "' requires 'name'");
            switch (op) {
                case "isNull":
                    return ConstraintModelBuilder.isNull(target);
                case "notNull":
                    return ConstraintModelBuilder.not(ConstraintModelBuilder.isNull(target));
                case "isEmpty":
                    return ConstraintModelBuilder.not(ConstraintModelBuilder.isPresent(target, PresencePolicy.NOT_EMPTY));
                case "notEmpty":
                    return ConstraintModelBuilder.isPresent(target, PresencePolicy.NOT_EMPTY);
                case "isTrue":
                    return ConstraintModelBuilder.compare(CompareOp.EQ, target, ConstraintModelBuilder.lit(Boolean.TRUE));
                case "isFalse":
                    return ConstraintModelBuilder.compare(CompareOp.EQ, target, ConstraintModelBuilder.lit(Boolean.FALSE));
                case "isBlank":
                    return ConstraintModelBuilder.not(ConstraintModelBuilder.isPresent(target, PresencePolicy.NOT_BLANK));
                default: // notBlank
                    return ConstraintModelBuilder.isPresent(target, PresencePolicy.NOT_BLANK);
            }
        }
        if ("expr".equals(op)) {
            // escape hatch: the raw expression source stays runtime-only. The source may be an
            // attribute (value/src, programmatic TreeBean form) or the node body — the
            // query/filter.xdef <expr> authoring form stores the text under the "body" attr as a
            // location-annotated value. Dropping that attr used to lower the hatch to the opaque
            // literal "expr"/"null" (WI11 conformance defect fix).
            Object value = node.getAttr("value");
            String source = value != null ? String.valueOf(value)
                    : String.valueOf(node.getAttr("src"));
            if (source == null || "null".equals(source)) {
                Object body = node.getAttr("body");
                if (body == null)
                    body = node.getContentValue();
                if (body instanceof io.nop.xlang.api.ExprEvalAction) {
                    // the query/filter.xdef <expr> std domain compiles the authored text into an
                    // ExprEvalAction at parse time; recover the expression text so the canonical
                    // OpaqueExpr keeps the author's source (WI11 conformance defect fix)
                    // display() renders null-safe navigation (a.!b) for non-null-typed
                    // receivers; the element-relative opaque source uses plain navigation
                    source = ((io.nop.xlang.api.ExprEvalAction) body).getExpr().display()
                            .replace("!.", ".").trim();
                } else {
                    source = body == null ? "expr" : annotatedText(body).trim();
                }
            }
            return ConstraintModelBuilder.opaqueBool(source, TypeRef.DYNAMIC);
        }
        throw illegal(ctx, "unsupported filter op '" + op + "'");
    }

    private static List<BoolExpr> lowerChildren(TreeBean node, SourceCtx ctx) {
        List<BoolExpr> terms = new ArrayList<>();
        for (TreeBean child : safeChildren(node)) {
            BoolExpr term = lower(child, ctx);
            if (term != null)
                terms.add(term);
        }
        return terms;
    }

    private static List<ValueExpr> expandList(ValueExpr list) {
        if (list instanceof ValueExpr.ListLiteral)
            return new ArrayList<>(((ValueExpr.ListLiteral) list).items());
        return List.of(list);
    }

    private static List<TreeBean> safeChildren(TreeBean node) {
        List<TreeBean> children = node.getChildren();
        return children == null ? List.of() : children;
    }

    /**
     * Builds the {@code name} target expression: a (dotted) property path relative to the current
     * focus, or a scope variable when prefixed with {@code $}.
     */
    private static ValueExpr nameExpr(TreeBean node, SourceCtx ctx) {
        String name = textAttr(node, "name");
        if (name == null)
            return null;
        if (name.startsWith("$"))
            return ConstraintModelBuilder.valVar(name);
        ValueExpr chain = ConstraintModelBuilder.valVar("$this");
        for (String part : name.split("\\.")) {
            chain = ConstraintModelBuilder.valNav(chain, ConstraintModelBuilder.prop(part));
        }
        return chain;
    }

    private static ValueExpr valueExpr(TreeBean node, SourceCtx ctx) {
        String valueName = textAttr(node, "valueName");
        if (valueName != null)
            return ConstraintModelBuilder.valVar(valueName);
        return attrValue(node, "value");
    }


    private static ValueExpr attrValue(TreeBean node, String attr) {
        Object value = node.getAttr(attr);
        if (value == null)
            return null;
        if (value instanceof TreeBean) {
            // nested list literal in the value position: children are the items
            List<ValueExpr> items = new ArrayList<>();
            for (TreeBean child : safeChildren((TreeBean) value)) {
                Object item = child.getContentValue() != null ? child.getContentValue()
                        : String.valueOf(child.getTagName());
                items.add(ConstraintModelBuilder.lit(toScalarLiteral(item)));
            }
            return ConstraintModelBuilder.listLiteral(items);
        }
        return ConstraintModelBuilder.lit(toScalarLiteral(value));
    }

    private static Object toScalarLiteral(Object value) {
        if (value instanceof String) {
            String text = (String) value;
            if (text.matches("-?\\d+"))
                try {
                    return Long.parseLong(text);
                } catch (NumberFormatException e) {
                    return text;
                }
            return text;
        }
        return value;
    }

    private static String textAttr(TreeBean node, String attr) {
        Object value = node.getAttr(attr);
        return value == null ? null : String.valueOf(value);
    }

    private static String typeName(TreeBean node) {
        String tagName = node.getTagName();
        return tagName == null || tagName.isEmpty() ? null : tagName;
    }

    private static ConstraintCompileException illegal(SourceCtx ctx, String message) {
        return new ConstraintCompileException(
                new ConstraintCompileError(ConstraintCompileError.FILTER_ILLEGAL, message, ctx.source(), ctx.path()),
                Arrays.asList(new ConstraintCompileError(ConstraintCompileError.FILTER_ILLEGAL, message,
                        ctx.source(), ctx.path())));
    }

    /**
     * Unwraps a location-annotated attr value to its text: {@link ValueWithLocation} yields the
     * wrapped value; any other object renders via {@code String.valueOf}.
     */
    private static String annotatedText(Object value) {
        if (value instanceof ValueWithLocation)
            return String.valueOf(((ValueWithLocation) value).getValue());
        return String.valueOf(value);
    }

    /**
     * Test helper: exposes the supported op set for documentation tests.
     */
    static Map<String, String> supportedOps() {
        Map<String, String> ops = new LinkedHashMap<>();
        for (String op : Arrays.asList("and", "or", "not"))
            ops.put(op, "boolean combination");
        for (String op : Arrays.asList("eq", "ne", "gt", "ge", "lt", "le"))
            ops.put(op, "comparison");
        ops.put("in", "Or of comparisons");
        ops.put("notIn", "Not(Or of comparisons)");
        ops.put("between", "GE/LE conjunction");
        for (String op : Arrays.asList("isNull", "notNull", "isEmpty", "notEmpty", "isTrue", "isFalse",
                "isBlank", "notBlank"))
            ops.put(op, "presence assertion");
        ops.put("expr", "OpaqueExpr escape hatch");
        return ops;
    }
}
