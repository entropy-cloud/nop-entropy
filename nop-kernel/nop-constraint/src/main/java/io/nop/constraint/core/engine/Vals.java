/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.engine;

import io.nop.constraint.core.value.ConstraintValue;
import io.nop.constraint.model.ArithOp;
import io.nop.constraint.model.CompareOp;
import io.nop.constraint.model.PresencePolicy;
import io.nop.constraint.model.TypeRef;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Date;
import java.util.List;

/**
 * Runtime value helpers: navigation (property/index/key per schema and resolver), presence
 * policies, three-valued comparison, arithmetic and type checks. Every helper accepts the
 * {@link EvalSentinels} and propagates them instead of guessing.
 */
final class Vals {

    private Vals() {
    }

    static boolean isUnknown(Object value) {
        return EvalSentinels.isUnknown(value);
    }

    static boolean isMissing(Object value) {
        return EvalSentinels.isMissing(value);
    }

    /**
     * Wraps a raw runtime value (which must not be a sentinel) with the engine schema. Null maps to
     * {@link ConstraintValue.Kind#NULL}.
     */
    static ConstraintValue wrap(Object raw, EngineState st) {
        if (EvalSentinels.isUnknown(raw) || EvalSentinels.isMissing(raw))
            throw new IllegalArgumentException("sentinel value must be handled before wrapping: " + raw);
        if (raw == null)
            return ConstraintValue.nullValue();
        return ConstraintValue.of(raw, st.schema);
    }

    /**
     * Resolves a named property on a target: declared derived properties take precedence, then the
     * context property resolver; unresolvable names are {@code Missing}.
     */
    static Object property(Object target, String name, EngineState st, EvalScope scope,
                           ExprEvaluator exprs, String path) {
        if (isMissing(target))
            return EvalSentinels.MISSING;
        if (isUnknown(target))
            return EvalSentinels.UNKNOWN;
        if (st.findDerived(name) != null)
            return exprs.derivedValue(name, target, scope, path);
        if (!st.propertyResolver().canResolve(target, name))
            return EvalSentinels.MISSING;
        return st.propertyResolver().resolve(target, name);
    }

    /**
     * Index navigation on a sequence ({@code Seq}); missing, non-numeric or out-of-range indexes and
     * non-sequence targets are {@code Missing}.
     */
    static Object index(Object target, Object index) {
        if (isMissing(target) || isMissing(index) || index == null)
            return EvalSentinels.MISSING;
        if (isUnknown(target) || isUnknown(index))
            return EvalSentinels.UNKNOWN;
        List<?> elements = sequenceOf(target);
        if (elements == null)
            return EvalSentinels.MISSING;
        BigDecimal number = toNumber(index);
        if (number == null)
            return EvalSentinels.MISSING;
        int i = number.intValueExact();
        if (i < 0 || i >= elements.size())
            return EvalSentinels.MISSING;
        return elements.get(i);
    }

    /**
     * Key navigation on a map ({@code Map}); absent keys and non-map targets are {@code Missing}.
     */
    static Object key(Object target, Object keyValue) {
        if (isMissing(target) || isMissing(keyValue))
            return EvalSentinels.MISSING;
        if (isUnknown(target) || isUnknown(keyValue))
            return EvalSentinels.UNKNOWN;
        if (!(target instanceof java.util.Map<?, ?>))
            return EvalSentinels.MISSING;
        java.util.Map<?, ?> map = (java.util.Map<?, ?>) target;
        if (!map.containsKey(keyValue))
            return EvalSentinels.MISSING;
        return map.get(keyValue);
    }

    /**
     * Stable-order element sequence of a collection value; {@code null} when not a collection.
     */
    static List<?> sequenceOf(Object target) {
        if (target instanceof List<?>)
            return (List<?>) target;
        ConstraintValue value = ConstraintValue.of(target, PlainSchemaHolder.INSTANCE);
        if (value.isCollection())
            return value.elements();
        if (target.getClass().isArray()) {
            int length = java.lang.reflect.Array.getLength(target);
            Object[] items = new Object[length];
            for (int i = 0; i < length; i++)
                items[i] = java.lang.reflect.Array.get(target, i);
            return java.util.Arrays.asList(items);
        }
        return null;
    }

    private static final class PlainSchemaHolder {
        static final io.nop.constraint.core.spi.IConstraintSchema INSTANCE =
                io.nop.constraint.core.spi.plain.PlainObjectConstraintSchema.instance();
    }

    /**
     * Evaluates a presence policy against a wrapped value; returns {@link EvalSentinels#UNKNOWN} for
     * unknown targets.
     */
    static Object presence(Object targetValue, PresencePolicy policy) {
        if (isUnknown(targetValue))
            return EvalSentinels.UNKNOWN;
        if (isMissing(targetValue))
            return false; // a missing path exists for no policy, not even EXISTS
        ConstraintValue value = targetValue == null ? ConstraintValue.nullValue()
                : ConstraintValue.of(targetValue, PlainSchemaHolder.INSTANCE);
        switch (policy) {
            case EXISTS:
                return !value.isMissing();
            case NOT_NULL:
                return !value.isMissing() && !value.isNull();
            case NOT_BLANK:
                if (value.isMissing() || value.isNull())
                    return false;
                return !value.isBlank();
            case NOT_EMPTY:
                if (value.isMissing() || value.isNull())
                    return false;
                Integer size = sizeOrNull(value);
                if (size == null)
                    return true; // scalars and plain objects follow NOT_NULL semantics
                return size > 0;
            default:
                throw new IllegalStateException("Unknown presence policy: " + policy);
        }
    }

    private static Integer sizeOrNull(ConstraintValue value) {
        int size = value.size();
        return size < 0 ? null : size;
    }

    /**
     * Structural null check: true only when the target exists and is null.
     */
    static Object isNull(Object targetValue) {
        if (isUnknown(targetValue))
            return EvalSentinels.UNKNOWN;
        return targetValue == null;
    }

    /**
     * Structural missing check: true only when the path does not exist.
     */
    static Object missingCheck(Object targetValue) {
        if (isUnknown(targetValue))
            return EvalSentinels.UNKNOWN;
        return isMissing(targetValue);
    }

    /**
     * Three-valued comparison per {@link CompareOp}. Missing or unknown operands are UNKNOWN;
     * null operands compare for equality but are unordered; numbers compare numerically.
     */
    static Object compare(CompareOp op, Object left, Object right) {
        if (isUnknown(left) || isUnknown(right))
            return EvalSentinels.UNKNOWN;
        if (isMissing(left) || isMissing(right))
            return EvalSentinels.UNKNOWN;
        if (left == null && right == null) {
            if (op == CompareOp.EQ)
                return true;
            if (op == CompareOp.NE)
                return false;
            return EvalSentinels.UNKNOWN; // null is unordered, even with itself
        }
        if (left == null || right == null) {
            if (op == CompareOp.EQ)
                return false;
            if (op == CompareOp.NE)
                return true;
            return EvalSentinels.UNKNOWN;
        }
        Integer cmp = compareScalars(left, right);
        if (cmp == null) {
            if (op == CompareOp.EQ)
                return left.equals(right);
            if (op == CompareOp.NE)
                return !left.equals(right);
            return EvalSentinels.UNKNOWN;
        }
        switch (op) {
            case EQ:
                return cmp == 0;
            case NE:
                return cmp != 0;
            case GT:
                return cmp > 0;
            case GE:
                return cmp >= 0;
            case LT:
                return cmp < 0;
            case LE:
                return cmp <= 0;
            default:
                throw new IllegalStateException("Unknown compare op: " + op);
        }
    }

    /**
     * Scalar comparison; {@code null} when the operand pair has no meaningful order.
     */
    static Integer compareScalars(Object left, Object right) {
        if (left instanceof Number && right instanceof Number) {
            BigDecimal a = toNumber(left);
            BigDecimal b = toNumber(right);
            if (a == null || b == null)
                return null;
            return a.compareTo(b);
        }
        if (left instanceof Comparable && left.getClass().isInstance(right)) {
            @SuppressWarnings({"unchecked", "rawtypes"})
            int cmp = ((Comparable) left).compareTo(right);
            return cmp;
        }
        return null;
    }

    /**
     * Numeric arithmetic; missing/unknown/null or non-numeric operands are UNKNOWN, division or
     * modulo by zero is UNKNOWN.
     */
    static Object arith(ArithOp op, Object left, Object right) {
        if (isUnknown(left) || isUnknown(right) || isMissing(left) || isMissing(right)
                || left == null || right == null)
            return EvalSentinels.UNKNOWN;
        BigDecimal a = toNumber(left);
        BigDecimal b = toNumber(right);
        if (a == null || b == null)
            return EvalSentinels.UNKNOWN;
        try {
            switch (op) {
                case ADD:
                    return a.add(b);
                case SUB:
                    return a.subtract(b);
                case MUL:
                    return a.multiply(b);
                case DIV:
                    if (b.signum() == 0)
                        return EvalSentinels.UNKNOWN;
                    return a.divide(b);
                case MOD:
                    if (b.signum() == 0)
                        return EvalSentinels.UNKNOWN;
                    return a.remainder(b);
                default:
                    throw new IllegalStateException("Unknown arith op: " + op);
            }
        } catch (ArithmeticException e) {
            return EvalSentinels.UNKNOWN;
        }
    }

    static BigDecimal toNumber(Object value) {
        if (value instanceof BigDecimal)
            return (BigDecimal) value;
        if (value instanceof Number)
            return new BigDecimal(value.toString());
        return null;
    }

    /**
     * Boolean type check against a {@link TypeRef}; unknown/null/missing targets are UNKNOWN.
     */
    static Object typeMatches(Object targetValue, TypeRef type) {
        if (isUnknown(targetValue))
            return EvalSentinels.UNKNOWN;
        if (isMissing(targetValue) || targetValue == null)
            return EvalSentinels.UNKNOWN;
        if (type == null || type.dynamic())
            return true;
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
        if (name.equals("date"))
            return targetValue instanceof Date || targetValue instanceof LocalDate;
        if (name.equals("datetime"))
            return targetValue instanceof LocalDateTime || targetValue instanceof Date;
        if (name.equals("time"))
            return targetValue instanceof LocalTime;
        Class<?> rawClass = targetValue.getClass();
        return rawClass.getSimpleName().equals(name) || rawClass.getName().equals(name);
    }
}
