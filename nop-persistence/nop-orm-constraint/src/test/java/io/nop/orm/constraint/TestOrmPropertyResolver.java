/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.orm.constraint;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI5 {@link OrmPropertyResolver}: stored column properties, alias properties (via the alias
 * path) and computed properties over a pure model-level entity model — coded to interfaces, no
 * generated entity classes, no database.
 */
public class TestOrmPropertyResolver {

    private static OrmPropertyResolver resolver() {
        return OrmPropertyResolver.of(OrmTestModels.entityModel());
    }

    private static OrmTestModels.FakeEntity entity(String name, Object amount) {
        OrmTestModels.FakeEntity entity = new OrmTestModels.FakeEntity();
        entity.props.put("name", name);
        entity.props.put("amount", amount);
        return entity;
    }

    @Test
    public void testNullFactoryArgRejected() {
        assertThrows(IllegalArgumentException.class, () -> OrmPropertyResolver.of(null));
    }

    @Test
    public void testCanResolveDeclaredPropsOnly() {
        OrmPropertyResolver resolver = resolver();
        OrmTestModels.FakeEntity target = entity("tom", 3.0);
        assertTrue(resolver.canResolve(target, "name"));
        assertTrue(resolver.canResolve(target, "userName"));
        assertTrue(resolver.canResolve(target, "displayName"));
        assertFalse(resolver.canResolve(target, "nonexistent"));
        assertFalse(resolver.canResolve(target, null));
    }

    @Test
    public void testResolveStoredColumnProperty() {
        assertEquals("tom", resolver().resolve(entity("tom", 3.0), "name"));
        assertEquals(3.0, resolver().resolve(entity("tom", 3.0), "amount"));
    }

    @Test
    public void testResolveAliasThroughAliasPath() {
        // userName is an alias whose aliasPropPath points at the name column
        assertEquals("tom", resolver().resolve(entity("tom", 3.0), "userName"));
    }

    @Test
    public void testResolveComputedProperty() {
        assertEquals("orm-computed:tom", resolver().resolve(entity("tom", 3.0), "displayName"));
    }

    @Test
    public void testUnknownNameResolvesToNull() {
        assertNull(resolver().resolve(entity("tom", 3.0), "nonexistent"));
    }

    @Test
    public void testNullLogicalValueResolvesToNull() {
        // canResolve=true but the value is null: resolver answers null (distinct from missing)
        OrmTestModels.FakeEntity target = entity(null, 1.0);
        assertTrue(resolver().canResolve(target, "name"));
        assertNull(resolver().resolve(target, "name"));
    }
}
