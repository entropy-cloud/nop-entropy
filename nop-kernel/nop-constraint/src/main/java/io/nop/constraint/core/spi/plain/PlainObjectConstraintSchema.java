/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.spi.plain;

import io.nop.constraint.core.spi.IConstraintSchema;
import io.nop.constraint.core.value.ConstraintValue;
import io.nop.constraint.model.TypeRef;

import java.time.temporal.Temporal;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Schema facade for plain Java objects: {@code List}/array values are {@code SEQ}, {@code Set}
 * values are {@code SET}, {@code Map} values are {@code MAP}, scalar wrappers are {@code SCALAR}
 * and everything else is {@code OBJECT}. Static type questions are answered with
 * {@code TypeRef.DYNAMIC} because plain objects carry no type model; plain objects are
 * null-tolerant, so every property is optional and nullable. The XMeta-backed adapter is delivered
 * by roadmap WI5.
 */
public final class PlainObjectConstraintSchema implements IConstraintSchema {

    private static final PlainObjectConstraintSchema INSTANCE = new PlainObjectConstraintSchema();

    private PlainObjectConstraintSchema() {
    }

    public static PlainObjectConstraintSchema instance() {
        return INSTANCE;
    }

    @Override
    public ConstraintValue.Kind kindOf(Object value) {
        if (value == null)
            throw new IllegalArgumentException("schema.kindOf requires a non-null value; null is mapped to Kind.NULL by ConstraintValue");
        if (value instanceof List || value instanceof Collection || value.getClass().isArray())
            return value instanceof Set ? ConstraintValue.Kind.SET : ConstraintValue.Kind.SEQ;
        if (value instanceof Map)
            return ConstraintValue.Kind.MAP;
        if (isScalar(value))
            return ConstraintValue.Kind.SCALAR;
        return ConstraintValue.Kind.OBJECT;
    }

    private static boolean isScalar(Object value) {
        return value instanceof String || value instanceof Character || value instanceof Number
                || value instanceof Boolean || value instanceof Enum<?> || value instanceof Date
                || value instanceof Temporal;
    }

    @Override
    public List<String> members(Object value) {
        return List.of();
    }

    @Override
    public TypeRef elementType(Object value) {
        return TypeRef.DYNAMIC;
    }

    @Override
    public TypeRef keyType(Object value) {
        return TypeRef.DYNAMIC;
    }

    @Override
    public String unionTag(Object value) {
        return null;
    }

    @Override
    public List<TypeRef> branches(Object value) {
        return List.of();
    }

    @Override
    public TypeRef propertyType(Object value, String name) {
        return TypeRef.DYNAMIC;
    }

    @Override
    public boolean isOptional(Object value, String name) {
        return true;
    }

    @Override
    public boolean isNullable(Object value, String name) {
        return true;
    }
}
