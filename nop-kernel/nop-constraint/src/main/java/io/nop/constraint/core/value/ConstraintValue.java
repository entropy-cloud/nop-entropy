/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.value;

import io.nop.constraint.core.spi.IConstraintSchema;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Typed value wrapper for constraint evaluation: it distinguishes {@code Missing} (path does not
 * exist) from {@code Null} (path exists with a null value), and classifies present values into the
 * closed kinds of design {@code ai-dev/design/nop-constraint/02-model-semantics.md} section 1.
 * {@code blank} (empty or whitespace-only string) and {@code empty} (zero-length string or
 * zero-size collection/map) are predicates on present values, not kinds.
 */
public final class ConstraintValue {

    public enum Kind {
        MISSING, NULL, SCALAR, OBJECT, SEQ, SET, MAP, UNION
    }

    private static final ConstraintValue MISSING_VALUE = new ConstraintValue(null, Kind.MISSING);
    private static final ConstraintValue NULL_VALUE = new ConstraintValue(null, Kind.NULL);

    private final Object raw;
    private final Kind kind;

    private ConstraintValue(Object raw, Kind kind) {
        this.raw = raw;
        this.kind = kind;
    }

    /**
     * The value for a path that does not exist. Distinct from {@link #nullValue()}.
     */
    public static ConstraintValue missing() {
        return MISSING_VALUE;
    }

    /**
     * The value for a path that exists but holds null.
     */
    public static ConstraintValue nullValue() {
        return NULL_VALUE;
    }

    /**
     * Wraps a present (non-null) runtime value using the schema's kind classification.
     *
     * @throws IllegalArgumentException when the value is null (use {@link #nullValue()} instead)
     */
    public static ConstraintValue of(Object raw, IConstraintSchema schema) {
        if (raw == null)
            throw new IllegalArgumentException("ConstraintValue.of requires a non-null raw value");
        if (schema == null)
            throw new IllegalArgumentException("ConstraintValue.of requires a schema");
        return new ConstraintValue(raw, schema.kindOf(raw));
    }

    public Kind kind() {
        return kind;
    }

    public Object raw() {
        return raw;
    }

    public boolean isMissing() {
        return kind == Kind.MISSING;
    }

    public boolean isNull() {
        return kind == Kind.NULL;
    }

    /**
     * True for a present string that is empty or whitespace-only; all other values are not blank.
     */
    public boolean isBlank() {
        return kind == Kind.SCALAR && raw instanceof String && ((String) raw).isBlank();
    }

    /**
     * True for a present string of length 0 or a present collection/map of size 0. Missing and null
     * are not empty (they are absent, not empty).
     */
    public boolean isEmpty() {
        Integer size = sizeOrNull();
        return size != null && size == 0;
    }

    /**
     * Size of a string (length), collection or map; -1 for values without a size.
     */
    public int size() {
        Integer size = sizeOrNull();
        return size == null ? -1 : size;
    }

    private Integer sizeOrNull() {
        if (raw instanceof String)
            return ((String) raw).length();
        if (raw instanceof Collection<?>)
            return ((Collection<?>) raw).size();
        if (raw instanceof Map<?, ?>)
            return ((Map<?, ?>) raw).size();
        if (raw != null && raw.getClass().isArray())
            return java.lang.reflect.Array.getLength(raw);
        return null;
    }

    /**
     * True when the kind is one of the collection kinds ({@code SEQ}/{@code SET}/{@code MAP}).
     */
    public boolean isCollection() {
        return kind == Kind.SEQ || kind == Kind.SET || kind == Kind.MAP;
    }

    /**
     * Iteration order of a collection-kind value: {@code SEQ} keeps index order, {@code SET} and
     * {@code MAP} are iterated in a stable order derived from the elements/keys (sorted by natural
     * order when uniformly comparable, otherwise by their string form) so diagnostic order stays
     * deterministic.
     */
    public List<?> elements() {
        if (kind == Kind.MAP) {
            return new ArrayList<>(sortedEntries().values());
        }
        List<Object> result = new ArrayList<>();
        if (raw instanceof Collection<?>) {
            if (kind == Kind.SET) {
                List<?> items = new ArrayList<>((Collection<?>) raw);
                items.sort(stableComparator());
                result.addAll(items);
            } else {
                result.addAll((Collection<?>) raw);
            }
        } else if (raw != null && raw.getClass().isArray()) {
            int length = java.lang.reflect.Array.getLength(raw);
            for (int i = 0; i < length; i++)
                result.add(java.lang.reflect.Array.get(raw, i));
        }
        return result;
    }

    /**
     * Entries of a map-kind value in the stable key order described in {@link #elements()}.
     */
    public List<Map.Entry<?, ?>> entries() {
        return new ArrayList<>(sortedEntries().entrySet());
    }

    private TreeMap<Object, Object> sortedEntries() {
        Map<?, ?> map = (Map<?, ?>) raw;
        TreeMap<Object, Object> sorted = new TreeMap<>(stableComparator());
        sorted.putAll(map);
        return sorted;
    }

    private static Comparator<Object> stableComparator() {
        return (a, b) -> {
            if (a == null && b == null)
                return 0;
            if (a == null)
                return -1;
            if (b == null)
                return 1;
            if (a instanceof Comparable && a.getClass().isInstance(b)) {
                @SuppressWarnings({"unchecked", "rawtypes"})
                int cmp = ((Comparable) a).compareTo(b);
                return cmp;
            }
            return String.valueOf(a).compareTo(String.valueOf(b));
        };
    }
}
