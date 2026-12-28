/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.orm.constraint;

import io.nop.constraint.core.spi.IConstraintSchema;
import io.nop.constraint.core.value.ConstraintValue;
import io.nop.constraint.model.TypeRef;
import io.nop.orm.model.IEntityModel;
import io.nop.orm.model.IEntityPropModel;

import java.time.temporal.Temporal;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Read-only {@link IConstraintSchema} facade over an ORM {@link IEntityModel} (design
 * {@code ai-dev/design/nop-constraint/01-architecture-baseline.md} section 7). ORM stays the owner
 * of the storage mapping; this adapter only answers shape questions and never mutates the model.
 * It is coded against the model interfaces, never against generated entity classes.
 *
 * <p><b>Mandatory mapping rule.</b> The ORM model carries a single {@code isMandatory()} flag and
 * no separate nullability marker, so one flag maps to two SPI answers:
 * {@code mandatory=false → isOptional=true AND isNullable=true}, and
 * {@code mandatory=true → isOptional=false AND isNullable=false}. Computed properties report
 * {@code isMandatory()==false} and therefore read as optional + nullable.</p>
 *
 * <p><b>Kind classification.</b> The facade is keyed by runtime value: entity instances (and any
 * non-scalar, non-collection value) classify as OBJECT; collection kinds follow the value shape
 * ({@code Set} → SET, other collections/arrays → SEQ, {@code Map} → MAP, scalar wrappers →
 * SCALAR) because the entity model does not re-classify its values at validation time.</p>
 *
 * <p><b>DYNAMIC fallback.</b> The ORM model carries no static collection element/key types, so
 * {@code elementType}/{@code keyType} answer {@code TypeRef.DYNAMIC}; unknown property names also
 * answer {@code TypeRef.DYNAMIC} per the WI3 SPI contract.</p>
 */
public final class OrmConstraintSchema implements IConstraintSchema {

    private final IEntityModel entityModel;

    private OrmConstraintSchema(IEntityModel entityModel) {
        this.entityModel = entityModel;
    }

    /**
     * Wraps an ORM entity model as a read-only constraint schema facade.
     *
     * @throws IllegalArgumentException when {@code entityModel} is null
     */
    public static OrmConstraintSchema of(IEntityModel entityModel) {
        if (entityModel == null)
            throw new IllegalArgumentException("OrmConstraintSchema.of requires a non-null IEntityModel");
        return new OrmConstraintSchema(entityModel);
    }

    /** The wrapped entity model; exposed for diagnostics only, never mutated by consumers. */
    public IEntityModel entityModel() {
        return entityModel;
    }

    @Override
    public ConstraintValue.Kind kindOf(Object value) {
        if (value == null)
            throw new IllegalArgumentException("schema.kindOf requires a non-null value; null is mapped to Kind.NULL by ConstraintValue");
        if (value instanceof Collection || value.getClass().isArray())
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
        return List.copyOf(entityModel.getAllProps().keySet());
    }

    @Override
    public TypeRef elementType(Object value) {
        // the ORM entity model declares no static collection element type
        return TypeRef.DYNAMIC;
    }

    @Override
    public TypeRef keyType(Object value) {
        // the ORM entity model declares no static map key type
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
        IEntityPropModel prop = propOf(name);
        if (prop == null)
            return TypeRef.DYNAMIC;
        String javaTypeName = prop.getJavaTypeName();
        return javaTypeName == null || javaTypeName.isEmpty() ? TypeRef.DYNAMIC
                : TypeRef.of(javaTypeName);
    }

    @Override
    public boolean isOptional(Object value, String name) {
        IEntityPropModel prop = propOf(name);
        return prop == null || !prop.isMandatory();
    }

    @Override
    public boolean isNullable(Object value, String name) {
        // single pinned rule: nullable mirrors mandatory because the ORM model has no null flag
        return isOptional(value, name);
    }

    private IEntityPropModel propOf(String name) {
        return name == null ? null : entityModel.getProp(name, true);
    }
}
