/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.xmeta;

import io.nop.constraint.core.value.ConstraintValue;
import io.nop.constraint.model.TypeRef;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.unittest.BaseTestCase;
import io.nop.xlang.xmeta.IObjMeta;
import io.nop.xlang.xmeta.ISchema;
import io.nop.xlang.xmeta.SchemaLoader;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI5 kind/member/optional/null/union/element-type mapping of {@link XMetaConstraintSchema} against
 * a live XMeta model loaded through the standard {@code SchemaLoader} machinery (TestXMetaRef
 * pattern).
 */
public class TestXMetaConstraintSchema extends BaseTestCase {

    private static final String PATH = "/test/wi5-xmeta.xmeta";

    @BeforeAll
    public static void init() {
        CoreInitialization.initialize();
    }

    @AfterAll
    public static void destroy() {
        CoreInitialization.destroy();
    }

    private static IObjMeta loadMeta() {
        IObjMeta meta = SchemaLoader.loadXMeta(PATH);
        assertNotNull(meta, () -> "fixture must load: " + PATH);
        return meta;
    }

    private static ISchema propSchema(String name) {
        ISchema schema = loadMeta().getProp(name).getSchema();
        assertNotNull(schema, name);
        return schema;
    }

    @Test
    public void testNullFactoryArgRejected() {
        assertThrows(IllegalArgumentException.class, () -> XMetaConstraintSchema.of(null));
        assertThrows(IllegalArgumentException.class, () -> XMetaConstraintSchemas.forSchema(null));
    }

    @Test
    public void testObjKindAndMembers() {
        XMetaConstraintSchema schema = XMetaConstraintSchemas.forMeta(loadMeta());
        Object value = new Object();
        assertEquals(ConstraintValue.Kind.OBJECT, schema.kindOf(value));
        assertEquals(List.of("name", "amount", "items", "userName", "displayName", "withArgs", "unionValue"),
                schema.members(value));
    }

    @Test
    public void testListKindCoversSeqAndSetByRuntimeValue() {
        // the LIST schema has no own SEQ/SET split: the runtime value decides
        XMetaConstraintSchema listSchema = XMetaConstraintSchemas.forSchema(propSchema("items"));
        assertEquals(ConstraintValue.Kind.SEQ, listSchema.kindOf(List.of("a")));
        assertEquals(ConstraintValue.Kind.SET, listSchema.kindOf(Set.of("a")));
    }

    @Test
    public void testMandatoryMapsToOptionalAndNullable() {
        // single pinned rule: mandatory=false -> optional+nullable; mandatory=true -> neither
        XMetaConstraintSchema schema = XMetaConstraintSchemas.forMeta(loadMeta());
        Object value = new Object();
        assertTrue(schema.isOptional(value, "amount"));
        assertTrue(schema.isNullable(value, "amount"));
        assertTrue(schema.isOptional(value, "displayName"));
        assertTrue(schema.isNullable(value, "displayName"));

        assertEquals(false, schema.isOptional(value, "name"));
        assertEquals(false, schema.isNullable(value, "name"));
    }

    @Test
    public void testUnknownPropertyIsOptionalNullableAndDynamicTyped() {
        XMetaConstraintSchema schema = XMetaConstraintSchemas.forMeta(loadMeta());
        Object value = new Object();
        assertTrue(schema.isOptional(value, "nonexistent"));
        assertTrue(schema.isNullable(value, "nonexistent"));
        assertSame(TypeRef.DYNAMIC, schema.propertyType(value, "nonexistent"));
    }

    @Test
    public void testUnionTagAndBranches() {
        XMetaConstraintSchema unionSchema = XMetaConstraintSchemas.forSchema(propSchema("unionValue"));
        Object value = new Object();
        assertEquals(ConstraintValue.Kind.UNION, unionSchema.kindOf(value));
        assertEquals("type", unionSchema.unionTag(value));
        List<TypeRef> branches = unionSchema.branches(value);
        assertEquals(2, branches.size());
        // branch identities come from the oneOf typeValue/type declarations of the fixture
        assertTrue(branches.stream().allMatch(b -> !b.dynamic()));
    }

    @Test
    public void testNonUnionHasNoTagAndNoBranches() {
        XMetaConstraintSchema schema = XMetaConstraintSchemas.forMeta(loadMeta());
        Object value = new Object();
        assertNull(schema.unionTag(value));
        assertEquals(List.of(), schema.branches(value));
    }

    @Test
    public void testCollectionElementType() {
        XMetaConstraintSchema listSchema = XMetaConstraintSchemas.forSchema(propSchema("items"));
        assertNotDynamic(listSchema.elementType(List.of()));
    }

    @Test
    public void testKeyTypeAndScalarPropertyTypeFallbacks() {
        XMetaConstraintSchema schema = XMetaConstraintSchemas.forMeta(loadMeta());
        Object value = new Object();
        // XMeta records no static key type and no static type for the map-shaped queries here
        assertSame(TypeRef.DYNAMIC, schema.keyType(value));
        // unknown/untyped queries answer DYNAMIC per the SPI contract
        XMetaConstraintSchema unionSchema = XMetaConstraintSchemas.forSchema(propSchema("unionValue"));
        assertSame(TypeRef.DYNAMIC, unionSchema.elementType(value));
    }

    @Test
    public void testPropertyTypeFromDeclaredSchema() {
        XMetaConstraintSchema schema = XMetaConstraintSchemas.forMeta(loadMeta());
        Object value = new Object();
        // declared String property resolves to a non-dynamic static type reference
        assertNotDynamic(schema.propertyType(value, "name"));
        assertNotDynamic(schema.propertyType(value, "amount"));
    }

    private static void assertNotDynamic(TypeRef ref) {
        assertNotNull(ref);
        assertTrue(ref != TypeRef.DYNAMIC, "expected a static type reference, got DYNAMIC");
    }
}
