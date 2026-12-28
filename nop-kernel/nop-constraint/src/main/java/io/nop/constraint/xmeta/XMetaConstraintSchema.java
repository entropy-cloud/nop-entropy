/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.xmeta;

import io.nop.constraint.core.spi.IConstraintSchema;
import io.nop.constraint.core.value.ConstraintValue;
import io.nop.constraint.model.TypeRef;
import io.nop.xlang.xdef.SchemaKind;
import io.nop.xlang.xmeta.ISchema;
import io.nop.xlang.xmeta.IObjSchema;
import io.nop.xlang.xmeta.IObjPropMeta;

import java.util.List;
import java.util.Set;

/**
 * Read-only {@link IConstraintSchema} facade over an XMeta {@link ISchema} (design
 * {@code ai-dev/design/nop-constraint/01-architecture-baseline.md} sections 6/7). XMeta remains
 * the sole owner of the object shape; this adapter only answers shape questions and never mutates
 * the underlying model.
 *
 * <p><b>Mandatory mapping rule.</b> XMeta carries a single {@code mandatory} flag and no separate
 * nullability marker, so one flag maps to two SPI answers:
 * {@code mandatory=false → isOptional=true AND isNullable=true}, and
 * {@code mandatory=true → isOptional=false AND isNullable=false}. This single rule is pinned here;
 * callers must not expect a distinct nullable concept from XMeta in v1.</p>
 *
 * <p><b>Kind mapping.</b> {@code SchemaKind} maps 1:1: SIMPLE→SCALAR, MAP→MAP, OBJ→OBJECT,
 * UNION→UNION. XMeta has no separate SEQ/SET kinds: a LIST schema covers both, and the runtime
 * value decides ({@code Set} values classify as SET, everything else as SEQ).</p>
 *
 * <p><b>DYNAMIC fallback.</b> Queries the XMeta model cannot answer statically (unknown property
 * names, unknown element/key/property types) return {@code TypeRef.DYNAMIC} per the WI3 SPI
 * contract; unsupported shapes are never answered with a guessed type.</p>
 */
public final class XMetaConstraintSchema implements IConstraintSchema {

    private final ISchema schema;
    private final IObjSchema objSchema;

    private XMetaConstraintSchema(ISchema schema) {
        this.schema = schema;
        this.objSchema = schema;
    }

    private XMetaConstraintSchema(IObjSchema objSchema) {
        this.schema = null;
        this.objSchema = objSchema;
    }

    /**
     * Wraps an XMeta schema as a read-only constraint schema facade.
     *
     * @throws IllegalArgumentException when {@code schema} is null
     */
    public static XMetaConstraintSchema of(ISchema schema) {
        if (schema == null)
            throw new IllegalArgumentException("XMetaConstraintSchema.of requires a non-null ISchema");
        return new XMetaConstraintSchema(schema);
    }

    /**
     * Wraps an XMeta object schema root ({@code IObjMeta} implements {@code IObjSchema}) as a
     * read-only constraint schema facade; the root meta is an OBJ-kind schema without the composite
     * list/map/union views.
     *
     * @throws IllegalArgumentException when {@code objSchema} is null
     */
    public static XMetaConstraintSchema ofObjSchema(IObjSchema objSchema) {
        if (objSchema == null)
            throw new IllegalArgumentException("XMetaConstraintSchema.ofObjSchema requires a non-null IObjSchema");
        return new XMetaConstraintSchema(objSchema);
    }

    /** The wrapped XMeta schema; exposed for diagnostics only, never mutated by consumers. */
    public ISchema schema() {
        return schema;
    }

    @Override
    public ConstraintValue.Kind kindOf(Object value) {
        if (value == null)
            throw new IllegalArgumentException("schema.kindOf requires a non-null value; null is mapped to Kind.NULL by ConstraintValue");
        SchemaKind kind = kind();
        switch (kind) {
            case LIST:
                // XMeta LIST covers both sequence and set; the runtime value decides
                return value instanceof Set ? ConstraintValue.Kind.SET : ConstraintValue.Kind.SEQ;
            case MAP:
                return ConstraintValue.Kind.MAP;
            case OBJ:
                return ConstraintValue.Kind.OBJECT;
            case UNION:
                return ConstraintValue.Kind.UNION;
            case SIMPLE:
            default:
                return ConstraintValue.Kind.SCALAR;
        }
    }

    @Override
    public List<String> members(Object value) {
        if (kind() != SchemaKind.OBJ)
            return List.of();
        return objSchema.getProps().stream().map(IObjPropMeta::getName).toList();
    }

    @Override
    public TypeRef elementType(Object value) {
        if (kind() == SchemaKind.LIST)
            return typeRefOf(itemSchema());
        if (kind() == SchemaKind.MAP)
            return typeRefOf(mapValueSchema());
        return TypeRef.DYNAMIC;
    }

    @Override
    public TypeRef keyType(Object value) {
        // the XMeta model records only the key attribute name (mapKeyAttr), never a key type
        return TypeRef.DYNAMIC;
    }

    @Override
    public String unionTag(Object value) {
        if (kind() != SchemaKind.UNION)
            return null;
        return schema.getSubTypeProp();
    }

    @Override
    public List<TypeRef> branches(Object value) {
        if (kind() != SchemaKind.UNION)
            return List.of();
        List<ISchema> oneOf = schema.getOneOf();
        if (oneOf == null || oneOf.isEmpty())
            return List.of();
        return oneOf.stream().map(this::typeRefOf).toList();
    }

    @Override
    public TypeRef propertyType(Object value, String name) {
        IObjPropMeta prop = propOf(name);
        if (prop == null)
            return TypeRef.DYNAMIC;
        return typeRefOf(prop.getSchema());
    }

    @Override
    public boolean isOptional(Object value, String name) {
        IObjPropMeta prop = propOf(name);
        return prop == null || !prop.isMandatory();
    }

    @Override
    public boolean isNullable(Object value, String name) {
        // single pinned rule: nullable mirrors optional because XMeta has no separate null flag
        return isOptional(value, name);
    }

    private IObjPropMeta propOf(String name) {
        if (kind() != SchemaKind.OBJ || name == null)
            return null;
        return objSchema.getProp(name);
    }

    /**
     * Static XMeta type to {@link TypeRef}: the class name when the schema names a class, else the
     * raw generic type name, else {@link TypeRef#DYNAMIC} when the model carries no static type.
     */
    private TypeRef typeRefOf(ISchema typeSchema) {
        if (typeSchema == null)
            return TypeRef.DYNAMIC;
        String className = typeSchema.getClassName();
        if (className != null && !className.isEmpty())
            return TypeRef.of(className);
        if (typeSchema.getType() != null && typeSchema.getType().getRawTypeName() != null
                && !typeSchema.getType().getRawTypeName().isEmpty())
            return TypeRef.of(typeSchema.getType().getRawTypeName());
        return TypeRef.DYNAMIC;
    }

    private SchemaKind kind() {
        return schema != null ? schema.getSchemaKind() : SchemaKind.OBJ;
    }

    private ISchema itemSchema() {
        return schema != null ? schema.getItemSchema() : null;
    }

    private ISchema mapValueSchema() {
        return schema != null ? schema.getMapValueSchema() : null;
    }
}
