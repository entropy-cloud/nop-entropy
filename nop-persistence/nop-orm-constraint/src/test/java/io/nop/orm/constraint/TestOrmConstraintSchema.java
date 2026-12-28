/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.orm.constraint;

import io.nop.constraint.core.value.ConstraintValue;
import io.nop.constraint.model.TypeRef;
import io.nop.orm.model.OrmEntityModel;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI5 ORM kind/member/optional/null/property-type mapping of {@link OrmConstraintSchema} over a
 * pure model-level {@link OrmEntityModel} (TestOrmComputePropModel precedent: no database).
 */
public class TestOrmConstraintSchema {

    private static OrmConstraintSchema schema() {
        return OrmConstraintSchema.of(OrmTestModels.entityModel());
    }

    @Test
    public void testNullFactoryArgRejected() {
        assertThrows(IllegalArgumentException.class, () -> OrmConstraintSchema.of(null));
    }

    @Test
    public void testEntityValuesClassifyAsObject() {
        OrmConstraintSchema schema = schema();
        OrmTestModels.FakeEntity entity = new OrmTestModels.FakeEntity();
        assertEquals(ConstraintValue.Kind.OBJECT, schema.kindOf(entity));
    }

    @Test
    public void testCollectionKindsFollowRuntimeValue() {
        OrmConstraintSchema schema = schema();
        assertEquals(ConstraintValue.Kind.SEQ, schema.kindOf(List.of("a")));
        assertEquals(ConstraintValue.Kind.SET, schema.kindOf(Set.of("a")));
        assertEquals(ConstraintValue.Kind.MAP, schema.kindOf(java.util.Map.of()));
        assertEquals(ConstraintValue.Kind.SCALAR, schema.kindOf("x"));
    }

    @Test
    public void testNullValueRejected() {
        assertThrows(IllegalArgumentException.class, () -> schema().kindOf(null));
    }

    @Test
    public void testMembersIncludeColumnsAliasAndCompute() {
        // after init, columns + aliases + computes are all registered as entity props
        // the initializer synthesizes a single-PK 'id' prop on top of the declared columns
        assertEquals(java.util.Set.of("id", "sid", "name", "amount", "userName", "displayName"),
                new java.util.HashSet<>(schema().members(new OrmTestModels.FakeEntity())));
    }

    @Test
    public void testMandatoryMapsToOptionalAndNullable() {
        // single pinned rule: mandatory=false -> optional+nullable; mandatory=true -> neither
        OrmConstraintSchema schema = schema();
        OrmTestModels.FakeEntity value = new OrmTestModels.FakeEntity();
        assertTrue(schema.isOptional(value, "amount"));
        assertTrue(schema.isNullable(value, "amount"));
        // computed properties report isMandatory()==false and therefore read optional+nullable
        assertTrue(schema.isOptional(value, "displayName"));
        assertTrue(schema.isNullable(value, "displayName"));

        assertEquals(false, schema.isOptional(value, "name"));
        assertEquals(false, schema.isNullable(value, "name"));
    }

    @Test
    public void testUnknownPropertyIsOptionalNullableAndDynamicTyped() {
        OrmConstraintSchema schema = schema();
        OrmTestModels.FakeEntity value = new OrmTestModels.FakeEntity();
        assertTrue(schema.isOptional(value, "nonexistent"));
        assertTrue(schema.isNullable(value, "nonexistent"));
        assertSame(TypeRef.DYNAMIC, schema.propertyType(value, "nonexistent"));
    }

    @Test
    public void testPropertyTypeFromJavaTypeName() {
        OrmConstraintSchema schema = schema();
        OrmTestModels.FakeEntity value = new OrmTestModels.FakeEntity();
        TypeRef ref = schema.propertyType(value, "name");
        assertTrue(ref != TypeRef.DYNAMIC, "declared column must carry a static type");
        assertEquals("java.lang.String", ref.name());
    }

    @Test
    public void testDynamicFallbacks() {
        OrmConstraintSchema schema = schema();
        Object value = new OrmTestModels.FakeEntity();
        // the ORM entity model declares no static element/key types and no unions
        assertSame(TypeRef.DYNAMIC, schema.elementType(value));
        assertSame(TypeRef.DYNAMIC, schema.keyType(value));
        assertEquals(null, schema.unionTag(value));
        assertEquals(List.of(), schema.branches(value));
    }
}
