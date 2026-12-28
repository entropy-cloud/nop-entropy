/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.spi;

import io.nop.constraint.core.value.ConstraintValue;
import io.nop.constraint.model.TypeRef;

import java.util.List;

/**
 * Read-only schema facade used by {@code ConstraintEngine} for navigation (design
 * {@code ai-dev/design/nop-constraint/02-model-semantics.md} section 2.1). It answers shape
 * questions only: it cannot declare new types and cannot inline type definitions. XMeta remains the
 * sole type owner; the XMeta adapter is delivered by roadmap WI5, the plain-Java-object default by
 * {@code io.nop.constraint.core.spi.plain.PlainObjectConstraintSchema}.
 *
 * <p>Deviation from the design sketch: the methods take the runtime value instead of a type name.
 * The v1 canonical plan carries no resolved type objects ({@code ConstraintModel.schema} is a
 * String id), so the facade is keyed by value; the WI5 XMeta adapter maps value to its XMeta type
 * internally.</p>
 */
public interface IConstraintSchema {

    /**
     * Classifies a non-null runtime value into the closed value kinds. {@code null} never reaches
     * this method: {@code ConstraintValue} maps it to {@code Kind#NULL} before the schema is asked.
     */
    ConstraintValue.Kind kindOf(Object value);

    /**
     * Member (field/property) names of an object-kind value. Collections return an empty list.
     */
    List<String> members(Object value);

    /**
     * Static element type of a collection-kind value, or {@code TypeRef.DYNAMIC} when unknown.
     */
    TypeRef elementType(Object value);

    /**
     * Static key type of a map-kind value, or {@code TypeRef.DYNAMIC} when unknown.
     */
    TypeRef keyType(Object value);

    /**
     * Tag discriminator of a union-kind value, or {@code null} when the value is not a tagged
     * union.
     */
    String unionTag(Object value);

    /**
     * Branch types of a union-kind value; empty for non-union values.
     */
    List<TypeRef> branches(Object value);

    /**
     * Static type of the named property on an object-kind value, or {@code TypeRef.DYNAMIC} when
     * unknown.
     */
    TypeRef propertyType(Object value, String name);

    /**
     * True when the named property may be absent on an object-kind value (plain objects are
     * null-tolerant and therefore optional).
     */
    boolean isOptional(Object value, String name);

    /**
     * True when the named property may hold {@code null} on an object-kind value.
     */
    boolean isNullable(Object value, String name);
}
